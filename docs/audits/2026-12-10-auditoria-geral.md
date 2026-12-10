# Auditoria geral — 2026-12-10

Escopo: `core`, `starter`, `sample-app`, workflows e docs, no commit `506b862`.

**Método.** Leitura do código-fonte e execução de um harness Java contra as classes de `core` (achados 1, 3, 4, 5 e 8 reproduzidos). **Não** rodei Maven nem Postgres. Tudo sobre comportamento do Postgres vem de leitura do código e dos testes do próprio repo.

Legenda: **[Certeza]** reproduzido ou lido diretamente. **[Provável]** inferência forte. **[Suposição]** preenchimento de lacuna.

---

## Achados e propostas de correção

### 1. Replay de GitHub com `X-GitHub-Delivery` forjado — Crítico [Certeza]

- **Onde:** `DeliveryKeys.java:16`, `GithubSignature.java:11-26`.
- **Problema:** a chave de idempotência vem de um header não autenticado. O HMAC cobre só o corpo. O mesmo corpo e a mesma assinatura com GUIDs diferentes executam o handler de novo.
- **Reprodução:** `MemoryIdempotencyStore` + `WebhookIntake`, corpo assinado fixo, entregas `guid-original`, `guid-original`, `guid-FORJADO-1`, `guid-FORJADO-2` → handler rodou 3 vezes (a segunda foi replay legítimo).
- **Proposta:**
  1. Deduplicação secundária por `(source, fingerprint)` dentro da retenção (`RECORD`, 7 dias): índice novo em migration `V4`, método `findCompletedByFingerprint` no `IdempotencyStore`, consulta em `WebhookIntake.settle` quando `find` vem vazio.
  2. Flag `webhook.idempotency.sources.<source>.dedupe-by-body` (default `true` para `github`, `false` para `stripe`, cujo `id` já está dentro do corpo assinado).
- **Trade-off:** dois eventos legítimos com corpo byte a byte idêntico passam a ser tratados como um só. É raro no GitHub, e a flag existe para isso.
- **Precisa de:** mudança em `features/` e `openapi/` (protegidos, exige grant humano), `holes-review` e ADR novo.

### 2. 409 e lease inalcançáveis no caminho Postgres; "exactly-once" superestimado — Crítico [Certeza]

- **Onde:** `WebhookIntakeService.java:23` (`@Transactional` único), `README.md` linhas 7 e 25, `WebhookHttpPostgresTest:469` (409 testado com linha inserida por SQL manual).
- **Problema:**
  - A linha `IN_PROGRESS` nunca é commitada. O concorrente bloqueia no índice único e recebe replay. Lease, takeover e `Retry-After` são código morto em produção.
  - Efeitos fora do banco não participam do rollback. "Exactly-once" vale só para escritas no mesmo `DataSource`.
  - Duplicados bloqueados seguram thread e conexão durante todo o handler. Não há `lock_timeout`. [Provável] Com o Hikari padrão (10 conexões), uma rajada de duplicatas esgota o pool.
- **Proposta (curto prazo):**
  1. Corrigir o README: remover a linha do 409, trocar "exactly-once" por "efeito único para escritas na mesma transação" e listar a limitação de efeitos externos.
  2. `SET LOCAL lock_timeout = '<config, default 5s>'` antes do insert. Capturar `55P03` (`CannotAcquireLockException`) e mapear para `409` com `Retry-After`. Isso torna o 409 real.
- **Proposta (longo prazo):** fluxo em duas fases (reservar e commitar `IN_PROGRESS`, rodar o handler fora da transação, completar com fencing por `locked_until`). Resolve a conexão presa, mas perde a atomicidade handler + registro. Exige ADR.

### 3. Parser JSON manual executa antes da autenticação — Alto [Certeza]

- **Onde:** `WebhookController.java:55` e `StripeEventId.skipValue/skipObject/skipArray`.
- **Problema:** `DeliveryKeys.select` roda antes de `intake.receive`. A recursão não tem limite. Com a stack padrão da JVM, 2 000 níveis passam e 5 000 geram `StackOverflowError` (cerca de 5 KB, sem assinatura). [Provável] O Tomcat devolve 500 sem derrubar a JVM (não testado no Tomcat).
- **Proposta:**
  1. `IntakeCommand` recebe um `Function<byte[], Optional<String>> keyExtractor` em vez da chave pronta. `WebhookIntake` chama o extrator **depois** da assinatura.
  2. Limite de profundidade (por exemplo 32) no `Cursor`, retornando vazio ao excedê-lo.
  3. Teste: corpo com 100 000 `[` sem assinatura → 401, nunca 500.

### 4. Header Stripe malformado vira 500 — Alto [Certeza]

- **Onde:** `StripeSignature.java:39-42`.
- **Problema:** `t=9223372036854775807` faz `Instant.ofEpochSecond` lançar `DateTimeException`.
- **Proposta:** em `withinTolerance`, capturar `DateTimeException | ArithmeticException` e devolver `false`. Teste com `t=±Long.MAX_VALUE`.

### 5. Configuração sem validação; segredo vazio; segredos de exemplo — Alto [Certeza]

