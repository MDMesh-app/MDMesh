# Dev environment

How to run each plane locally. You only need the toolchain for the plane you are changing. Test and build commands,
and what CI runs, are in [CONTRIBUTING.md](../CONTRIBUTING.md#build-and-test).

**On this page:** [Prerequisites](#prerequisites) · [Control plane](#1-control-plane-the-dev-stack) ·
[Admin frontend](#2-admin-frontend-react) · [Device agent](#3-device-agent-kotlin) ·
[Agent end-to-end loop](#end-to-end-agent-loop-agent-v1) · [Native rig](#t2-native-rig-native-install--upgrade) ·
[Behind your own proxy](#behind-your-own-proxy-docker-end-to-end)

## Prerequisites

| Plane | Needs |
|-------|-------|
| Control plane (server) | Docker + Docker Compose; bash, curl, python3, openssl and md5sum (GNU coreutils) for the scripts; JDK 17 + Maven to build on the host |
| Admin frontend (web)   | Node 24 (`engines` in `web/package.json`), npm |
| Device agent           | JDK 17, Android SDK (cmdline-tools; set `ANDROID_SDK_ROOT`, or `sdk.dir` in `local.properties`), an AOSP emulator or a factory-reset device |

## 1. Control plane (the dev stack)

```bash
docker compose --env-file docker/dev.env up -d --build    # build + start; the first boot runs Liquibase
scripts/dev-seed.sh                                        # first run: seed the database like the installers do
```

Pass `--env-file docker/dev.env` on **every** compose command for the dev stack. It replaces `.env`, so a
production `.env` in the same checkout is never read.

| What | Where |
|------|-------|
| Console | <http://localhost:8088>, login **admin / admin** (after `scripts/dev-seed.sh`) |
| API (direct to Tomcat) | <http://localhost:8080/rest/> |
| Postgres | `localhost:5432`, database, user and password `mdmesh` |
| Debugger (JDWP) | attach your IDE to `localhost:5005` |

Ports bind to `127.0.0.1`. If one is taken, export `DEV_WEB_PORT`, `DEV_API_PORT`, `DEV_PG_PORT` or
`DEV_DEBUG_PORT` first (shell variables override `docker/dev.env`). If you move the console, also export
`BASE_URL=http://localhost:<port>`.

### What the dev stack is

The production stack (`docker-compose.yml`) plus `docker-compose.dev.yml`, which publishes the loopback ports and the
debugger. `docker/dev.env` sets the project name `mdmesh-dev`, dev-only passwords and `:dev` image tags. Configuration
is environment only: change a value in `docker/dev.env` (or export it) and run the `up -d` command again.

### Everyday commands

```bash
docker compose --env-file docker/dev.env logs -f server              # server log
docker compose --env-file docker/dev.env up -d --build server        # rebuild + restart the server image
docker compose --env-file docker/dev.env down                        # stop; keeps the data
docker compose --env-file docker/dev.env down -v                     # reset: also deletes the dev database and files
```

### Before you reset or share a checkout

**`down -v` also deletes the server's data volume** (`/opt/mdmesh`: uploaded files and the JWT signing key), so the
next start generates a new key. If your shell exports `COMPOSE_PROJECT_NAME`, that beats the env file and `down -v`
deletes *that* project. Check first: `docker compose --env-file docker/dev.env config | head -1` must print
`name: mdmesh-dev`.

**Do not run the dev stack in a checkout that also runs a real install** (`./setup.sh` writes a `.env` there). The
`MDMESH_DEV` guard in `docker-compose.dev.yml` stops `up` and `config` without `--env-file docker/dev.env`, but not
`down -v`, `stop`, `rm`, `exec`, `logs` or `ps`. Without it, those act on the production project, even when they
name the dev file.

### Seeding

`scripts/dev-seed.sh` seeds with the installers' own code, then sets the admin password through the real first-login
flow: `admin`, or `DEV_ADMIN_PASSWORD` if you export it. It is safe to re-run. It refuses to run unless the containers
were created with `docker-compose.dev.yml`, so it never seeds a production install.

### Logging

The server logs to stdout at INFO, from `server/src/main/resources/log4j.xml`. For DEBUG, raise a level there locally
and use the fast Java loop.

Don't commit it: `LoggingConfigTest` fails unless the root and `AuditLogger` levels are INFO.

If an older dev stack ignores the change, recreate the server once:
`docker compose --env-file docker/dev.env up -d --force-recreate server`.

### Fast Java loop

Rebuilding the image runs the whole Maven build in Docker (over a minute). Instead, build on the host and copy the WAR
in; Tomcat reloads it within about 20 s:

```bash
cp -n server/build.properties.example server/build.properties     # once
mvn -pl server -am package -DskipTests
docker compose --env-file docker/dev.env cp server/target/launcher.war server:/usr/local/tomcat/webapps/ROOT.war
```

The copied WAR lasts until the container is recreated (`down`, or `up -d --build`).

### API reference (Swagger)

Swagger 2.0 (`/rest/swagger.json`, `/rest/swagger.yaml`) is off by default (`404`) and requires authentication even
when enabled (no UI is bundled). To export it on the dev stack, turn on `SWAGGER_ENABLED=1` and pass a session cookie
(`-b cookies.txt`) or JWT (`-H 'Authorization: Bearer …'`):

```bash
SWAGGER_ENABLED=1 docker compose --env-file docker/dev.env up -d server
curl --create-dirs -b cookies.txt -o /tmp/api/swagger.json http://localhost:8080/rest/swagger.json
docker run --rm -p 8081:8080 -e SWAGGER_JSON=/api/swagger.json -v /tmp/api:/api swaggerapi/swagger-ui   # → http://localhost:8081
```

Or open the file in editor.swagger.io. Restart without `SWAGGER_ENABLED=1` when finished to turn it back off.

## 2. Admin frontend (React)

```bash
cd web
npm install
npm run dev          # http://localhost:5173 with hot reload, proxied to the dev stack
```

The dev server proxies the API routes to the dev stack's Caddy (<http://localhost:8088>); point it elsewhere with
`VITE_DEV_PROXY_TARGET` (see `web/README.md`). It listens on every interface, so a phone on your LAN can open it. Run it
only on a network you trust.

## 3. Device agent (Kotlin)

```bash
cd agent-android
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell dpm set-device-owner com.mdmesh.agent.debug/com.mdmesh.agent.admin.AdminReceiver
adb shell am broadcast --include-stopped-packages \
  -a com.mdmesh.agent.action.ADB_ENROLL \
  -n com.mdmesh.agent.debug/com.mdmesh.agent.provisioning.AdbEnrollReceiver \
  --es com.mdmesh.SERVER_URL https://mdm.example.com \
  --es com.mdmesh.ENROLL_TOKEN <token>
```

Always pass `--include-stopped-packages` and full component class names (for a release APK, use
`com.mdmesh.agent/com.mdmesh.agent.admin.AdminReceiver` and
`com.mdmesh.agent/com.mdmesh.agent.provisioning.AdbEnrollReceiver`). Expect
`result=-1, data="enrolling"`; on real devices, turn USB debugging off after enrolling until the
`usbDebugging` policy is configured. The full ADB enrollment steps are in "ADB Device-Owner dev
enrollment loop" in `agent-android/README.md`. Without a QR code or ADB broadcast, the agent falls
back to `MDM_BASE_URL` baked into its build type (`agent-android/app/build.gradle.kts`).

A real device needs a server it can reach over HTTPS (see [Install MDMesh](INSTALL.md)): on Android 9 and later the
agent can't reach a plain `http://` server, and on Android 7.0 to 8.1 it talks to one unencrypted. The loopback dev
stack is enough for the scripted loop below.

## End-to-end agent loop (Agent v1)

On the dev stack, after `scripts/dev-seed.sh`:

```bash
scripts/agent-v1-e2e.sh http://localhost:8080      # expect "RESULT: PASS=<n> FAIL=0"
```

The script acts as the device, with `curl`: enroll, mint a token, queue a command, check in, ack, plus the command and
rollout scenarios. It signs in as `admin` with `ADMIN_PW` (default `admin`). If you seeded with `DEV_ADMIN_PASSWORD`, or
are testing another server, pass that password as `ADMIN_PW=<password>`.

CI runs this loop as tier T1 (see [CI](../CONTRIBUTING.md#ci)). The one step that needs a provisioned machine is the
**real on-device run**: enroll an AOSP emulator via ADB and watch a `policy.apply` reach the device and take effect.

## T2 native rig (native install + upgrade)

```bash
tests/native/run.sh debian-12 fresh       # distros: debian-12, debian-13, ubuntu-24.04
tests/native/run.sh debian-12 upgrade     # scenarios: fresh, upgrade, killed, update, update-resumed, rollback, nosystemd
T2_KILL_POINTS=mid-deploy,migrating tests/native/run.sh debian-12 killed
```

The rig runs the native install ([Without Docker](INSTALL.md#without-docker)) in a throwaway systemd
container that looks like a fresh VPS, with the documented command:
`sudo BASE_URL=… HTTP_PORT=… ./setup.sh --native -y`. An upgrade moves the checkout to the new commit and runs the same
command again without `BASE_URL` and `HTTP_PORT`: the upgrade must keep the base URL and port the install has.

| Scenario | What it proves |
|----------|----------------|
| `fresh` | The change installs on a clean host, which starts with no devices, and the admin can sign in. |
| `upgrade` | The release in `T2_FROM_REF`, then the change over it. The upgrade succeeds and keeps the data: a device enrolled before checks in after with its original secret; secrets, counts and the admin password are unchanged. Run without `HTTP_PORT`, `BASE_URL`, `GITHUB_REPO` or `GITHUB_TOKEN`, it keeps the port, the base URL and the updater settings. Duplicate configuration names stop it first, with the old release still serving and its database password still working. So does a failing database dump, with Keep and with Erase, which must leave the release's files as they were. A last run with Erase dumps the data, then replaces it. When the change moves Tomcat, the upgrade first runs offline (it must stop before the database step, the release still serving), and after it a half-done Tomcat swap must heal on a re-run; an operator's Tomcat files are kept. |
| `rollback` | The change installed, then the `T2_FROM_REF` release's installer over it: it succeeds, keeps settings, data and an operator's Tomcat files, and leaves the change's Tomcat in place. |
| `killed` | The same upgrade, SIGKILLed at each kill point and re-run once without `HTTP_PORT` or `BASE_URL`. Between the kill and the re-run, the database password in `ROOT.xml` must still open a connection, as the old server's next one would. Killed before the first write, the old release must also start again unchanged. Killed in the deploy, a re-run whose dump fails must leave the server stopped. The re-run must converge, keep the base URL and the updater settings, and pass every check. The points are listed in `tests/native/lib/guest.sh` (`bash tests/native/lib/guest.sh kill-points`). |
| `update` | The change installed, then `sudo ./setup.sh --update --native` over it, without `-y` and with stdin closed: it asks nothing, says it is an update, and keeps the port, the base URL, the data and the updater settings. The release it finds is the change itself as `v99.0.0`, from a local origin, signed with a throwaway key. Before it, the same update while another updater holds the install's update lock stops and changes nothing. |
| `update-resumed` | The same update after one that stopped halfway: the clone is already on `v99.0.0` and "no" is answered to the installer's question, which must leave the install as it was and say so. The update then names the release the install runs (its `installed-version` record), never the clone's tag. |
| `nosystemd` | On a host without systemd, the install first with PostgreSQL stopped, then read-only, then with `template1` busy: each must stop and say why on screen. Then the change installed and re-run: the installer starts Tomcat itself, which must not keep the update lock (so the re-run isn't refused) or the run's screen output. |

After every install the same checks run: the services are active, `/rest/public/name` answers 200, admin signs in,
no process keeps the update lock, and that version's `scripts/agent-v1-e2e.sh` passes.

**Always set `T2_FROM_REF`** to the release to upgrade from. The clone also carries the upstream project's tags (`v5.x`),
so "the newest tag" is not the last MDMesh release.

| Setting | Effect |
|---------|--------|
| `T2_FROM_REF` | Release to upgrade from. Required by `upgrade`, `killed` and `rollback`. |
| `T2_MIN_FREE_GB` | Refuses to start with less free space under the Docker root (default 8). |
| `T2_CACHE=1` | Shares Maven and npm caches between runs in the volumes `mdmesh-t2-cache-m2` and `mdmesh-t2-cache-npm` (remove them with `docker volume rm`). |
| `T2_M2_REPO` | A dedicated host directory holding a Maven repository. Never point it at your real `~/.m2`: the rig rewrites it. It is copied (not mounted) into the first container as root's `~/.m2/repository` before any install. After a converged install, the guest's repository replaces it and the rig writes the marker `<dir>.t2-saved`. Both directions are best-effort. CI keeps it with `actions/cache`, because Maven Central rate-limits GitHub's runners, so a warm guest rarely needs Central. A cache entry is uploaded only from `main`, on a key miss with that marker. The nightly run and a manual run on `main` refresh main's entries, which pull requests start from; run t2-native by hand on `main` to prime them after a pom change or a release. The nightly `debian-13 / fresh` cell runs without the cache, as a cold VPS would. |
| `T2_M2_SAVE=0` | With `T2_M2_REPO`: seeds, but never saves. CI sets it off `main`, and when the cache entry was an exact hit. |
| `T2_OUT` | Logs and `results.tsv` (default `/tmp/mdmesh-t2`, or `$TMPDIR/mdmesh-t2`). Each run writes to `<T2_OUT>/<container>/`. |
| `T2_STRICT=1` | Builds an upgrade's image without the old-release workarounds (see `tests/native/Dockerfile`). |
| `MDMESH_TEST_UBUNTU_MIRROR` | An Ubuntu mirror (e.g. `http://azure.archive.ubuntu.com/ubuntu/`) for the Ubuntu guest's apt, in place of `archive.ubuntu.com` and `security.ubuntu.com`. Give several, separated by spaces, to use the fastest: they are timed before each container (T2: once, when its image is built) and the speeds are printed (`tests/lib/pick-ubuntu-mirror.sh`). CI gives Azure's and the public archive on GitHub-hosted runners; `tests/apt-lock` and `tests/installer-answers/in-container.sh` use it too (`tests/lib/ubuntu-mirror.sh`). |

The rest are in the header of `tests/native/run.sh`. On 4 cores, `fresh` and `upgrade` take 3–5 minutes each and
`killed` about 20.

The container is privileged (systemd needs it) but has its own network and cgroup namespaces and no host mounts.
Everything a run creates is named `mdmesh-t2-…` and removed on exit; see the headers of `tests/native/run.sh` and
`tests/native/Dockerfile`. To add a distro, kill point or scenario, see `distro_setup` in `tests/native/lib/host.sh`,
`KILL_POINTS` in `tests/native/lib/guest.sh`, and `run.sh`.

CI runs the rig as tier T2 (see [CI](../CONTRIBUTING.md#ci)).
The rig's Maven cache helpers have a quick test of their own, `tests/native/m2-cache-test.sh` (a docker stub, no root,
no network), and so does its release-APK check, `tests/native/apk-check-test.sh`. T0 runs both when `tests/native/`
changes.

## Behind your own proxy (Docker), end to end

```bash
for n in server web supervisor; do docker build -f docker/$n.Dockerfile -t ghcr.io/local/mdmesh-$n:px-e2e .; done
tests/proxy-e2e/run.sh                     # phases: nginx tls proxies update (default: all)
```

The test installs the proxy mode as the quick start writes it, in a throwaway docker:dind with a registry that answers
as ghcr.io, and puts each configuration in [`docs/proxies`](proxies/) in front. Then it checks from a client on another
machine:

- the console and sign-in;
- the client address the server records (forged headers refused);
- the agent's wake socket and large uploads;
- the HTTPS origin;
- an update and a Roll back.

Run it after changing `docker/Caddyfile`, `docker/edge-peers.sh`, `docker-compose.proxy.yml` or `docs/proxies`. It
takes about 15 minutes; the rest is in the script's header.

`scripts/edge-check.sh` (CI, T0) covers the edge's side of the mode without a stack.
