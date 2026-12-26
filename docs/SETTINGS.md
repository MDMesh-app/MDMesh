# Settings

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · **Settings**</sub>

The settings of an MDMesh server: what each does, its default, and how to change it. To answer the installers' questions
before they run, see [Answering the questions in advance](../DEPLOY.md#answering-the-questions-in-advance).

**On this page:** [Configuration reference](#configuration-reference) · [What native re-runs
keep](#what-native-re-runs-keep) · [Server](#server) · [Email on native installs](#email-on-native-installs) · [Updater
(supervisor)](#updater-supervisor) · [Base URL and hostname rules](#base-url-and-hostname-rules)

## Configuration reference

| Install | Where settings live | To apply a change |
|---|---|---|
| Docker | `.env`, in the install directory (template: [`.env.example`](../.env.example)) | `docker compose up -d` |
| Native | `/opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml` or `/etc/mdmesh/supervisor.env`, written by the installer | Pass the setting to `sudo ./setup.sh --native` in its environment |

### What native re-runs keep

Later runs keep `BASE_URL`, `SMTP_*`, `LEGACY_DEVICE_API`, `PROXY_ADDRESSES`, `AGENT_ADDRESSES`, `GITHUB_REPO` and
`GITHUB_TOKEN` until you pass a new value. `HTTP_PORT` follows the port the install serves on, and `REPLACE_DATA`
applies to one run.

The rest of `supervisor.env` is rewritten on every run: only `GITHUB_REPO` and `GITHUB_TOKEN` survive a hand edit
there. A hand-edited `GITHUB_REPO` also needs `GITHUB_REPO_FROM=setting`, or the next run follows `origin` again.

### Server

| Setting | Where | Default | Meaning |
|---------|-------|---------|---------|
| `BASE_URL` | `.env`; native: env or prompt → `ROOT.xml` | none | Public address of the server ([rules](#base-url-and-hostname-rules)). Open the console there to make enrollment QR codes: a code carries the address the console is open at, and Enroll warns when that isn't `BASE_URL`. |
| `AGENT_ADDRESSES` | `.env`; native env → `ROOT.xml` `agent.addresses` | empty: `BASE_URL` only | Up to 2 more addresses devices may use to reach this server, comma-separated ([more](#agent_addresses)). |
| `HTTP_PORT` | native env | current port; fresh install `8080` | Tomcat's HTTP port. |
| `REPLACE_DATA` | native env | asks; `-y`: keep | `yes` erases existing data on a re-run, after a dump to `/opt/mdmesh/backups/`. |
| `DB_PASSWORD`, `HASH_SECRET` | `.env`; native: `ROOT.xml` | generated | Don't change them: the database keeps its original password, and a new `HASH_SECRET` breaks devices running the legacy launcher (MDMesh agents don't use it). |
| `SERVER_JWT_SECRET` | `.env`; native: `ROOT.xml` `jwt.secretkey` | generated | API token signing key ([details](SERVER_SECURITY.md#api-signing-key-jwt)). |
| `SERVER_JAVA_OPTS` | `.env` (native: `JAVA_OPTS` in a `systemctl edit mdmesh-server` drop-in) | empty | Extra JVM flags, e.g. `-Xmx1g`. The server always adds `-XX:-UseBASE64Intrinsics` after them (CVE-2026-114938, OpenJDK). A quick start set up before v0.3.2 needs a line in its compose file first ([Older installs](OPERATIONS.md#older-installs)). |
| `LEGACY_DEVICE_API` | `.env`; native env → `ROOT.xml` | `0` | `1` turns the legacy launcher's device routes back on ([more](#legacy_device_api)). |
| `SECURE_ENROLLMENT` | `.env`; native: always `0` | `0` | Legacy launcher setting. Leave it at `0`: `1` blocks agent downloads. |
| `SMTP_HOST`, `SMTP_PORT` | `.env`; native env → `ROOT.xml` | empty, `25` | Mail server for [kiosk alerts](#kiosk-alerts). Empty host: no email. |
| `SMTP_FROM` | same | `mdm@<hostname>` (Docker), `mdm@localhost` (native) | Sender address. |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | same | empty | Mail login. |
| `SMTP_SSL`, `SMTP_STARTTLS` | same | `false` | `SMTP_SSL=true` for port 465, `SMTP_STARTTLS=true` for 587. |
| `PROXY_ADDRESSES` | native env → `ROOT.xml` `proxy.addresses` | empty | Reverse proxies on other hosts whose `X-Forwarded-For` the server believes, comma-separated ([details](SERVER_SECURITY.md#the-client-address)). |

The Docker wizard also writes these:

| Setting | Written for | See |
|---|---|---|
| `SITE_ADDRESS`, `ACME_EMAIL`, `TUNNEL_TOKEN` | The hosting mode you choose | [DEPLOY](../DEPLOY.md#which-install-is-for-me) |
| `MDMESH_BIND`, `TRUSTED_PROXIES`, `MDMESH_ORIGIN_TLS` | Behind your own proxy | [Put MDMesh behind your own proxy](PROXY.md#put-mdmesh-behind-your-own-proxy) |
| `MDMESH_SITE_DIR` | The `site.d` directory of your own edge rules | [Your own edge rules](PROXY.md#your-own-edge-rules) |

You set `EDGE_ACCESS_LOG` and `EDGE_ACCESS_LOG_DAYS` yourself: they turn on the edge's [access
log](OPERATIONS.md#access-log) and set how long it is kept.

#### AGENT_ADDRESSES

`BASE_URL` always counts as one of the addresses, so list at most 2 more. Write an international name in its `xn--`
form. An entry that isn't an address, or more than 3 addresses in all, stops the server from starting.

Each address is as sensitive as `BASE_URL`: remove one before you lose control of its name. Devices don't use the list
yet.

#### LEGACY_DEVICE_API

The legacy launcher (`com.hmdm.launcher`) is the app devices ran before the MDMesh agent, and some may still run it.
Launcher devices need a configuration that no MDMesh agent device uses and no agent enrollment code enrolls into. In
any other, the launcher gets an error. A code without a configuration enrolls into the default one for new devices, so
that one counts too.

The routes answer requests for an agent device with the launcher's device-not-found error.

#### Kiosk alerts

When too many wrong exit PINs lock a device's kiosk exit (agent 0.3.6 or later), the server emails the users of that
device's customer who have an email address, may edit devices (or are super-admins) and can see the device (all
devices, or one of its device groups).

At most one alert per device, and ten per customer, per hour. This needs `SMTP_HOST`; without it the lockout only
shows in the device's events.

### Email on native installs

Keep the password off the command line, where `ps` and shell history would show it:

```bash
read -rs SMTP_PASSWORD && export SMTP_PASSWORD     # type it; nothing is echoed
sudo --preserve-env=SMTP_PASSWORD SMTP_HOST=smtp.example.com SMTP_PORT=587 SMTP_STARTTLS=true SMTP_USERNAME=mdm \
  ./setup.sh --native
unset SMTP_PASSWORD
```

Later runs keep these settings unless you pass them again. An empty value clears a setting. `SMTP_PORT` must be a
number, and `SMTP_SSL` / `SMTP_STARTTLS` take `true`/`1` or `false`/`0`.

### Updater (supervisor)

| Setting | Where | Default | Meaning |
|---------|-------|---------|---------|
| `GITHUB_REPO` | `.env`; native env → `supervisor.env` | the clone's `origin` (quick start asks); native re-runs: the value you set, else the current `origin` | `owner/repo` to poll. Without it, there are no updates. On native, `GITHUB_REPO=` goes back to following `origin`. |
| `UPDATE_CHANNEL` | `.env` (native: always `stable`) | `stable` | `beta` also offers release candidates, GitHub pre-releases for testing ([TESTING-RC.md](TESTING-RC.md)). |
| `POLL_INTERVAL_HOURS` | `.env` (native: always `6`) | `6` | How often to check. |
| `GITHUB_TOKEN` | `.env`; native env → `supervisor.env` | empty | Needed for a private repo; raises rate limits ([GitHub token](#github-token)). |
| `IMAGE_OWNER` | `.env` | quick start `mdmesh-app`; from source `local` | GHCR owner (lowercase). `local` means built from the clone. |
| `SERVER_VERSION`, `WEB_VERSION` | `.env` | the installed release | Image tags, without the `v` (`0.3.2`), or pinned by digest (`0.5.0@sha256:…`). Updates set them to the signed digests. |
| `CURRENT_VERSION` | `.env`; native: `supervisor.env` | `0.0.0` | Running release, compared with GitHub's latest. Updates and rollbacks set it. |
| `SUPERVISOR_VERSION` | `.env` | quick start: the installed release by digest | Supervisor image tag. When it is `latest` or a digest pin, each update moves it to the release's signed digest, and from 0.7.0 the supervisor then moves itself to that image ([Upgrading](UPGRADING.md#quick-start-installs)). Any other value is left alone. |
| `APPLY_SUPPORTED` | `.env` (native: always `0`) | `1` with a registry `IMAGE_OWNER`, else `0` | `1` shows one-click **Update**, `0` shows manual steps. |
| `AUTO_UPDATE` | `.env` | `0` | `1` applies releases unattended ([details](UPGRADING.md#quick-start-installs)). |
| `HEALTH_TIMEOUT` | `.env` (not on native) | `180` | Seconds a new server gets to answer after an update or a rollback before it counts as failed ([more](#health_timeout)). |

`./setup.sh` rewrites the version variables and `APPLY_SUPPORTED` from the clone on every run
([Upgrading](UPGRADING.md#from-source-docker-installs)).

#### HEALTH_TIMEOUT

An update whose new server doesn't answer in time is rolled back. The value is at least `30`. A smaller value, `0`
included, is ignored, and the supervisor's log says so: `0` doesn't mean "no limit".

Raise it when a release's database update may take longer on your data. The updater reads it from `.env` when an
update starts, so adding a line there is enough. Supervisors before 0.6.0 ignore it ([Upgrading](UPGRADING.md#v060)).

#### GitHub token

Use a read-only token, either fine-grained with **Contents: read** on the repo or classic with `repo` scope. On
native, the `mdmesh` user can read it.

Pass it once, off the command line. Later runs keep it (and `GITHUB_REPO`) until you pass a new value, or
`GITHUB_TOKEN=` to remove it:

```bash
read -rs GITHUB_TOKEN && export GITHUB_TOKEN
sudo --preserve-env=GITHUB_TOKEN ./setup.sh --native     # add GITHUB_REPO=owner/repo before ./setup.sh if you use one
unset GITHUB_TOKEN
```

## Base URL and hostname rules

The installers check `BASE_URL` before they change the install. On a native re-run after an interrupted run, the check
may come only once the old server is stopped. The rule is an allowlist
([`install/lib/url.sh`](../install/lib/url.sh)):

| Part | Accepted |
|---|---|
| Scheme | `http://` or `https://`, in any case (stored in lowercase) |
| Host | one the server can use: an IPv4 address, a host name, or a `[bracketed]` IPv6 address |
| Port | optional `:port` |
| Path | optional, of letters, digits and `. _ : / + = , -` |

An IPv4 address has no leading zeros. A host name has letters, digits, `.` and `-`. Each label starts and ends with a
letter or digit, and with dots, the last one starts with a letter.

Nothing else is accepted: no spaces, quotes, `$`, `\`, `;` or `~`, no `user@`, no `?` or `#`, and no `%` escapes.

A re-run or an update keeps the address the install already has, with a warning, when it only breaks a rule that is new
in 0.7.0 ([Upgrading](UPGRADING.md#version-notes)).

The native installer takes a new `http://` address only with `MDMESH_ALLOW_HTTP=1`, for a lab: the agent on Android 9
and later can't reach it.

The hostname prompts take the host alone, with an optional port, such as `mdm.example.com` or
`mdm.example.com:8443`. In own-domain mode, Caddy also gets its certificate for that name. When you re-run
`./setup.sh`, it keeps the `BASE_URL` already in `.env`, with the same warning.