- **Onde:** `WebhookIdempotencyProperties.java:98`, `WebhookController.java:117-130, 49`, `sample-app/.../application.yml`.
- **Problema:**
  - `Secret.key` tem default `""`. Com `${VAR:}` não resolvida e header bem formado, `SecretKeySpec` lança `Empty key` e dá 500.
  - Nada falha no startup: lease nula, limite negativo, segredo vazio. `body-limit-bytes: 2147483647` estoura em `limit + 1`.
  - O sample traz segredos públicos (`example-github-secret`, `example-stripe-secret`).
- **Proposta:**
  1. `@Validated` em `WebhookIdempotencyProperties`, com `@NotBlank` no `key`, `@Positive` em lease, `@Min(0) @Max(Integer.MAX_VALUE - 1)` no limite.
  2. Falhar o startup se uma `source` configurada não tiver ao menos um segredo ativo.
  3. No sample, ler segredo de variável de ambiente sem default.

### 6. Zero observabilidade — Médio [Certeza]

- **Onde:** nenhum logger ou métrica em `core/src/main`, `starter/src/main`, `sample-app/src/main`. `docs/sdd/Observability.md` existe.
- **Proposta:** contador Micrometer por decisão (`completed`, `replay`, `rejected{reason}`, `in_progress`, `missing_key`) e `WARN` sem payload para rejeições. Cleanup registra linhas apagadas.

### 7. README diverge do código — Médio [Certeza]

- **Onde:** `README.md` linha 17 (`Idempotency-Key`), `WebhookController.java:51-54, 80-86`, `DeliveryKeys.java:18`.
- **Problema:** o controller ignora `Idempotency-Key` para GitHub e Stripe. Qualquer outra `source` sempre devolve 401, então o ramo `default` do extrator é morto. Fonte desconhecida lê até 1 MiB antes do 401.
- **Proposta:** corrigir o README. Decidir entre suportar `source` genérica (com esquema HMAC configurável) ou remover o ramo e o parâmetro. Checar `schemeFor` antes de ler o corpo.

### 8. Cópias do corpo — Médio [Certeza no código]

- **Onde:** `WebhookIntake.java:27` (`BodyLimit.exceeds(command.body(), …)` clona o corpo só para ler `length`), mais clones em `IntakeCommand`, `Fingerprint`, `WebhookEvent`.
- **Proposta:** expor `bodyLength()` no `IntakeCommand` e usar acessor sem clone para uso interno do pacote.

### 9. CI e supply chain — Médio [Certeza]

- **Onde:** `.github/workflows/pr-gate.yml`, `reviewer-approve.yml`, `.mvn/wrapper/maven-wrapper.properties`, `pom.xml:9`.
- **Problema:**
  - `pr-gate.yml` usa `actions/checkout@v4` e `setup-java@v4` (tags mutáveis), enquanto `policy-base.yml` fixa SHA.
  - Sem dependabot ou renovate. Wrapper sem `distributionSha256Sum`.
  - `reviewer-approve.yml` aprova todo push do dono sem depender do CI.
  - [Provável] Spring Boot 3.5.0 está desatualizado em patch (versão atual não verificada).
- **Proposta:** fixar SHAs, adicionar `dependabot.yml` (maven + github-actions), adicionar `distributionSha256Sum`, condicionar a aprovação ao sucesso do `pr-gate` ou remover o bot, e subir o Boot para o último 3.5.x.

### 10. Itens menores — Baixo

- **Sem LICENSE** (README linha 125 admite) [Certeza]. Escolher licença antes da publicação.
- **Código redundante:** `IntakeDecision.sameBody` só usado em testes e público por estar em interface. `httpStatus` devolve `OptionalInt` nunca vazio. `MemoryIdempotencyStore` usa `ConcurrentHashMap` com `synchronized` e mapa paralelo `expiresAt`.
- **`docs/adr`** tem dois `ADR-0003`. O `adr-lint` proíbe apagar. Corrigir via novo ADR que marca a numeração, sem renomear.
- **`tenant_id`** fora da PK `(source, key)`. Ativar depois exige migrar a PK.
- **Replay após 24h** devolve corpo vazio com `Content-Type: application/json`. Omitir o content-type quando o corpo for vazio.
- **[Suposição]** Spring Security no consumidor bloquearia o `POST /webhooks/**` por CSRF. Documentar a exceção.

---

## Ordem sugerida

1. Itens 4 e 5 (pequenos, isolados, sem mudar contrato).
2. Item 3 (reordenar autenticação, sem mudar contrato).
3. Item 2, parte do README e `lock_timeout`.
4. Item 1 (muda contrato, exige grant humano e ADR).
5. Itens 6 a 10.

## Como aplicar neste repo

- Qualquer mudança em `core/src/main/**`, `starter/src/main/**` ou `sample-app/src/main/**` exige `docs/holes-review/*.md` no mesmo diff (D12).
- `features/**/*.feature` e `openapi/openapi.yaml` são protegidos: mudança só com grant humano.
- Novo ADR precisa de Context, Decision, Consequences, Discarded e Status.

## O que está sólido

Comparação em tempo constante, fail-closed sem segredo, rotação com `expiresAt`, `SKIP LOCKED` no cleanup, truncamento consistente para micros nos tokens de fencing, e a ordem corpo, assinatura e chave dentro de `WebhookIntake`.
