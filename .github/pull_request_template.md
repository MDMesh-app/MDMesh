<!--
  Contributing to MDMesh? See CONTRIBUTING.md for build commands, CI tiers, and review rules.
  Using a coding agent? Point it at AGENTS.md before making changes.
  Keep pull requests small and focused on one logical change.
-->

## Summary

<!-- What changed and why? Link the tracking issue or discussion if there is one. -->

Closes #

## Scope

**Change type**

- [ ] Bug fix
- [ ] Feature
- [ ] Docs
- [ ] Refactor / chore

**Planes touched**

- [ ] Server / API
- [ ] Console (`web/`)
- [ ] Android agent
- [ ] Supervisor
- [ ] Install / CI / docs

## Testing

<!--
  List the exact commands you actually ran and their results.
  Examples:
    - mvn -pl common,server test -DfailIfNoTests=false -Dtest=...
    - cd web && npx tsc -b --noEmit && npm test
    - cd agent-android && ./gradlew :proto:test :core:test detekt
    - cd supervisor && node --test
  For a bug fix, name the test that fails without the fix.
  For UI changes, attach a screenshot or short clip below.
-->

-

## Changelog

<!--
  Path to the changes/<slug>.<type>.md fragment (see changes/README.md):
  upgrading, heads-up, security, new, fixes, or under-the-hood.
  Write "none" if operators will not notice this change.
-->

## Checklist

- [ ] Focused on one logical change
- [ ] Ran tests for the touched plane(s) and `scripts/licenses/headers.py check`
- [ ] Updated docs if behavior, configuration, or the API changed
- [ ] Kept `/agent/v1` additive-only (see `docs/adr/0009-agent-v1-contract-stability.md`), or no wire change
- [ ] Did not edit `CHANGELOG.md` directly or modify released Liquibase changeSets
- [ ] Reviewed the full diff myself and verified the checks listed above (including any AI-assisted edits)
