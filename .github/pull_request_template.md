<!-- Thanks for contributing to MDMesh! Keep PRs small and focused. -->

## What & why

<!-- What does this change, and why? Link the issue it addresses. -->

Closes #

## Changelog

<!-- The changes/<name>.<type>.md file this adds (changes/README.md), written for operators. Its type is its section:
     upgrading, heads-up, security, new, fixes or under-the-hood. Or "none". -->

## Type of change

- [ ] 🐞 Bug fix
- [ ] ✨ Feature
- [ ] 📖 Docs
- [ ] ♻️ Refactor / chore

## Affected plane(s)

- [ ] Server / REST API
- [ ] Admin console (web)
- [ ] Device agent (Android)
- [ ] Updater / recovery (supervisor)
- [ ] Deployment / setup / docs

## How it was tested

<!-- Commands you ran + results. e.g. `mvn -pl common test`, `npx tsc -b --noEmit`,
     `./gradlew :app:compileDebugKotlin`, `node --test`, manual steps.
     For a fix, name the test that fails without it. -->

## Checklist

- [ ] Focused on a single logical change
- [ ] Tests pass for the affected plane; new behavior has a test
- [ ] Docs updated if behavior, config, or the API changed
- [ ] **Agent contract:** no breaking change to `/agent/v1` (additive-only — see ADR-0009), or a new `/agent/v2` is introduced
- [ ] UI changes include a screenshot / clip below

<!-- Screenshots for UI changes: -->
