# Settings

<sub>[← README](../README.md) · [Install](INSTALL.md) · [Updating](UPDATING.md) · [Operations](OPERATIONS.md) · **Settings**</sub>

The settings of an MDMesh server: what each does, its default, and how to change it. To answer the installers' questions
before they run, see [Answering the questions in advance](#answering-the-questions-in-advance).

**On this page:** [Configuration reference](#configuration-reference) · [What native re-runs
keep](#what-native-re-runs-keep) · [Server](#server) · [Email on native installs](#email-on-native-installs) · [Updater
(supervisor)](#updater-supervisor) · [Answering the questions in
advance](#answering-the-questions-in-advance) · [Base URL and hostname rules](#base-url-and-hostname-rules)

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
| `SITE_ADDRESS`, `ACME_EMAIL`, `TUNNEL_TOKEN` | The hosting mode you choose | [How phones reach it](HOSTING.md) |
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
| `SUPERVISOR_VERSION` | `.env` | quick start: the installed release by digest | Supervisor image tag. When it is `latest` or a digest pin, each update moves it to the release's signed digest, and from 0.7.0 the supervisor then moves itself to that image ([How updates work](UPDATE_DETAILS.md#the-supervisor-updates-too)). Any other value is left alone. |
| `APPLY_SUPPORTED` | `.env` (native: always `0`) | `1` with a registry `IMAGE_OWNER`, else `0` | `1` shows one-click **Update**, `0` shows manual steps. |
| `AUTO_UPDATE` | `.env` | `0` | `1` applies releases unattended ([details](UPDATING.md#quick-start-installs)). |
| `HEALTH_TIMEOUT` | `.env` (not on native) | `180` | Seconds a new server gets to answer after an update or a rollback before it counts as failed ([more](#health_timeout)). |

`./setup.sh` rewrites the version variables and `APPLY_SUPPORTED` from the clone on every run
([Updating](UPDATING.md#from-source-docker-installs)).

#### HEALTH_TIMEOUT

An update whose new server doesn't answer in time is rolled back. The value is at least `30`. A smaller value, `0`
included, is ignored, and the supervisor's log says so: `0` doesn't mean "no limit".

Raise it when a release's database update may take longer on your data. The updater reads it from `.env` when an update
starts, so adding a line there is enough. Supervisors before 0.6.0 ignore it ([Version notes](UPGRADING.md#v060)).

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

## Answering the questions in advance

Every question the installers ask can be answered before they run, with an environment variable or a line in an answers
file. A question with an answer isn't asked; one without is asked as usual. In the table, "Docker" is the quick start
and from source.

Each answer, given in advance or typed at the question, is checked with the same rule as the question, and a wrong one
stops the installer before it changes anything. The tunnel token is never printed.

| Variable | Install | Answer | If not given |
|---|---|---|---|
| `MDMESH_MODE` | Docker | `tunnel` (Cloudflare Tunnel), `domain` (your own domain) or `proxy` (behind your own proxy); `1`, `2` and `3` work too, as do the flags `--tunnel`, `--domain` and `--proxy` | asked |
| `MDMESH_HOST` | Docker | the public hostname only, e.g. `mdm.example.com` (no `https://`), optionally `:port` | asked |
| `MDMESH_TUNNEL_TOKEN` | Docker | the Cloudflare Tunnel token (tunnel mode) | asked |
| `MDMESH_ACME_EMAIL` | Docker | the email for Let's Encrypt (domain mode); empty for none | asked |
| `MDMESH_BIND` | Docker | where MDMesh listens for your proxy, `IP:port` (proxy mode) | asked, default `127.0.0.1:8080` |
| `MDMESH_TRUSTED_PROXIES` | Docker | your proxy's addresses or ranges, or `host` for a proxy on this machine (proxy mode) | asked, default `host` |
| `MDMESH_ORIGIN_TLS` | Docker | `1`: HTTPS from your proxy to MDMesh, with MDMesh's own CA (proxy mode) | not asked: `0` |
| `MDMESH_REPO` | Quick start | the GitHub repo to install from, `owner/name` | asked, default `MDMesh-app/MDMesh` |
| `MDMESH_IMAGE_OWNER` | Quick start | the GHCR owner of the images, lowercase | asked, default `mdmesh-app` |
| `MDMESH_ASSUME_YES` | Native | `1`: the same as `-y` | you're asked to type `yes` |
| `MDMESH_BASE_URL` | Native | the public base URL, `https://…` (a new `http://` one needs `MDMESH_ALLOW_HTTP=1`: the agent on Android 9 and later can't reach it) | asked; a re-run keeps the current one |
| `MDMESH_ALLOW_HTTP` | Native | `1`: allow a new `http://` base URL, for a lab or test install (the agent on Android 9 and later can't reach it, and the address can't change once devices have enrolled) | not asked: `0`, so a new `http://` base URL stops the installer |
| `MDMESH_HTTP_PORT` | Native | the HTTP port, 1-65535 | asked, default 8080 or the current port |
| `MDMESH_REPLACE_DATA` | Native | `no` (Keep) or `yes` (Erase), when the database holds data | asked; `-y` keeps the data |

On a from-source Docker install, setup.sh asks only when it writes a new `.env`; a re-run reuses its `.env` and ignores
these answers.

The native installer runs under `sudo`, so put its variables after `sudo`:
`sudo MDMESH_BASE_URL=https://mdm.example.com ./setup.sh --native`. Set before `sudo`, or exported, they don't reach
the installer, and nothing says so: `sudo` drops them.

### How the answers are read

| Variable | What it does |
|---|---|
| `MDMESH_ANSWERS=/full/path/answers.env` | Reads answers from a file of `KEY=VALUE` lines (`#` comments allowed; never run as a script). A variable set in the environment wins over the file. The file chooses what gets installed and may hold the tunnel token, so it must belong to you (or root) with mode 600, or the installer refuses to read it. Under `sudo`, `chown root` it. |
| `MDMESH_NONINTERACTIVE=1` | Never asks: a missing answer with a default takes it, and any other stops the installer, naming its variable. Use it whenever there is no terminal to answer on. The native installer also needs `MDMESH_ASSUME_YES=1` (or `-y`). |
| `MDMESH_DRY_RUN=1` | Checks the answers, prints what a run would use and ask, and exits. It needs no root or Docker, and changes nothing. With `./setup.sh --update` it also looks up and checks the newest release (network), but fetches and checks out nothing. |

### A quick start with no questions

On your own domain: set these, then run the checked install block in [Check the script before it
runs](INSTALL.md#check-the-script-before-it-runs). It passes them on to `quickstart.sh` (and sets `MDMESH_VERSION` to
the release it checked, which wins over one in an answers file).

```bash
export MDMESH_MODE=domain MDMESH_HOST=mdm.example.com MDMESH_ACME_EMAIL=ops@example.com MDMESH_NONINTERACTIVE=1
```

With Cloudflare Tunnel, keep the token out of `export` and the command line, where shell history and other users
(through the process list) can see it. Put it in a private answers file with an editor:

```bash
touch answers.env && chmod 600 answers.env
nano answers.env    # MDMESH_MODE=tunnel, MDMESH_HOST=mdm.example.com and MDMESH_TUNNEL_TOKEN=<your token>, one per line
export MDMESH_ANSWERS="$PWD/answers.env" MDMESH_NONINTERACTIVE=1
```

Then run the same checked block. To see what it would do first, add `MDMESH_DRY_RUN=1` to the exports.

The installer never prints the token (nor with `bash -x`), and no program it starts sees it in its arguments or
environment. `./setup.sh --update` hands it only to the release's setup.sh it runs next, which takes it out at once;
the native installer never gets it.

Delete the file once the install is done.

### A native install with no questions

A fresh install, from a clone: `sudo MDMESH_ASSUME_YES=1 MDMESH_BASE_URL=https://mdm.example.com ./setup.sh --native`.

To update one, run `sudo ./setup.sh --update --native`: it asks nothing and keeps the install's address, so don't pass
one.

[`install/options.json`](../install/options.json) lists each answer's variable, rule, default and question, and CI
checks it against the installers.

### Native installer options

- **Base URL:** set `MDMESH_BASE_URL=https://mdm.example.com` to answer it in advance. `-y` requires it on a fresh
  install; re-runs keep the current one unless you set it ([How updates work](UPDATE_DETAILS.md#native-installs)). The
  installer stops on a new `http://` base URL: the agent on Android 9 and later can't reach it, and the address
  can't change once devices have enrolled. For a lab or test install, set `MDMESH_ALLOW_HTTP=1` to allow it.
- **Port:** set `MDMESH_HTTP_PORT=9090` to answer it in advance. The default is the port the install already uses
  (8080 on a fresh install), and `-y` takes that default.
- **`-y`** skips the questions, and answers Keep on an upgrade. So does `--update` over an install.
- **`-v`** shows the full output.
- **Erase:** to wipe a native install, choose Erase or set `MDMESH_REPLACE_DATA=yes`. It backs up the database first.

`--reset` is Docker-only, and `--native` ignores it. So is `--allow-downgrade`, except with `--update`, where it lets
the clone go back to the newest release ([Updating](UPDATING.md#from-source-docker-installs)). In Docker mode,
setup.sh rejects options it doesn't know.

The older names `BASE_URL`, `HTTP_PORT`, `REPLACE_DATA` and `ASSUME_YES` still work. Pass other settings, such as SMTP
and `LEGACY_DEVICE_API`, in the installer's environment too.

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
in 0.7.0 ([Version notes](UPGRADING.md#version-notes)).

The native installer takes a new `http://` address only with `MDMESH_ALLOW_HTTP=1`, for a lab: the agent on Android 9
and later can't reach it.

The Docker installers ask for the public hostname and set `BASE_URL=https://<hostname>`; native asks for the full base
URL. The hostname prompts take the host alone, with an optional port, such as `mdm.example.com` or
`mdm.example.com:8443`. In own-domain mode, Caddy also gets its certificate for that name. When you re-run
`./setup.sh`, it keeps the `BASE_URL` already in `.env`, with the same warning.
