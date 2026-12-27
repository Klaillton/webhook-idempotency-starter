# ADR-0006: Which file ADR-0003 names

## Status

Accepted — 2026-12-27

## Context

`docs/adr/` has two files whose names start with ADR-0003:

- `ADR-0003-pit-equivalent-mutants.md`, Accepted — 2026-11-15. It approves three equivalent PIT mutants.
- `ADR-0003-product-decisions-v0.1.md`, Superseded by ADR-0004 — 2026-11-17. It is the first copy of the missing-key, tenant, and retention text.

The audit of 2026-12-10 recorded the shared number. adr-lint rejects deleting an ADR, and a rename would drop the path that was reviewed. ADR-0004 already holds the accepted product text and says the earlier file stays, superseded, and is not deleted. This record says which file the number 0003 means. It does not rename either file and it does not reopen those decisions.

## Decision

- "ADR-0003" means `docs/adr/ADR-0003-pit-equivalent-mutants.md` only.
- `docs/adr/ADR-0003-product-decisions-v0.1.md` keeps that path. It stays superseded by ADR-0004. It is not deleted and not renamed.
- Missing key, tenant, and retention are cited as ADR-0004.
- A new ADR takes the next integer that no filename uses. 0003 is not issued again.

## Consequences

- Later text cites the PIT approval as ADR-0003 and the product decisions as ADR-0004.
- Both historical files remain in `docs/adr/`. The directory still shows the shared prefix. The status line of each file says which one is accepted.
- ADR-0005, in the same change, is the next product number after ADR-0004. This record is ADR-0006.

## Discarded

- Deleting `ADR-0003-product-decisions-v0.1.md`. adr-lint treats deletion as a failure. Superseded is the end state the lint allows.
- Renaming that file to ADR-0004, or renaming the PIT file. ADR-0004 already has its own path, and a rename would hide the reviewed path.
- Marking both files Accepted under 0003. Only the PIT record is the accepted ADR-0003.
- Restating the PIT approval or the product decisions here. Those texts stay in ADR-0003 and ADR-0004.
