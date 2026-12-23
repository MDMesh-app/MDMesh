# Repository Structure

<sub>[← README](README.md) · [Deploy](DEPLOY.md) · [Upgrading](docs/UPGRADING.md) · [Operations](docs/OPERATIONS.md) · **Structure** · [Contributing](CONTRIBUTING.md) · [Releasing](RELEASING.md) · [ADRs](docs/adr)</sub>

This is a **monorepo** for an MDM product derived from an upstream open-source MDM ([NOTICE](NOTICE)). It contains four
cooperating planes plus shared protocol and docs.

```
.
├── server/  common/  jwt/  notification/  plugins/   # PLANE 1 — Control plane (forked upstream, Java/Jersey/PostgreSQL)
│   pom.xml                                            #   (existing Maven multi-module project, builds launcher.war)
├── web/                                               # PLANE 2 — Admin frontend (new, React + Vite + TypeScript)
├── agent-android/                                     # PLANE 3 — Device agent (new, Kotlin Device-Owner app)
│   └── (remote-control transport lives in :remote)    # PLANE 4 — Remote control (planned: WebRTC + coturn, signaling over WebSocket)
├── proto/                                             # Shared protocol: capability matrix + command model (source of truth)
├── supervisor/                                        # Updater + recovery page (Node): polls releases, verifies, applies/rolls back
├── install/                                           # Native installer/uninstaller, shared shell libs (lib/), seed SQL, email templates,
│                                                      #   options.json (the installers' answers contract)
├── release/                                           # Release tooling: manifest build/sign/verify, APK checksum, minisign.pub,
│                                                      #   the released-migration check
├── changes/                                           # The next release's changelog lines, one file each (changes/README.md);
│                                                      #   towncrier (pyproject.toml, uv.lock) renders them into CHANGELOG.md
├── scripts/                                           # Dev + CI helpers: Agent v1 e2e, dev seed, edge check, supervisor smoke, release manifest check, shots/, readme/;
│                                                      #   and, for operators, pg-upgrade-18.sh (a Docker install's one-time PostgreSQL 14 → 18 move)
├── tests/native/                                      # T2 rig: native install/upgrade in throwaway systemd containers
├── tests/installer-answers/                           # T0: install/options.json against the installers (dry runs only)
├── docs/adr/                                          # Architecture Decision Records (one-way-door choices)
├── docs/icons/                                        # Icons the README uses, from Lucide (LICENSE; credited in NOTICE)
└── docker/  docker-compose*.yml                       # Docker stack; dev = docker-compose.dev.yml overlay + docker/dev.env (docs/DEV.md)
```

`setup.sh` (Docker or `--native`) and `quickstart.sh` (published images) at the root are the install entry points.

## The four planes

| Plane | Path | Tech | Status |
|-------|------|------|--------|
| 1. Control plane | `server/` + `common/ jwt/ notification/ plugins/` | JDK 17, Jersey/JAX-RS, Guice, MyBatis, PostgreSQL, Liquibase | Forked from upstream + extended; REST-only (legacy AngularJS UI removed) |
| 2. Admin frontend | `web/` | React 19, Vite, TypeScript | New, from scratch — the console |
| 3. Device agent | `agent-android/` | Kotlin, coroutines, Hilt, WorkManager, kotlinx.serialization | New, with parts ported from the upstream agent (see [NOTICE](NOTICE)) |
| 4. Remote control | `agent-android/remote/` + server signaling | MediaProjection + AccessibilityService, WebRTC, coturn | Stubbed |

## Two load-bearing architecture patterns

- **Capability-abstraction layer** (`agent-android/policy/`): each policy directory holds an interface with
  `SDK_INT`-gated strategies. A new Android version swaps one strategy instead of a rewrite. Outside tests, the
  `DevicePolicyManager` setters listed in `agent-android/config/detekt/dpm-writes.yml` are called only in `DpmWrites`
  (`agent-android/devicepolicy/`), which skips a value already set on verified API levels. Each Android module's
  `detektDebug` fails on a call anywhere else in its app code. Other `DevicePolicyManager` calls are direct.
- **Server-driven command model + capability handshake** (`proto/`): the device advertises a
  capability matrix on check-in; the server only issues commands the device advertises. The
  protocol is versioned and schema-evolvable so old agents degrade gracefully.

## Why the existing server stays at repo root

The inherited Maven project (root `pom.xml` + `common/ jwt/ notification/ plugins/ server/`) is
mature and its build/install scripts assume these paths. Nesting it under `server/` is a
deferred, optional cleanup — not worth the churn during foundation. New components get their
own top-level directories.

## Build & verify

See `docs/DEV.md` for the local dev loop. Server builds with Maven, web with npm/Vite, agent
with Gradle + the Android SDK. CI (`.github/workflows/`) runs in tiers: T0 builds and unit-tests the
planes a change touches, T1 runs the Agent v1 end-to-end suite, T2 the native install/upgrade rig. See
"CI" in [CONTRIBUTING.md](CONTRIBUTING.md#ci).
