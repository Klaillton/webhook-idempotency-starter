# Auditorias

Relatórios de auditoria externa, um arquivo por data: `YYYY-MM-DD-<tema>.md`.

Esta pasta fica **fora** de `docs/holes-review/**` e `docs/adr/**` de propósito:

- `docs/holes-review/**` é glob protegido para agentes (`gauntlet.config.json`).
- `docs/adr/**` passa pelo `adr-lint` (seções obrigatórias; ADR não pode ser apagado).

Uma auditoria é um diagnóstico com propostas. Uma proposta só vira mudança quando um PR a implementa, com o `holes-review` e o ADR correspondentes.

| Data | Arquivo | Escopo |
|---|---|---|
| 2026-12-10 | [2026-12-10-auditoria-geral.md](2026-12-10-auditoria-geral.md) | core, starter, sample-app, CI e docs |
