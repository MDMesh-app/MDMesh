Follow [AGENTS.md](../AGENTS.md) and [CONTRIBUTING.md](../CONTRIBUTING.md) for all changes in this repository.

Key invariants:
- Keep `/agent/v1` strictly additive-only (`docs/adr/0009-agent-v1-contract-stability.md`).
- Put server validation and access checks where every caller passes (servlet filter, DAO write method, or database constraint), and return named refusal keys rather than raw messages.
- Add operator-visible changelog lines as files in `changes/` (`changes/README.md`); never edit `CHANGELOG.md` directly.
- Never modify Liquibase changeSets from a prior release.
- Keep upstream licence headers intact and run `scripts/licenses/headers.py check`.
- Keep changes focused on one logical change and report only the checks you actually ran.
