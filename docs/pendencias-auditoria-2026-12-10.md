# Pendências da auditoria de 2026-12-10

Origem: [auditoria geral de 2026-12-10](audits/2026-12-10-auditoria-geral.md), revista no `main` em `aa01eab`.
Decisões: veredicto do Challenge sobre os achados 1 e 2 (10/12/2026) e aceitação do Dante de documentar o limite do achado 1 por agora.

Este ficheiro é um plano de trabalho, não um ADR. Cada linha que mude código ou contrato entra num PR próprio, com o `holes-review` exigido. `features/` e `openapi/openapi.yaml` só mudam com grant humano.

## 1. Decidido

| Achado | Decisão | Onde fica |
|---|---|---|
| 1. Replay GitHub com `X-GitHub-Delivery` forjado | Não deduplicar por body na v0.1: juntaria eventos legítimos diferentes com o mesmo body. A reentrega da GitHub mantém o mesmo `X-GitHub-Delivery`, por isso a deduplicação por chave cobre as reentregas legítimas. O risco fica só em quem captura um body assinado e o reenvia com outro GUID. | Documentar no README e num ADR novo |
| 2. 409 e lease não aparecem no caminho Postgres | Na v0.1 só se corrige o README. Sem `lock_timeout`, porque transformaria em 409 um duplicado que hoje espera e recebe o resultado, contra o cenário `overlapping deliveries of the same key run the handler once`. | README |
| 10. Sem LICENSE | Já decidido: "All rights reserved", sem ficheiro LICENSE. | Nada |

## 2. Para tratar na v0.1

| Ordem | Achado | O quê | Sítio | Muda contrato? |
|---|---|---|---|---|
| 1 | 4. Header Stripe malformado dá 500 | Em `withinTolerance`, apanhar `DateTimeException` e `ArithmeticException` e devolver `false` (401). Teste com `t=±Long.MAX_VALUE`. | `core/.../StripeSignature.java` | Não |
| 2 | 5. Configuração sem validação | Validar no arranque: segredo não vazio, lease positiva, limite de body entre 0 e `Integer.MAX_VALUE - 1`, pelo menos um segredo ativo por source. No `sample-app`, ler os segredos de variável de ambiente sem default. | `starter/.../WebhookIdempotencyProperties.java`, `sample-app/.../application.yml` | Não |
| 3 | 3. Parser JSON da Stripe antes da assinatura | Extrair a chave só depois da assinatura verificada e pôr limite de profundidade no parser. Teste: body muito aninhado sem assinatura dá 401, nunca 500. | `starter/.../WebhookController.java` (linha 110), `core/.../StripeEventId.java`, `core/.../WebhookIntake.java` | Não |
| 4 | 2 e 7. README diverge do código | Tirar ou qualificar o 409. Trocar "exactly-once" por efeito único para escritas na mesma transação, e dizer que efeitos fora da base de dados ficam de fora. Dizer que a chave vem de `X-GitHub-Delivery` na GitHub e do `id` do evento na Stripe, não de `Idempotency-Key`. Documentar o limite do achado 1. | `README.md` | Não |
| 5 | 1. Limite da chave GitHub | ADR novo com Context, Decision, Consequences, Discarded e Status: a chave vem de um header não autenticado; mitigação do lado da app (identificador dentro do body assinado, efeitos idempotentes no negócio). | `docs/adr/` | Não |
| 6 | 6. Métricas | Emitir os cinco contadores do SDD, com os nomes que lá estão. Fontes não configuradas usam a tag `source=unknown`, porque o nome da source vem do URL e o cliente controla-o. | `docs/sdd/Observability.md` | Não |

## 3. Para medir antes de decidir

- **Achado 2, conexões presas.** Mandar uma rajada de duplicados contra a mesma chave, com o pool Hikari por defeito, e medir se as conexões se esgotam e quanto tempo ficam presas. Só com esse número se discute mudar a concorrência.
- **Achado 2, cenário do 409.** O cenário `a delivery still in progress is rejected` descreve um estado que o caminho Postgres nunca torna visível. Decidir com o Dante se fica documentado como inalcançável ou se muda. Não se mexe em `features/` sem grant humano.

## 4. Adiado para a v0.2

- Achado 2, fluxo em duas fases: perde a atomicidade entre o handler e o registo. Só com ADR e decisão do Dante.
- Achado 8, cópias do body.
- Achado 10, itens menores: código redundante, dois `ADR-0003` (resolver com um ADR novo, sem renomear), `Content-Type` no replay com body vazio, CSRF do Spring Security no consumidor.
- Achado 10, `tenant_id` fora da PK: é decisão do ADR-0004, fica dormente.

## 5. CI e release (Ops) — auditoria de 10/12, achado 9

### Antes da release v0.1
- [ ] Voltar a correr o build do `aa01eab` no `main` (vermelho desde 10/12 17:29 Lisboa, falha no download do Maven 3.9.16).
- [ ] Cachear o Maven do wrapper no `pr-gate.yml`: `actions/cache` com `path: ~/.m2/wrapper` e `key: mvnw-${{ hashFiles('.mvn/wrapper/maven-wrapper.properties') }}`. É a segunda vez que o download falha.
- [ ] Fixar por SHA o `actions/checkout@v4` e o `actions/setup-java@v4` no `pr-gate.yml`, como já faz o `policy-base.yml`. Os dois estão deprecated (Node 20).
- [ ] Acrescentar `distributionSha256Sum` ao `.mvn/wrapper/maven-wrapper.properties`.
- [ ] Pôr o `build` nos checks obrigatórios do ruleset. Hoje só o `policy-base (base-run, PR)` é obrigatório, por isso um PR com o build vermelho pode entrar. Decisão do Dante.
- [ ] Maven Central: sem `<licenses>` no `pom.xml` o publish é rejeitado. A licença está decidida ("All rights reserved"), falta ver como declará-la no POM. Faltam também os metadados do POM (name, description, url, developers, scm). GPG e token Sonatype só por GitHub Secrets.

### v0.2
- [ ] `.github/dependabot.yml` (maven e github-actions).
- [ ] Subir o Spring Boot de 3.5.0 para 3.5.16. O `pom.xml` é protegido pelo deps-lock.
- [ ] `reviewer-approve.yml`: mantém-se, porque o ruleset exige review de code owner. Fazê-lo esperar pelo `pr-gate` verde é opcional.

Qualquer PR que mexa em `.github/` precisa da label `policy-change-approved` e do approve do Dante no head.
