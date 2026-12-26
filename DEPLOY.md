# Deploying MDMesh

<sub>[← README](README.md) · **Deploy** · [Upgrading](docs/UPGRADING.md) · [Operations](docs/OPERATIONS.md) · [Structure](STRUCTURE.md) · [Contributing](CONTRIBUTING.md) · [Releasing](RELEASING.md)</sub>

This page follows `main`, which can be ahead of the latest release. For the release you install, read it at
[its tag](https://github.com/MDMesh-app/MDMesh/tags).

Each install generates its own secrets and admin login. There are no default passwords, and the admin must set its own
password on first login.

Stuck, or not sure which install fits? Ask in [Discussions](https://github.com/MDMesh-app/MDMesh/discussions).

**On this page:** [Which install is for me?](#which-install-is-for-me) · [A: Quick
start](#option-a--quick-start-no-clone-published-images) · [How phones reach MDMesh](#how-phones-reach-mdmesh) · [B:
From source](#option-b--from-source-clone--build) · [C: Native](#option-c--native-no-docker) · [Answering the
questions in advance](#answering-the-questions-in-advance) · [First login](#first-login-and-enrolling-devices) ·
[Updates, recovery and logs](#updates-recovery-and-logs)

## Which install is for me?

Most people want the **quick start**: one command, Docker, published images, one-click updates and rollback. It asks
one question, how your phones will reach MDMesh:

| Your situation | Pick | What MDMesh does |
|---|---|---|
| Your domain is on Cloudflare, and you'd rather open no ports | [Quick start](#option-a--quick-start-no-clone-published-images), **1 Cloudflare Tunnel** | Phones reach it through the tunnel; Cloudflare does HTTPS. |
| A domain points at this machine, and ports 80/443 are free | [Quick start](#option-a--quick-start-no-clone-published-images), **2 Your own domain** | Gets its own Let's Encrypt certificate and answers on 80/443. |
| nginx, Apache, Caddy or Traefik already does HTTPS here (ports 80/443 are taken) | [Quick start](#option-a--quick-start-no-clone-published-images), **3 Behind your own proxy** | Listens on `127.0.0.1:8080`; your proxy forwards to it. |
| No Docker | [Native](#option-c--native-no-docker) | Tomcat as a systemd service, behind your own proxy (unchanged). |

[From source](#option-b--from-source-clone--build) is the quick start's modes with images you build yourself.

| Install | Needs |
|---|---|
| Quick start | Docker with Compose v2, `curl`, `minisign` to check the script, `openssl` 3.0+ (or an older `openssl` and `minisign`) |
| From source | Docker with Compose v2, a clone, and for `./setup.sh --update`: `git`, `curl`, `openssl` 3.0+ (or an older `openssl` and `minisign`). `python3` to verify the release for the QR (optional) |
| Native | Debian 12/13 or Ubuntu 24.04, root, `git` (`--update` installs `curl` and `openssl` when they are missing) |

### x86_64 and Arm64

| Install | Architectures |
|---|---|
| Native | x86_64 and Arm64 (aarch64). |
| Quick start, and updates from Settings → Updates | The published Docker images hold both from 0.6.0 on, and Docker pulls the one that matches the host; before 0.6.0 they are x86_64 (amd64) only. |
| From source | Builds the images on your host from base images that cover both; CI builds them on Arm64, but doesn't test `setup.sh` there. |

The 0.6.0 and later quick start stops on Arm64 before it pulls anything when asked for an earlier release
(`MDMESH_VERSION`). An earlier release's own quick start doesn't check, and fails at the image download. 32-bit Arm is
not supported.

### The address phones use

The quick start and from source ask for the public hostname and set `BASE_URL=https://<hostname>`. Native asks for the
full base URL, `https://…`.

Native refuses a new `http://` base URL ([below](#the-installers-questions-and-options), and the
[rules](docs/SETTINGS.md#base-url-and-hostname-rules)).

> [!IMPORTANT]
> Pick an address you can keep. Enrolled phones keep the address they enrolled with until they are factory-reset or
> re-provisioned. To move later, see [Moving to a new BASE_URL](docs/OPERATIONS.md#moving-to-a-new-base_url).

## Option A — quick start, no clone (published images)

### Run the checked install

Run the block below from the directory where you want `./mdmesh` created. It downloads `quickstart.sh` and the signed
manifest from the latest release, checks the manifest's signature with `minisign` against the release key (the key line
of `release/minisign.pub`), checks that the manifest is that release's and that it holds `quickstart.sh`'s SHA-256, and
only then runs the script with `MDMESH_VERSION` set to that release, so it installs exactly the release it checked:

```bash
(
  R=https://github.com/MDMesh-app/MDMesh/releases
  V=$(curl -fsSLI -o /dev/null -w '%{url_effective}' "$R/latest" | sed -n 's#^https://github\.com/MDMesh-app/MDMesh/releases/tag/v\([0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)$#\1#p')
  d=$(mktemp -d) || exit 1; trap 'rm -f -- "$d"/*; rmdir -- "$d"' EXIT
  for f in quickstart.sh manifest.json manifest.json.minisig; do
    [ -n "$V" ] && curl -fsSL -o "$d/$f" "$R/download/v$V/$f" || V=
  done
  [ -n "$V" ] && minisign -V -m "$d/manifest.json" -P RWQbf0pIhddaWnDsFknIG4X325wHR05pUxEQJmuuQRdBlQm3zi8/Eqcd &&
    grep -qxF "  \"version\": \"$V\"," "$d/manifest.json" &&
    grep -qF "\"quickstart.sh\": \"$(sha256sum "$d/quickstart.sh" | cut -d' ' -f1)\"" "$d/manifest.json" ||
    { echo "Not running quickstart.sh: a download or check failed (see above). Nothing was installed." >&2; exit 1; }
  MDMESH_VERSION="$V" bash "$d/quickstart.sh"
)
```

If a download or check fails, the block says so and nothing runs. It runs in a subshell and removes its temporary
directory afterwards.

The checked install needs releases from 0.5.0 on (earlier ones don't publish `quickstart.sh`). The README's one-line
command runs the same release asset without these checks.

<details>
<summary><b>Unchecked shortcut</b>, without minisign</summary>

Without `minisign`, the block below looks up the latest release's tag and runs `quickstart.sh` from `refs/tags/<tag>` in
the repository, **without checking it** (the script still verifies everything it downloads, but not itself). It accepts
only a `vX.Y.Z` release tag and stops otherwise; what protects that tag is in
[RELEASING.md](RELEASING.md#how-a-deployment-trusts-a-release):

```bash
(
  t=$(curl -fsSLI -o /dev/null -w '%{url_effective}' https://github.com/MDMesh-app/MDMesh/releases/latest | sed -n 's#^https://github\.com/MDMesh-app/MDMesh/releases/tag/\(v[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)$#\1#p')
  [ -n "$t" ] && q=$(curl -fsSL "https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/$t/quickstart.sh") ||
    { echo "Could not get the latest release's quickstart.sh. Nothing was installed." >&2; exit 1; }
  bash -c "$q" quickstart.sh
)
```

</details>

### What the quick start needs

Docker with Compose v2 and `curl`.

The quick start checks the release signature with OpenSSL 3.0 or newer. On a host with OpenSSL 1.1.1 (Ubuntu 20.04,
RHEL/Alma/Rocky 8, Amazon Linux 2), install `minisign` first; the quick start then uses it instead.

The quick start needs a published release whose GHCR packages (`mdmesh-server`, `mdmesh-web`, `mdmesh-supervisor`) are
public. If they aren't, run `docker login ghcr.io` first ([RELEASING.md](RELEASING.md)).

### What the quick start asks and creates

The quick start asks how your phones will reach MDMesh ([the three modes](#how-phones-reach-mdmesh) below), the GitHub
repo and GHCR owner to pull from, and the hostname.

Then it creates `./mdmesh`, downloads the pull-only compose file and the seed, generates secrets, pulls and starts the
stack, seeds the database, and prints the console URL and a temporary admin password.

To skip the first question, add the mode after the command (`--tunnel`, `--domain` or `--proxy`, as in
`bash <(curl …/quickstart.sh) --proxy`), or `export MDMESH_MODE=proxy` before the checked block.

Run every `docker compose` command from `./mdmesh`, where `.env` lives. The install is pinned to the latest
release: `CURRENT_VERSION` names it, and `SERVER_VERSION`, `WEB_VERSION` and `SUPERVISOR_VERSION` name its images by
digest (`0.5.0@sha256:…`). Updates are one click ([Upgrading](docs/UPGRADING.md#quick-start-installs)).

### The install directory

The install directory, and everything the quick start uses in it, must be yours (or root's), not links, and writable
by nobody else. A directory another user made, or one others may write (`/tmp`, say), is refused before anything in
it is read.

A directory of yours left open (by a `0002` umask) is refused too, with the `chmod go-w` to run if nobody else could
have changed it.

### If the quick start stops partway

If the quick start stops after it wrote `.env` (an image pull fails, a port is in use), fix the cause and run it again
with `MDMESH_DIR` set to that directory, as its message says. It finishes the install with the same `.env`.

If it had already seeded the database, it shows a new temporary admin password (the earlier one was never shown),
unless you had set your own.

> [!WARNING]
> Don't delete that `.env` while the install's volumes exist: the database keeps the password in it.

### How the quick start checks the release

Before using anything from the release, the quick start checks its `manifest.json` against the release signing key
(minisign format, checked with `openssl` 3.0+, or with `minisign` when that is installed).

The signed manifest holds the image digests and the SHA-256 of the compose files, the seed and `install/lib/db.sh`,
which come from the release's tag. A file that doesn't match stops the install.

The trust root is `quickstart.sh` itself, which carries a copy of `release/minisign.pub`: checked against the signed
manifest by the block above, or taken on trust (from the release's tag by the shortcut, or as the release asset by the
README's command). A fork with its own signing key sets `MDMESH_RELEASE_PUBKEY` to the key line of its
`release/minisign.pub`.

### If the latest release can't be looked up

If the GitHub API is unreachable or rate-limited, the quick start stops and says so; it no longer falls back to `main`
and `:latest`. Run it again later, or name the release:
`MDMESH_VERSION=X.Y.Z bash <(curl -fsSL https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/vX.Y.Z/quickstart.sh)`
(unchecked, like the shortcut).

## How phones reach MDMesh

The quick start and from source set up one of three modes. The mode is kept by updates, rollbacks and `setup.sh`
re-runs; to change it later, see [Changing the hosting mode](docs/PROXY.md#changing-the-hosting-mode).

In every mode MDMesh's edge (Caddy) is in front of the server: it serves the console, routes the API, the agent's
wake socket and the recovery page, and adds the security headers. Postgres and the server publish no host ports.

```text
How will your phones reach MDMesh?
  1) Cloudflare Tunnel       easiest: no ports to open (domain on Cloudflare)
  2) Your own domain         MDMesh gets its own HTTPS (ports 80/443 must reach this machine)
  3) Behind your own proxy   your nginx/Apache/Caddy/Traefik does HTTPS; MDMesh listens on 127.0.0.1:8080
```

If something on the machine already listens on port 80 or 443, the question says so: that is usually a web server
of yours, and 3 is the mode for it.

### 1. Cloudflare Tunnel

No open ports, and Cloudflare manages TLS. You need a domain in a Cloudflare account.

1. Create a tunnel (Zero Trust → Networks → Tunnels).
2. Route its public hostname to `http://caddy:80`.
3. Paste the tunnel token when asked.

The stack runs `cloudflared` too. `.env`: `COMPOSE_PROFILES=cloudflare`.

### 2. Your own domain

Point the domain's DNS at this machine and open ports 80 and 443 first. Caddy gets a Let's Encrypt certificate (the
email it asks for gets the certificate notices) and answers on both ports.
`.env`: `COMPOSE_FILE=docker-compose.yml:docker-compose.domain.yml`.

### 3. Behind your own proxy

For a machine where nginx, Apache, Caddy or Traefik already does HTTPS for other sites. Your proxy keeps ports 80/443
and its certificate, and forwards one hostname to MDMesh.

[Put MDMesh behind your own proxy](docs/PROXY.md#put-mdmesh-behind-your-own-proxy) covers the three questions this mode
asks, and has ready configurations for each of those proxies.

### Your own edge rules

Add an IP allowlist for the console, an extra header or a redirect to MDMesh's edge
([Your own edge rules](docs/PROXY.md#your-own-edge-rules)).

## Option B — from source (clone + build)

```bash
git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
./setup.sh --update      # checks out the newest signed release, then sets it up
```

Run the same command to update later. The clone stays on a release tag, so don't `git pull`.

### What --update does

`--update` looks up the release tags, checks the newest release's signed manifest (as the quick start does, with the
clone's `release/minisign.pub`) and that the commit it names is the one the tag points to. Then it fetches and checks
out that commit and runs that release's setup.sh.

- A newest tag whose release isn't published yet (GitHub answers 404) is skipped, saying so. Over an install it never
  goes below the release the clone is on, and it tries at most the 5 newest tags.
- If GitHub can't be reached (a timeout, DNS, TLS or a server error, each retried twice), it stops and changes nothing.
- It also stops on a manifest that doesn't verify (or, from before 0.5.0, names no commit) and on local changes.

Before it moves the install to another version, setup.sh builds the new images, then dumps the database to `backups/`
in the clone ([Backups and restore](docs/RECOVERY.md#backups-and-restore)). A failed build stops it with the install
unchanged.

### A clone from 0.4.x

A 0.4.x clone has no `--update` yet. Move it to 0.5.0 once, whether it is on `main` or on a release tag:
`git fetch --tags && git checkout v0.5.0 && ./setup.sh --update` (native:
`sudo git fetch --tags && sudo git checkout v0.5.0 && sudo ./setup.sh --update --native`).

Git refuses the checkout if it would overwrite local changes, and `--update` stops on any it would carry along. From
then on, `./setup.sh --update` is enough.

### What the wizard does

The wizard asks how your phones will reach MDMesh, as the quick start does ([the three modes](#how-phones-reach-mdmesh));
`./setup.sh --tunnel`, `--domain` or `--proxy` answers it. It writes `.env` (mode 600), builds the images, starts the
stack, seeds the database, and prints the console URL and the **admin** password.

The password is shown only once, so save it.

If the release's signed manifest verifies, setup.sh puts the agent's signing checksum in the enrollment QR. If it
doesn't, it keeps the checksum an earlier run verified, or with none the debug enrollment defaults
([trust chain](docs/SERVER_SECURITY.md#agent-apk-trust-chain)).

### Run the stack

The stack runs `postgres`, `server` (Tomcat), `caddy` (the edge, serving the console), `supervisor` (updates and the
recovery page) and, in tunnel mode, `cloudflared`. Postgres and the server publish **no** host ports.

```bash
docker compose up -d
docker compose logs -f server
docker compose down
```

Each reads the mode from `.env`: `COMPOSE_FILE` and `COMPOSE_PROFILES`, as [each mode](#how-phones-reach-mdmesh) shows
them. Starting the stack by hand, set them there too, not with `-f` or `--profile`: the supervisor gets them from
`.env`, so an update or rollback in the console would otherwise recreate the edge without its ports.

Re-runs reuse `.env` and never re-seed a database that holds data.

> [!CAUTION]
> `./setup.sh --reset` regenerates `.env` and its secrets. It is only safe on an empty database, so run
> `docker compose down -v` first, which deletes all data.

## Option C — Native (no Docker)

Native is unchanged in 0.6.0: the same commands as before, to install and to update.

```bash
sudo ./setup.sh --update --native    # newest signed release, then install/install-native.sh
```

Run it as root from a clone. It is tested on Debian 12, Debian 13 and Ubuntu 24.04 (`tests/native`). The
installer never calls `sudo`, so on a root-only host (a Proxmox LXC container, a minimal Debian image) run
`./setup.sh --update --native` as root.

### What the native install needs

The only prerequisite is `git`; the rest comes from apt (`sudo ./setup.sh --update --native` first installs `curl`
and `openssl` when they are missing, to check the release). Two runtimes the distros don't all ship are downloaded into
`/opt/mdmesh-runtime`, at pinned versions checked against SHA-256s:

- **Node 24**, unless a Node 24 that the `mdmesh` service account can run is already on `PATH`. Your system Node is left alone.
- **JDK 17**, unless one is found under `/usr/lib/jvm` or `/opt`, or at `JAVA17_HOME`, or apt has `openjdk-17-jdk`.
  Where apt has none (Debian 13), the installer downloads Temurin 17.

Both downloads are pinned for x86_64 and Arm64 (aarch64), and the apt packages the installer uses are built for both.
CI tests the native install on x86_64.

On another 64-bit architecture, install both runtimes yourself first; the native install is untested there.

Use PostgreSQL 15 or newer, as on the tested distros. With an older one already installed, the installer
warns: the install works, but [restoring a backup](docs/RECOVERY.md#backups-and-restore) needs 15 or newer.

### The installer's questions and options

The installer asks you to type `yes`, then asks for the base URL and the HTTP port. `-y` skips these questions (and
answers Keep on an upgrade), and so does `--update` over an install. `-v` shows the full output:

- **Base URL:** set `MDMESH_BASE_URL=https://mdm.example.com` to answer it in advance. `-y` requires it on a fresh
  install; re-runs keep the current one unless you set it ([Upgrading](docs/UPGRADING.md#native-installs)). The
  installer stops on a new `http://` base URL: the agent on Android 9 and later can't reach it, and the address
  can't change once devices have enrolled. For a lab or test install, set `MDMESH_ALLOW_HTTP=1` to allow it.
- **Port:** set `MDMESH_HTTP_PORT=9090` to answer it in advance. The default is the port the install already uses
  (8080 on a fresh install), and `-y` takes that default.

`--reset` is Docker-only, and `--native` ignores it. So is `--allow-downgrade`, except with `--update`, where it lets
the clone go back to the newest release ([Upgrading](docs/UPGRADING.md#from-source-docker-installs)).

To wipe a native install, choose Erase or set `MDMESH_REPLACE_DATA=yes`: it backs up the database first. In Docker
mode, setup.sh rejects options it doesn't know. The older names `BASE_URL`, `HTTP_PORT`, `REPLACE_DATA` and
`ASSUME_YES` still work ([all the answers](#answering-the-questions-in-advance)).

Pass other settings, such as SMTP and `LEGACY_DEVICE_API`, in the installer's environment
([configuration reference](docs/SETTINGS.md#configuration-reference)).

### What gets installed

- **Server:** Tomcat in `/opt/mdmesh-tc`, run by the unprivileged `mdmesh` user as `mdmesh-server.service`. Its
  settings are in `/opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml`, and uploaded files and backups go in
  `/opt/mdmesh`.
- **Supervisor:** `mdmesh-supervisor.service`, listening on loopback `:9000`, with its settings in
  `/etc/mdmesh/supervisor.env`.

```bash
systemctl status mdmesh-server        # health, PID, recent log lines
systemctl restart mdmesh-server       # after editing conf/Catalina/localhost/ROOT.xml
journalctl -u mdmesh-server -f        # follow Tomcat's stdout/stderr
```

### Put a TLS proxy in front

The installer doesn't open ports 80/443, so put your own TLS proxy in front. Tomcat serves plain HTTP on its port, on
every network interface, and the installer leaves it that way because a proxy on another machine must reach it.

Let only your proxy reach the port: firewall it, or, with the proxy on the same machine, bind Tomcat to loopback
([how](docs/PROXY.md#device-public-address)).

With the proxy on another machine, run the installer with `PROXY_ADDRESSES=<its address>` (comma-separated for several),
or every client behind it shares one sign-in limit ([details](docs/SERVER_SECURITY.md#the-client-address)). The
installer doesn't ask for it, a re-run keeps the current list, and an answers file that sets it stops the installer.

If the chosen port is held by a process the installer didn't start, it stops rather than kill that process.

### Upgrade

To upgrade, run the same command again ([Upgrading](docs/UPGRADING.md#native-installs)). A clone from 0.4.x has no
`--update` yet: move it to 0.5.0 once with
`sudo git fetch --tags && sudo git checkout v0.5.0 && sudo ./setup.sh --update --native`.

## Answering the questions in advance

Every question the installers ask can be answered before they run, with an environment variable or a line in an
answers file. A question with an answer isn't asked; one without is asked as usual.

Each answer, given in advance or typed at the question, is checked with the same rule as the question, and a wrong one
stops the installer before it changes anything. The tunnel token is never printed.

| Variable | Method | Answer | If not given |
|---|---|---|---|
| `MDMESH_MODE` | A, B | `tunnel` (Cloudflare Tunnel), `domain` (your own domain) or `proxy` (behind your own proxy); `1`, `2` and `3` work too, as do the flags `--tunnel`, `--domain` and `--proxy` | asked |
| `MDMESH_HOST` | A, B | the public hostname only, e.g. `mdm.example.com` (no `https://`), optionally `:port` | asked |
| `MDMESH_TUNNEL_TOKEN` | A, B | the Cloudflare Tunnel token (tunnel mode) | asked |
| `MDMESH_ACME_EMAIL` | A, B | the email for Let's Encrypt (domain mode); empty for none | asked |
| `MDMESH_BIND` | A, B | where MDMesh listens for your proxy, `IP:port` (proxy mode) | asked, default `127.0.0.1:8080` |
| `MDMESH_TRUSTED_PROXIES` | A, B | your proxy's addresses or ranges, or `host` for a proxy on this machine (proxy mode) | asked, default `host` |
| `MDMESH_ORIGIN_TLS` | A, B | `1`: HTTPS from your proxy to MDMesh, with MDMesh's own CA (proxy mode) | not asked: `0` |
| `MDMESH_REPO` | A | the GitHub repo to install from, `owner/name` | asked, default `MDMesh-app/MDMesh` |
| `MDMESH_IMAGE_OWNER` | A | the GHCR owner of the images, lowercase | asked, default `mdmesh-app` |
| `MDMESH_ASSUME_YES` | C | `1`: the same as `-y` | you're asked to type `yes` |
| `MDMESH_BASE_URL` | C | the public base URL, `https://…` (a new `http://` one needs `MDMESH_ALLOW_HTTP=1`: the agent on Android 9 and later can't reach it) | asked; a re-run keeps the current one |
| `MDMESH_ALLOW_HTTP` | C | `1`: allow a new `http://` base URL, for a lab or test install (the agent on Android 9 and later can't reach it, and the address can't change once devices have enrolled) | not asked: `0`, so a new `http://` base URL stops the installer |
| `MDMESH_HTTP_PORT` | C | the HTTP port, 1-65535 | asked, default 8080 or the current port |
| `MDMESH_REPLACE_DATA` | C | `no` (Keep) or `yes` (Erase), when the database holds data | asked; `-y` keeps the data |

setup.sh (B) asks only when it writes a new `.env`; a re-run reuses its `.env` and ignores these answers.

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

On your own domain: set these, then run the checked install block in
[Option A](#option-a--quick-start-no-clone-published-images). It passes them on to `quickstart.sh` (and sets
`MDMESH_VERSION` to the release it checked, which wins over one in an answers file).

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

Then run the same Option A block. To see what it would do first, add `MDMESH_DRY_RUN=1` to the exports.

The installer never prints the token (nor with `bash -x`), and no program it starts sees it in its arguments or
environment. `./setup.sh --update` hands it only to the release's setup.sh it runs next, which takes it out at once;
the native installer never gets it.

Delete the file once the install is done.

### A native install with no questions

A fresh install, from a clone: `sudo MDMESH_ASSUME_YES=1 MDMESH_BASE_URL=https://mdm.example.com ./setup.sh --native`.

To update one, run `sudo ./setup.sh --update --native`: it asks nothing and keeps the install's address, so don't pass
one.

[`install/options.json`](install/options.json) lists each answer's variable, rule, default and question, and CI checks
it against the installers.

## First login and enrolling devices

Sign in as **admin** with the temporary password the installer printed, then set your own. To enroll a device:

1. Open **Enroll** and choose a configuration. The page shows its QR code.
2. Factory-reset an Android device (Android 7.0 or later) and tap the welcome screen six times to open the QR
   scanner.
3. Scan the code. The device enrolls as Device Owner and checks in.

For agent development, a debug build can also become Device Owner over adb with `adb shell dpm set-device-owner`
([the agent's adb steps](agent-android/README.md#adb-device-owner-dev-enrollment-loop)).

### The agent APK and the QR code

One prebuilt agent APK works for every deployment. The server URL travels in the enrollment QR
(`com.mdmesh.SERVER_URL`), not in the APK.

The updater serves the agent of the release the server runs at `/files/agent.apk`, verified against that release's
signed manifest. A server whose release isn't published, such as a development build, or has no agent in its manifest,
gets the latest release's. If none is served, the Enroll page says so on Docker installs (a native install can host one
there by hand).

Generate the QR on the console's **Enroll** page, with the console open at your `BASE_URL`. The QR holds:

- the address the console is open at (the page warns when that is localhost, `http://`, a local address or not
  `BASE_URL`, since devices keep it until a factory reset);
- the APK location;
- an enrollment token: single-use and valid for 24 hours by default, or, to set up a batch, for up to 100 devices and
  30 days (the API allows up to 1000 devices).

**Stop all codes** on the same page ends every code that still works.

## Updates, recovery and logs

- **Updates** and version notes: [docs/UPGRADING.md](docs/UPGRADING.md).
- **Recovery** (the `/recovery` page, rollback, restoring by hand): [docs/RECOVERY.md](docs/RECOVERY.md).
- **Server logs** and a temporary DEBUG log: [docs/OPERATIONS.md, Server logs](docs/OPERATIONS.md#server-logs). The
  edge's log of every request, off until you turn it on: [Access log](docs/OPERATIONS.md#access-log).
- **Settings**: [configuration reference](docs/SETTINGS.md#configuration-reference).
- **Console accounts and roles**: [docs/USER_MANAGEMENT.md](docs/USER_MANAGEMENT.md).
- **Device configurations** and **kiosk mode**: [docs/CONFIGURATIONS.md](docs/CONFIGURATIONS.md) and
  [docs/KIOSK.md](docs/KIOSK.md).
- **Devices that ran the legacy launcher**: [docs/LEGACY_LAUNCHER.md](docs/LEGACY_LAUNCHER.md).
- [Health checks](docs/OPERATIONS.md#health-checks), [backups](docs/RECOVERY.md#backups-and-restore),
  [moving to a new BASE_URL](docs/OPERATIONS.md#moving-to-a-new-base_url),
  [uninstalling](docs/OPERATIONS.md#uninstalling) and [security](docs/SERVER_SECURITY.md#security-notes).

## On other pages

These sections moved. Old links to them land here.

**Your own proxy and edge rules**

<a id="where-mdmesh-listens"></a>[Where MDMesh listens](docs/PROXY.md#where-mdmesh-listens) ·
<a id="your-proxys-address-as-mdmesh-sees-it"></a>[Your proxy's address, as MDMesh sees it](docs/PROXY.md#your-proxys-address-as-mdmesh-sees-it) ·
<a id="what-setup-writes"></a>[What setup writes](docs/PROXY.md#what-setup-writes) ·
<a id="your-proxys-configuration"></a>[Your proxy's configuration](docs/PROXY.md#your-proxys-configuration) ·
<a id="https-between-your-proxy-and-mdmesh"></a>[HTTPS between your proxy and MDMesh](docs/PROXY.md#https-between-your-proxy-and-mdmesh) ·
<a id="things-to-watch-for"></a>[Things to watch for](docs/PROXY.md#things-to-watch-for) ·
<a id="the-order-rules-run-in"></a>[The order rules run in](docs/PROXY.md#the-order-rules-run-in) ·
<a id="which-files-are-loaded"></a>[Which files are loaded](docs/PROXY.md#which-files-are-loaded) ·
<a id="check-and-load-a-new-rule"></a>[Check and load a new rule](docs/PROXY.md#check-and-load-a-new-rule) ·
<a id="when-a-rule-breaks-the-edge"></a>[When a rule breaks the edge](docs/PROXY.md#when-a-rule-breaks-the-edge)
