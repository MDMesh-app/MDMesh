# Contributing to MDMesh

<sub>[← README](README.md) · **Contributing** · [Development](docs/DEV.md) · [Structure](STRUCTURE.md) · [Releasing](RELEASING.md) · [Code of Conduct](CODE_OF_CONDUCT.md)</sub>

Code, documentation, bug reports, and ideas all help. This guide takes you from a fresh clone to a green pull request.

| If you want to… | Start here |
|---|---|
| **Report a bug** | Open a [bug report](https://github.com/MDMesh-app/MDMesh/issues/new?template=bug_report.yml) with your version, deployment mode, and logs. |
| **Suggest a feature** | Open a [feature request](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml) starting with the problem you hit. |
| **Ask a usage or setup question** | Start a thread in [GitHub Discussions](https://github.com/MDMesh-app/MDMesh/discussions) (see [SUPPORT.md](SUPPORT.md)). |
| **Send code or docs** | Read the sections below, then open a focused PR against `main`. |
| **Report a security vulnerability** | Follow [SECURITY.md](SECURITY.md) — never file security issues publicly. |
| **Use a coding agent** | Point it at [AGENTS.md](AGENTS.md) (also loaded via `CLAUDE.md` and `.github/copilot-instructions.md`). |

**On this page:** [Repository layout](#repository-layout) · [Build and test](#build-and-test) · [Workflow](#workflow) ·
[Rules and checks](#rules-and-the-checks-that-hold-them) · [Dependency updates](#dependency-updates) ·
[An easy PR](#what-makes-a-pr-easy-to-merge) · [Docs screenshots](#regenerating-the-docs-screenshots)

---

## Repository layout

MDMesh is a monorepo with four planes (full map in **[STRUCTURE.md](STRUCTURE.md)**):

| Path | Plane | Stack |
|------|-------|-------|
| `common/`, `server/`, `jwt/`, `notification/`, `plugins/` | Control plane (server / REST API) | Java · Jersey · Guice · MyBatis · PostgreSQL |
| `web/` | Admin console | React · TypeScript · Vite |
| `agent-android/` | Device agent | Kotlin · coroutines · WorkManager (Gradle) |
| `supervisor/` | Updater / recovery service | Node (zero deps) |
| `proto/`, `docs/adr/` | Protocol source of truth + decision records | — |

Read the relevant ADR in [`docs/adr/`](docs/adr) before changing a load-bearing area (signing, device IDs, the
agent contract, etc.).

**Maintaining a fork?** Add console pages, tabs and sections in `web/src/extensions/` and server plugins in
`plugins/fork/`, so you never edit core files: [web/EXTENDING.md](web/EXTENDING.md) is the guide. A change to
`@mdmesh/console` or a slot contract in core follows its stability rules (one release of deprecation, a CHANGELOG
line).

---

## Build and test

You only need the toolchain for the plane you're touching; [docs/DEV.md](docs/DEV.md) sets it up and runs the dev
stack.

| Plane | Run from | Test | Type-check / build |
|-------|----------|------|--------------------|
| Console | `web/` | `npm test` (vitest; also [the runtime check](#dependency-updates)) | `npx tsc -b --noEmit` · `npm run build` |
| Server | repo root | `mvn -pl common test` · `mvn -pl server -am test` (fast, DB-free) | `mvn -pl server -am compile` · `mvn -pl server -am package -DskipTests` (the WAR) |
| Agent | `agent-android/` | `./gradlew :proto:test :core:test` · `./gradlew detekt detektDebug` | `./gradlew :app:compileDebugKotlin` · `./gradlew :app:assembleDebug` (debug APK) |
| Supervisor | `supervisor/` | `node --test` | the image + smoke test, below |
| Whole stack | repo root | `docker compose --env-file docker/dev.env up -d --build` and `scripts/dev-seed.sh`, then `scripts/agent-v1-e2e.sh http://localhost:8080` | — (the bring-up builds the images) |

- **Console:** run `npm install` first.
- **Server:** run `cp -n server/build.properties.example server/build.properties` once. A full server run needs
  PostgreSQL: use the dev stack. `.mvn/maven.config` makes Apache Maven 3.9 and later retry longer when Maven Central
  answers 429 (`tests/maven-retry/run.sh` checks it), and fail a download that stops sending for 2 minutes rather than
  30. Debian's packaged Maven uses the Wagon transport instead, which ignores the retry setting and keeps its own
  30-minute read timeout (`maven.wagon.rto`).
- **Supervisor image**, from the repo root:

  ```bash
  docker build -f docker/supervisor.Dockerfile -t mdmesh-supervisor:dev . \
    && scripts/supervisor-smoke.sh mdmesh-supervisor:dev   # boots the image the way compose runs it
  ```

- **Whole stack** is the dev stack. `./setup.sh` is the production installer instead (see [Install MDMesh](docs/INSTALL.md)).

---

## Workflow

1. **Branch** off `main` (`feat/…`, `fix/…`, `docs/…`). Don't commit to `main` directly.
2. **Make focused changes** that match the style of the code around you. Each change keeps the
   [rules](#rules-and-the-checks-that-hold-them).
3. **Test what you touched.**
4. **Update docs** when you change behavior, config, or the API.
5. **Add a changelog line** as a file in [changes/](changes/README.md), not in CHANGELOG.md: one short line for the
   people running MDMesh, named for its section (`changes/kiosk-reboot.fixes.md`), or "none" in the PR if they won't
   notice. The release renders the files into CHANGELOG.md. Releases go out every three weeks
   ([release cycle](RELEASING.md#release-cycle)).
6. **Open a PR** against `main` using the [PR template](.github/pull_request_template.md).

### CI

| Tier | Workflow | What it runs | When |
|------|----------|--------------|------|
| **T0** | `t0-fast.yml` | Parallel build + DB-free tests per touched plane (agent: detekt too), parallel `edge-host` and `edge-installers` (Caddy, compose, installer contracts), supervisor smoke, `changelog`, `migrations`, `a11y`, and `arm64` image checks | Every PR and push to `main` |
| **Licences** | `licences.yml` | Upstream licence headers and change notices (`scripts/licenses/headers.py check`) plus the licence script tests | Every PR and push to `main` |
| **T1** | `t1-e2e.yml` | Live server + PostgreSQL end-to-end checks (`agent-e2e`, `proxy-e2e`, `rollback-e2e`, `pg-upgrade`, `maven`), isolated from your dev stack ([Agent v1 loop](docs/DEV.md#end-to-end-agent-loop-agent-v1)) | PRs and pushes to `main` that touch the server, `proto/`, `install/` or the dev stack |
| **T2** | `t2-native.yml` | The [native rig](docs/DEV.md#t2-native-rig-native-install--upgrade): fresh install, upgrade, killed upgrade, on Debian 12, Debian 13 and Ubuntu 24.04 | PRs that touch the installers, the rig or a `pom.xml`; nightly; by hand; before every release ([RELEASING.md](RELEASING.md)) |

The exact triggers are the path filters in each workflow under `.github/workflows/` (the `paths` job in T0/T1,
`on.pull_request.paths` in T2). In T0 and T1, a change under `.github/`, to a compose file, a lockfile, a `package.json`, a `tsconfig*.json` or a
file named `Dockerfile*` runs everything (`docker/*.Dockerfile` goes through each plane's own filter).
A failed T1 uploads its logs as the `t1-e2e-logs` artifact, and a red T1 on `main` opens a tracking issue.
A red T2 on `main` (the nightly, or a run by hand) opens or updates a tracking issue too, labelled `ci-t2`.

### Commit messages

Short, imperative, prefixed: `feat:`, `fix:`, `docs:`, `refactor:`, `test:`, `chore:`. Explain the
*why* in the body when it isn't obvious.

### <a id="the-one-hard-rule-the-agent--server-contract-is-additive-only"></a>The agent ↔ server contract is additive-only

The `/agent/v1` contract must keep older agents working: **new request fields are optional and defaulted; never
remove, rename or repurpose a field, and never add a required one.** A real break means a new `/agent/v2`. A golden
contract test enforces this in CI ([ADR-0009](docs/adr/0009-agent-v1-contract-stability.md)).

---

## Rules and the checks that hold them

The middle column names what fails in CI when a change breaks a rule. "Review" means no check can see the break, so
the reviewer looks for it.

When review finds the same mistake twice, we add a check and change its row.

| Rule | What fails when it breaks | Written in full |
|---|---|---|
| The `/agent/v1` contract is additive-only. | `AgentV1ContractTest` (server) for the fields it reads; Review for the rest | [The contract rule](#the-agent--server-contract-is-additive-only) |
| A wire change goes in the open release's row of proto/VERSIONING.md. | Review; `AgentProtocolVersionTest` holds the advertised version to the highest row | [proto/VERSIONING.md](proto/VERSIONING.md) |
| A format that two planes read has one shared file that each reader's test loads. | Review; the readers' tests fail when they disagree | [Shared vectors](proto/README.md#shared-vectors) |
| Every private route passes `AuthFilter`, and a plugin's private routes also pass `PluginAccessFilter`. | `PrivateRouteFilterTest` (server) for Guice and resource routes; Review for `web.xml` servlets | |
| Every route sits below a `private` segment or is listed as public on purpose. | `PublicRouteInventoryTest` (server) | |
| A check goes where every caller passes. | Review | [Where server checks go](#where-server-checks-go) |
| A write that changes several rows runs in one transaction. | Review | [Where server checks go](#where-server-checks-go) |
| A server refusal sends a key that names what happened. | Review | [Where server checks go](#where-server-checks-go) |
| Every non-final field on `Configuration` is classified in `common/src/test/resources/config-field-use.json`, and every field with an editor row agrees with `web/src/data/configFields.ts`. | `ConfigurationFieldUseTest` (common) and `web/src/data/configFields.test.ts` (web) | [Promoting a legacy column](#promoting-a-legacy-configuration-column) |
| Console text goes through react-intl. | `web/src/i18n/literals.test.ts` fails when a file's count of raw text passes its baseline; Review for the rest | [Translatable text](web/README.md#translatable-text) |
| Console CSS uses the design tokens. | `npm run lint:css` (web) | |
| Console pages pass axe (WCAG 2.0-2.2 A/AA) in a real browser. | The `a11y` job for the pages it sweeps (light, 1280 px); Review for the rest | |
| A console test ends only after every API call it started through `stubApi` is answered or aborted. | The guard in `web/src/test/dom.ts` for the last `stubApi`; Review for earlier ones | |
| Outside tests, the agent calls the setters in `agent-android/config/detekt/dpm-writes.yml` only through `DpmWrites`. | `detektDebug` (agent) | |
| Kotlin you add passes detekt. Older findings stay in `agent-android/config/detekt/baseline.xml`. | `detekt` (agent) | |
| The functions `quickstart.sh` copies from `install/lib/` and `supervisor/mode-guard.sh` stay verbatim copies. | A copy check in the `edge` job | |
| The postgres service in `docker-compose.yml` is a verbatim copy of `docker-compose.release.yml`'s. | A copy check in the `edge` job | |
| Third-party images in the compose files are pinned by index digest. | A digest check in the `edge` job | |
| `install/options.json` matches the installers' questions. | The answers contract check in the `edge` job | |
| `TOMCAT_VER` in install/install-native.sh moves with the server image's `tomcat` tag. | A Tomcat pin check in the `edge` job | [Dependency updates](#dependency-updates) |
| A file kept from the upstream project keeps its header, and carries a change notice once MDMesh changes it. | `scripts/licenses/headers.py check` | [docs/licenses/policy.md](docs/licenses/policy.md) |
| Every third-party component in the WAR, the console or the APK is under a license that `docs/licenses/allowed.txt` lists. | `scripts/licenses/inventory.py` in each build | [docs/licenses/policy.md](docs/licenses/policy.md) |
| A change that operators notice has a line in `changes/`, never an edit to CHANGELOG.md. | Review; the `changelog` job fails a bad fragment, a line under Unreleased or a changed release | [Workflow](#workflow) |
| Docs change with the behavior, config or API they describe. | Review | [Workflow](#workflow) |
| An operator step on update also goes in docs/UPGRADING.md. | Review | |
| A new directory, script, test harness, workflow, plugin or agent module gets a line in STRUCTURE.md. | Review | [STRUCTURE.md](STRUCTURE.md) |
| A behavior change has a test in the plane's existing suite, with its existing helpers. | Review | |
| A fix's test fails without the fix. | Review | |
| One logical change per PR, kept small: a few hundred lines of non-test code. | Review | |
| A large feature starts with an issue or a discussion. | Review | |
| A UI change has a screenshot or a short clip in the PR. | Review | |
| Code follows "How we like code". | Review | [AGENTS.md](AGENTS.md#how-we-like-code) |
| A change respects any relevant ADR. | Review | [docs/adr/](docs/adr) |
| Security issues go through SECURITY.md, never a public issue or PR. | Review | [SECURITY.md](SECURITY.md) |

### Where server checks go

Put a check in the code that every caller passes through. That code is a servlet filter on the route prefix, the DAO
method that does the write, or a database constraint.

A check in one resource method can be skipped by another route. A check only in the console can be skipped by an API
client.

A write that changes several rows runs in one transaction. Then a failure leaves no half-written record.

When the server refuses a request, it sends a message key that names what happened, such as
`error.duplicate.customer.name`. The console turns the key into words.

The words for keys that many pages share are in `web/src/api/errorText.ts`. The page or API module that makes the
request holds the words for its own keys.

Some older code breaks these three rules. Follow the rule, not that code.

### Promoting a legacy configuration column

A legacy `Configuration` column may gain MDMesh agent meaning only if:

1. On upgrade, existing stored values change no enrolled device.
2. Any stored value that newly reaches something MDMesh generates (such as an enrollment QR) is validated or filtered,
   and named in [docs/UPGRADING.md](docs/UPGRADING.md).

Otherwise, add a new nullable column or a key under `configurations.policies` (`CorePolicies`).

When adding or promoting a configuration field:

- Classify it in `common/src/test/resources/config-field-use.json` (and add a base fixture line or per-field `sample`
  when a new `DesiredConfigBuilder` branch is needed).
- If the field has an editor row, classify it with `use` in `web/src/data/configFields.ts` (server-only `other` and
  `unread` fields stay in `config-field-use.json` only), set `replacedBy` on any legacy row the new feature replaces,
  and list every `agent` column in [docs/agent-architecture.md](docs/agent-architecture.md).

---

## Dependency updates

Dependabot opens grouped PRs every Monday ([`.github/dependabot.yml`](.github/dependabot.yml)).

- **T0 green is not enough** for a runtime library crossing a minor/major. Also run that plane's runtime check:

  | Plane | Runtime check |
  |-------|---------------|
  | Web | `cd web && npm run build && cd ../scripts/shots && npm install && npx playwright install chromium && node capture.mjs --check` |
  | Server | the `t1-e2e` workflow (`agent-e2e` job) green on the PR |
  | Agent | install the APK on a device/emulator and complete a check-in |

- **Ignored lines wait for their migration.** Each `ignore` names the migration that lifts it; remove it in that
  migration's PR, never piecemeal. The `agent-toolchain` group (AGP 9 and everything coupled to it) stays red until
  the AGP 9 migration and is never merged piecemeal.
- **Licences.** Every build checks its third-party components against
  [docs/licenses/allowed.txt](docs/licenses/allowed.txt) and fails in CI on any other licence (Liquibase 5 and later is
  FSL, for one). [docs/licenses/policy.md](docs/licenses/policy.md) says what to do then, and how to update the
  inventory when `t0-fast` warns that the components changed.
- **One JDK, one Node line.** The server is **JDK 17** everywhere. Node is the current LTS (today **24**); every place
  that names it (`web/package.json` `engines`, `@types/node`, both Node images, the native installer's `NODE_VER`)
  moves in one PR, a few months after the next even line becomes LTS.
- **Native Tomcat.** `TOMCAT_VER` in install/install-native.sh moves with docker/server.Dockerfile's `tomcat` tag
  (t0-fast fails until it does): push it into the Dependabot PR, with `TOMCAT_SHA` from Apache's own `.sha512`, checked
  first with `gpg --verify apache-tomcat-X.tar.gz.asc` against downloads.apache.org/tomcat/tomcat-9/KEYS. Compare `tar tzf` of the old and new tarballs: a name gone from
  bin/ or lib/ needs the installer to remove it.
- **Base images float**, so rebuilds pick up patches. The edge's `caddy` image is pinned, so the Caddyfile parser only
  changes through a Dependabot PR that T0's `edge` check has passed.
- **Vendored CI actions** (`.github/actions/ci-kit/`) change only by re-running `scripts/vendor.sh` in the
  upstream ci-kit repository (see `.github/actions/ci-kit/VENDORED.txt`).

---

## What makes a PR easy to merge

A PR is easy to merge when it passes CI and keeps every row of
[Rules and the checks that hold them](#rules-and-the-checks-that-hold-them).

New here? Look for **good first issue**, or open a discussion before a large change.

### What to expect after you open something

- A first maintainer reply within a week. If it's been longer, a polite ping is welcome.
- CI doesn't run automatically on a **first-time contributor's** PR (GitHub's default); a maintainer approves it.
- `main` is protected against force-pushes and deletion. Maintainers land small fixes on `main` directly; everything
  else goes through a PR.

---

## Regenerating the docs screenshots

Every screenshot and diagram in the README comes from `docs/readme/`, and
[scripts/readme/README.md](scripts/readme/README.md) is the one place that says how they are made. In short:
`scripts/readme/generate.sh --build` builds the console and captures it against sample data.

Both that generator and the full-page screenshots in `docs/screenshots/` (which the README doesn't use) render the
real console through the harness in `scripts/shots/`. To redo the full-page ones:

```bash
cd web && npm run build          # build the SPA first
cd ../scripts/shots && npm install && npx playwright install chromium && node capture.mjs
```

The screenshots come out in the light theme (`node capture.mjs --theme dark` for dark).

### Page behaviour checks

Behaviour checks for every page run against the same fixtures: `node scripts/shots/v2-parity/run.mjs --build` from the
repo root.

`--with-fixture` adds a check of every extension slot in a build that has the test fixture extension
(`web/src/ext/__fixtures__/demo`) as a fork's folder: `node scripts/shots/v2-parity/run.mjs --with-fixture extensions`
runs only that one. The normal build never has the fixture.

---

Participation in this project is governed by the [Code of Conduct](CODE_OF_CONDUCT.md). By contributing, you agree
that your contributions are licensed under the project's [Apache-2.0 license](LICENSE).
