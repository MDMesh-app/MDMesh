# Deploying MDMesh

<sub>[← README](README.md) · **Deploy** · [Upgrading](docs/UPGRADING.md) · [Operations](docs/OPERATIONS.md) · [Structure](STRUCTURE.md) · [Contributing](CONTRIBUTING.md) · [Releasing](RELEASING.md)</sub>

This page is for people who install and run an MDMesh server. It helps you choose an install, run it, and sign in to
enroll your first device. For an overview of MDMesh, read the [README](README.md) first. To update an install, see
[docs/UPGRADING.md](docs/UPGRADING.md).

Each install generates its own secrets and admin login. There are no default passwords. The admin must set its own
password on first login.

## Which install is for me?

Most people want the quick start: one command, Docker, published images, one-click updates and rollback. The quick
start's main question is how your phones will reach MDMesh:

| Your situation | Pick | What MDMesh does |
|---|---|---|
| Your domain is on Cloudflare, and you'd rather open no ports | [Quick start](#install-with-the-quick-start), **1 Cloudflare Tunnel** | Phones reach it through the tunnel; Cloudflare does HTTPS. |
| A domain points at this machine, and ports 80/443 are free | [Quick start](#install-with-the-quick-start), **2 Your own domain** | Gets its own Let's Encrypt certificate and answers on 80/443. |
| nginx, Apache, Caddy or Traefik already does HTTPS here (ports 80/443 are taken) | [Quick start](#install-with-the-quick-start), **3 Behind your own proxy** | Listens on `127.0.0.1:8080`; your proxy forwards to it. |
| No Docker | [Native](#install-natively-without-docker) | Tomcat as a systemd service, behind your own proxy. |

The [from-source install](#install-from-source) offers the same three modes as the quick start. It
runs images you build yourself.

### What each install needs

| Install | Processor | Needs |
|---|---|---|
| Quick start | x86_64, or Arm64 from 0.6.0 | Docker with Compose v2, `curl`, and `openssl` 3.0+ (or an older `openssl` and `minisign`) |
| From source | x86_64 or Arm64 | Docker with Compose v2 and a clone |
| Native | x86_64 or Arm64 (aarch64) | Debian 12/13 or Ubuntu 24.04, root, `git` |

The quick start's checked install also needs `minisign` to check the script.

From source, `./setup.sh --update` also needs `git`, `curl`, and `openssl` 3.0+ (or an older `openssl` and
`minisign`). `python3` is optional. setup.sh uses it to verify the release for the QR.

On a native install, `--update` installs `curl` and `openssl` when they are missing.

### Processor support

Native runs on x86_64 and Arm64 (aarch64).

The published Docker images serve the quick start and updates from **Settings → Updates**. From 0.6.0, they cover
x86_64 and Arm64, and Docker pulls the image for your host's processor.

The from-source install builds the images on your host, from base images that cover both processors. CI builds them
on Arm64, but doesn't test `setup.sh` there.

32-bit Arm is not supported.

Older versions: before 0.6.0, the published images are x86_64 (amd64) only. On Arm64, the 0.6.0 and later quick start
stops before it pulls anything when you ask it for an earlier release (`MDMESH_VERSION`). An earlier release's own
quick start doesn't check, and fails at the image download.

### Hostname and base URL

The quick start and from source ask for the public hostname and set `BASE_URL=https://<hostname>`. Native asks for
the full base URL (`https://…`). Native accepts `http://` too. See the
[rules](docs/OPERATIONS.md#base-url-and-hostname-rules).

<a id="option-a--quick-start-no-clone-published-images"></a>

## Install with the quick start

The quick start installs MDMesh with Docker from the published images, with no clone.

### What the quick start needs

The quick start needs Docker with Compose v2, `curl`, and `openssl` 3.0+ (or an older `openssl` and `minisign`). It
uses OpenSSL 3.0 or newer to check the release signature. On a host with OpenSSL 1.1.1 (Ubuntu 20.04, RHEL/Alma/Rocky
8, Amazon Linux 2), install `minisign` first. The quick start then uses `minisign` instead.

The quick start also needs a published release whose GHCR packages are public: `mdmesh-server`, `mdmesh-web` and
`mdmesh-supervisor`. If they aren't public, run `docker login ghcr.io` first ([RELEASING.md](RELEASING.md)).

The install directory, and everything the quick start uses in it, must be yours or root's. None of it can be a link,
and nobody else may write to it. The quick start refuses a directory another user made, or one others may write
(`/tmp`, say), before it reads anything in it. It also refuses a directory of yours left open by a `0002` umask. It
then prints the `chmod go-w` to run, if nobody else could have changed the directory.

### Run the checked install

The checked install needs `minisign`. Run it from the directory where you want `./mdmesh` created:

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

The block downloads `quickstart.sh` and the signed manifest from the latest release. It checks the manifest's
signature with `minisign` against the release key, which is the key line of `release/minisign.pub`. It checks that the
manifest is that release's, and that the manifest holds `quickstart.sh`'s SHA-256. Only then does it run the script,
with `MDMESH_VERSION` set to that release. The quick start then installs exactly the release the block checked.

If a download or check fails, the block says so and nothing runs. The block runs in a subshell and removes its
temporary directory afterwards. The checked install needs releases from 0.5.0 on, because earlier ones don't publish
`quickstart.sh`. The README's one-line command runs the same release asset without these checks.

### Run the quick start without minisign

Without `minisign`, use this shortcut. It looks up the latest release's tag and runs `quickstart.sh` from
`refs/tags/<tag>` in the repository. **The shortcut runs `quickstart.sh` without checking it.** The script verifies
everything it downloads, but not itself. The shortcut accepts only a `vX.Y.Z` release tag and stops otherwise. What
protects that tag is in [RELEASING.md](RELEASING.md#how-a-deployment-trusts-a-release).

```bash
(
  t=$(curl -fsSLI -o /dev/null -w '%{url_effective}' https://github.com/MDMesh-app/MDMesh/releases/latest | sed -n 's#^https://github\.com/MDMesh-app/MDMesh/releases/tag/\(v[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)$#\1#p')
  [ -n "$t" ] && q=$(curl -fsSL "https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/$t/quickstart.sh") ||
    { echo "Could not get the latest release's quickstart.sh. Nothing was installed." >&2; exit 1; }
  bash -c "$q" quickstart.sh
)
```

### What the quick start asks and does

The quick start asks, in this order:

- how your phones will reach MDMesh ([the three modes](#how-phones-reach-mdmesh));
- the GitHub repo and the GHCR image owner to pull releases from. Press Enter to keep MDMesh's own, unless you run a
  fork ([defaults](#answering-the-questions-in-advance));
- the public hostname;
- what the mode needs: the tunnel token, an email for Let's Encrypt, or where MDMesh listens and your proxy's address.

Then the quick start creates `./mdmesh`, downloads the pull-only compose file and the seed, and generates secrets. It
pulls and starts the stack and seeds the database. It prints the console URL and a temporary admin password.

To skip the first question, add the mode after the command: `--tunnel`, `--domain` or `--proxy`. For example,
`bash <(curl …/quickstart.sh) --proxy`. With the checked install, `export MDMESH_MODE=proxy` before the block instead.

### Finish a quick start that stopped

The quick start can stop after it wrote `.env`, for example on an image pull or a port in use. Fix the cause, then run
the quick start again with `MDMESH_DIR` set to that directory. The quick start prints this advice when it stops. It
finishes the install with the same `.env`.

If the quick start had already seeded the database, it shows a new temporary admin password, unless you had set your
own. The earlier password was never shown.

Don't delete that `.env` while the install's volumes exist. The database keeps the password in it.

### Work in a quick-start install

Run every `docker compose` command from `./mdmesh`, where `.env` lives.

The install is pinned to the latest release. `CURRENT_VERSION` names the release. `SERVER_VERSION`, `WEB_VERSION` and
`SUPERVISOR_VERSION` name its images by digest (`0.5.0@sha256:…`).

Updates are one click ([Upgrading](docs/UPGRADING.md#quick-start-installs)).

### Install a named release

If the quick start can't look up the latest release, because the GitHub API is unreachable or rate-limited, it stops
and says so. Run it again later, or name the release:

```bash
MDMESH_VERSION=X.Y.Z bash <(curl -fsSL https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/vX.Y.Z/quickstart.sh)
```

This command doesn't check `quickstart.sh`, like the shortcut.

### How the quick start checks a release

Before the quick start uses anything from the release, it checks the release's `manifest.json` against the release
signing key. The key is in minisign format. The quick start checks it with `openssl` 3.0+, or with `minisign` when
that is installed.

The signed manifest holds the image digests. It also holds the SHA-256 of the compose files, the seed and
`install/lib/db.sh`, which come from the release's tag. A file that doesn't match stops the install.

The trust root is `quickstart.sh` itself, which carries a copy of `release/minisign.pub`. That copy is either checked
or taken on trust:

- the checked install checks it against the signed manifest;
- the shortcut takes it on trust from the release's tag;
- the README's command takes it on trust as the release asset.

A fork with its own signing key sets `MDMESH_RELEASE_PUBKEY` to the key line of its `release/minisign.pub`.

## How phones reach MDMesh

The quick start and the from-source install set up one of three hosting modes. Updates, rollbacks and `setup.sh`
re-runs keep the mode. To change it later, see
[Upgrading, Changing the hosting mode](docs/UPGRADING.md#changing-the-hosting-mode).

In every mode, MDMesh's edge (Caddy) is in front of the server. The edge serves the console. It routes the API, the
agent's wake socket and the recovery page, and adds the security headers. Postgres and the server publish no host
ports.

```text
How will your phones reach MDMesh?
  1) Cloudflare Tunnel       easiest: no ports to open (domain on Cloudflare)
  2) Your own domain         MDMesh gets its own HTTPS (ports 80/443 must reach this machine)
  3) Behind your own proxy   your nginx/Apache/Caddy/Traefik does HTTPS; MDMesh listens on 127.0.0.1:8080
```

If something on the machine already listens on port 80 or 443, the question says so. That is usually a web server of
yours, and mode 3 is the mode for it.

### 1. Cloudflare Tunnel

Cloudflare Tunnel mode needs no open ports, and Cloudflare manages TLS. You need a domain in a Cloudflare account.

1. Create a tunnel in **Zero Trust → Networks → Tunnels**.
2. Route the tunnel's public hostname to `http://caddy:80`.
3. Paste the tunnel token when the installer asks for it.

The stack runs `cloudflared` too. `.env`: `COMPOSE_PROFILES=cloudflare`.

### 2. Your own domain

Before you install, point the domain's DNS at this machine and open ports 80 and 443. Caddy gets a Let's Encrypt
certificate and answers on both ports. The email the installer asks for gets the certificate notices.
`.env`: `COMPOSE_FILE=docker-compose.yml:docker-compose.domain.yml`.

### 3. Behind your own proxy

Use this mode on a machine where nginx, Apache, Caddy or Traefik already does HTTPS for other sites. Your proxy keeps
ports 80/443 and its certificate, and forwards one hostname to MDMesh. MDMesh's edge gets no certificate of its own.
The edge listens on one address, `127.0.0.1:8080` by default.

1. Run the quick start with `--proxy`, or `./setup.sh --proxy` from source.
2. Answer the installer's three questions for this mode:
   - the public hostname your proxy serves, for example `mdm.example.com`;
   - where MDMesh listens, `MDMESH_BIND` ([Where MDMesh listens](#where-mdmesh-listens));
   - your proxy's address as MDMesh sees it, `TRUSTED_PROXIES`
     ([Which proxy addresses MDMesh trusts](#which-proxy-addresses-mdmesh-trusts)).
3. Point your proxy at `MDMESH_BIND` with one of the [ready configurations](#configure-your-proxy).

The installer writes `BASE_URL=https://mdm.example.com`, `COMPOSE_FILE=docker-compose.yml:docker-compose.proxy.yml`,
`MDMESH_BIND`, `TRUSTED_PROXIES` and `MDMESH_ORIGIN_TLS` to `.env`. The overlay publishes the edge on `MDMESH_BIND`
and nothing else.

If you edit `.env` by hand, write `COMPOSE_FILE` and `TRUSTED_PROXIES` as plain values, without `${VAR}`. The
installers and the updater (the `supervisor` service) read them as written.

#### Where MDMesh listens

`MDMESH_BIND` is where MDMesh listens, with the default `127.0.0.1:8080`. Keep the default for a proxy on this
machine.

For a proxy on another machine, use the address of this one on the network the proxy reaches it by, e.g.
`10.0.0.5:8080`. Use a private interface, not `0.0.0.0`, which also listens on a public one. Keep that port off the
internet.

A firewall rule for that port must go in Docker's `DOCKER-USER` chain. Docker publishes ports past ufw, firewalld and
your own `INPUT` rules. For example, with eth0 the public interface:

```bash
iptables -I DOCKER-USER -i eth0 -p tcp -m conntrack --ctorigdstport 8080 ! -s <your proxy's IP> -j DROP
```

Use your `MDMESH_BIND` port in place of 8080. For an IPv6 `MDMESH_BIND`, add the same rule with `ip6tables`
([Docker and iptables](https://docs.docker.com/engine/network/packet-filtering-firewalls/)). With Docker's nftables
firewall backend, there is no `DOCKER-USER` chain. Filter in your own nftables table instead. Then check from another
machine that only your proxy reaches the port.

On a Docker version before 28, a port published on `127.0.0.1` can be reached by other machines on the same local
network ([moby#45610](https://github.com/moby/moby/issues/45610)). Those machines could then name their own address.
Update Docker, or drop such traffic in the firewall.

The installers check that nothing listens on `MDMESH_BIND` before they write `.env`. If the edge still can't publish
it, set another address in `.env` and run `docker compose up -d`. On a quick start, run the quick start again instead.
It finishes the install with the same `.env`.

#### Which proxy addresses MDMesh trusts

`TRUSTED_PROXIES` is your proxy's address as MDMesh sees it, with the default `host`. MDMesh believes
`X-Forwarded-For` and `X-Forwarded-Proto` from these addresses only. `X-Forwarded-For` gives the client's address, for
sign-in limits, the audit log and a device's public IP. Anyone else's `X-Forwarded-For` and `X-Forwarded-Proto` are
ignored.

For a proxy elsewhere, set its IP address, or a range that holds your proxies and not your clients. A range can be no
wider than an IPv4 /8 or IPv6 /16. Write IPv4 addresses as IPv4, not `::ffff:…`. Separate several addresses with
spaces or commas.

`host` means a proxy on this machine. Docker delivers that proxy's connections from the stack network's gateway, which
`host` stands for. `host` is accepted only with a loopback `MDMESH_BIND`: `127.0.0.1` or `[::1]`. The installers
and the edge refuse `host` on any other address. There, other machines' connections can arrive from that same gateway
(Docker Desktop, rootless Docker, IPv6).

**`host` trusts every program on this machine, not only your proxy.** Anyone who can run commands here can reach the
edge from that gateway and name any client address. That gets them past the sign-in limits, and past a `client_ip`
rule of your own. Keep `host` for a machine where only your proxy runs, or where nobody else has a shell. Otherwise,
list your proxy's own address.

With rootless Docker or Docker Desktop, every connection to `MDMESH_BIND` arrives from Docker's gateway. MDMesh
then can't see a proxy on another machine by its address. It believes no one's `X-Forwarded-For`, and every client
counts as one address for the sign-in limits. The installers warn about it. Keep the proxy on the same machine, and
MDMesh on `127.0.0.1` there.

#### Configure your proxy

Each of these ready configurations is tested in front of MDMesh in CI:

| Proxy | File |
|---|---|
| nginx | [`docs/proxies/nginx.conf`](docs/proxies/nginx.conf) |
| Apache httpd 2.4.47+ | [`docs/proxies/apache.conf`](docs/proxies/apache.conf) |
| Caddy | [`docs/proxies/Caddyfile`](docs/proxies/Caddyfile) |
| Traefik v3 | [`docs/proxies/traefik.yml`](docs/proxies/traefik.yml) and [`traefik-dynamic.yml`](docs/proxies/traefik-dynamic.yml) |

Replace `mdm.example.com` and the certificate paths. Whatever the proxy, it must:

- forward every path unchanged, with the public `Host`: no prefix stripped, nothing decoded;
- set `X-Forwarded-For` to the address it sees, and send `X-Forwarded-Proto`;
- pass WebSocket upgrades, and allow at least 60 seconds of quiet on them;
- accept request bodies of 500 MB (APK uploads in the console), and not time out a long upload.

Your proxy can overwrite `X-Forwarded-For` or append a plain IP. MDMesh's edge reads it from the right. A native
install has its own rule: see [Device public address](docs/OPERATIONS.md#device-public-address).

The agent's wake socket at `/agent/ws/…` stays open while idle. The agent pings every 50 seconds. The examples allow
an hour of quiet.

Behind a CDN or a load balancer in front of your proxy, have your proxy take the client's address from it first. In
nginx, that is `set_real_ip_from` and `real_ip_header`. Then the address your proxy forwards is the client's.

For Traefik with the Docker provider, run Traefik with `network_mode: host`, or point its file provider at
`MDMESH_BIND`, as in the example.

#### Use HTTPS between your proxy and MDMesh

Use HTTPS between your proxy and MDMesh when the proxy is on another machine.

1. Set `MDMESH_ORIGIN_TLS=1` in `.env`, or answer it in advance.
2. Run `docker compose up -d caddy`. MDMesh's edge then speaks HTTPS on `MDMESH_BIND`. Its certificate is for your
   public hostname, from its own CA: Caddy's internal CA, kept in the `caddy_data` volume.
3. Copy the CA's root certificate to your proxy:

   ```bash
   docker compose cp caddy:/data/caddy/pki/authorities/local/root.crt ./mdmesh-origin-ca.crt
   ```

4. Have your proxy check MDMesh's certificate against that root certificate. Each example has the lines for it,
   commented out (nginx: `proxy_ssl_name` and `proxy_ssl_trusted_certificate`).

Your proxy must send the public hostname as `Host`. A proxy that sends no TLS server name still gets the certificate.

Keep the `caddy_data` volume. A new one makes a new CA, which your proxy would have to trust again.

### Your own edge rules

You can add your own rules to MDMesh's edge: an IP allowlist for the console, an extra header, a redirect. The edge
imports every `*.caddy` file in `site.d/` in the install directory into its site, after MDMesh's own settings. It
skips hidden files, `.*.caddy`, such as an editor's lock file or a rule you set aside as `.office.caddy`. The
installers create `site.d`, with a short README. Updates and rollbacks never touch `site.d`.

For example, `site.d/office-only.caddy`:

```caddyfile
# The console's API only from the office (client_ip: the client as the edge believes it, also behind your proxy).
@outside {
	path /rest/private/*
	not client_ip 203.0.113.0/24
}
handle @outside {
	respond 403
}
```

The edge reads its rules in this order:

1. MDMesh's path checks. A request with a `;` or an encoded `/` in a server path is refused, also under a rule of
   yours.
2. Your files.
3. MDMesh's own routes.

The first `handle` that matches answers. Wrap a rule that answers requests in `handle`, as the example does. A
directive outside a `handle` applies to every request that gets that far: a bare `respond` would answer all of them.
CI runs this example.

#### Which rule files the edge loads

Your rules reach every visitor, so the edge never loads what anyone else could change:

- `site.d` must be a real directory, not a link. It must be yours or root's, and nobody else may write to it.
- Each `*.caddy` file in it must be a regular file, not a link. It must be owned by `site.d`'s owner or root, and be
  writable by its owner only: `chmod 644`.
- Each file stands alone. The edge pastes it into MDMesh's site, inside its route, so it can't define a snippet
  (`(name) { … }`).
- A file with an `import` line is left out, because the file it imports wouldn't be checked. Repeat a shared directive
  in each file, or put one that applies to every request in a file of its own.

When `site.d` fails these rules, the quick start stops and says so, as for any path in its install directory.
`./setup.sh` leaves `site.d` unconnected and says why. A later `./setup.sh` run connects it once `site.d` passes.

The edge checks every file when it starts. It leaves out any file that fails, and says why in
`docker compose logs caddy`. The edge starts without that file. If `site.d` itself is open to others, the edge starts
without all of them.

Under rootless Docker or userns-remap, a file of the host's root shows up as uid 65534 and is left out. Make the files
yours.

On Windows (WSL2, Docker Desktop), keep the install directory inside the Linux filesystem (`~/…`), not on a Windows
drive (`/mnt/c/…`). Files on a Windows drive show as writable by everyone, so every rule would be left out.

#### Check and load a new rule file

Check a new file, then restart the edge:

```bash
docker compose exec -e MDMESH_RAW_SITE_D=1 caddy caddy validate --config /etc/caddy/Caddyfile && docker compose restart caddy
```

The edge checks its files when it starts. A `caddy reload` keeps the edge's settings, but it reloads the files checked
at start, not a new one. Restart the edge to load a new file.

`MDMESH_RAW_SITE_D=1` checks `site.d` as it is now, through the same per-file check as a start. It validates exactly
the files a restart would load. The check fails, and says why, in three cases:

- a restart would leave a file out (hidden ones aside: they are never rules);
- it couldn't read `site.d`;
- it finds no `*.caddy` file at all. Most likely, `site.d` isn't mounted: see [Where site.d lives](#where-sited-lives).

When the check fails, the restart after `&&` never runs, and the edge never restarts without a rule you expect. The
edge itself still starts without such a file.

#### Fix a rule that stops the edge

A rule that doesn't parse stops the edge, and with it the console and `/recovery`, until it is fixed. The check needs
a running edge, so it can't run then. Fix or remove the file. Docker's next restart of the edge loads it.
`docker compose logs caddy` says why the edge stopped.

An update whose edge doesn't start with your rules is rolled back by itself, like an update whose server fails its
health check. That happens with a rule the new Caddy refuses. `docker compose logs caddy` says which rule.

#### Where site.d lives

`.env`'s `MDMESH_SITE_DIR` names the `site.d` directory. It is an absolute path, so the updater mounts the same one.

Older versions: an install from before 0.6.0 gets `MDMESH_SITE_DIR` at its first `./setup.sh` run (from source). A
quick start gets it as in [Upgrading, v0.6.0](docs/UPGRADING.md#v060).

<a id="option-b--from-source-clone--build"></a>

## Install from source

The from-source install builds the images from a clone. Clone the repository and run setup.sh:

```bash
git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
./setup.sh --update      # checks out the newest signed release, then sets it up
```

The wizard asks how your phones will reach MDMesh, as the quick start does
([the three modes](#how-phones-reach-mdmesh)). `./setup.sh --tunnel`, `--domain` or `--proxy` answers it.

The wizard then writes `.env` (mode 600), builds the images and starts the stack. It seeds the database and prints the
console URL and the **admin** password. The password is shown only once, so save it.

If the release's signed manifest verifies, setup.sh puts the agent's signing checksum in the enrollment QR. If it
doesn't, the console keeps its debug enrollment defaults ([trust chain](docs/OPERATIONS.md#agent-apk-trust-chain)).

### What `./setup.sh --update` does

`--update` looks up the release tags. It checks the newest release's signed manifest, as the quick start does, with
the clone's `release/minisign.pub`. It checks that the commit the manifest names is the one the tag points to. Then it
fetches and checks out that commit and runs that release's setup.sh.

A newest tag whose release isn't published yet (GitHub answers 404) is skipped, and `--update` says so. Over an
install, `--update` never goes below the release the clone is on. It tries at most the 5 newest tags.

`--update` stops in these cases:

- GitHub can't be reached: a timeout, DNS, TLS or a server error, each retried twice. It then changes nothing.
- The manifest doesn't verify, or, from before 0.5.0, names no commit.
- The clone has local changes.

Before setup.sh moves the install to another version, it dumps the database to `backups/` in the clone
([Backups and restore](docs/OPERATIONS.md#backups-and-restore)).

### Update a from-source install

Run the same `./setup.sh --update` command to update later. The clone stays on a release tag, so don't `git pull`.

### Move a 0.4.x clone to 0.5.0

A clone from 0.4.x has no `--update`. Move it to 0.5.0 once, whether it is on `main` or on a release tag:

```bash
git fetch --tags && git checkout v0.5.0 && ./setup.sh --update
```

On a native install, run this instead:

```bash
git fetch --tags && git checkout v0.5.0 && sudo ./setup.sh --update --native
```

Git refuses the checkout if it would overwrite local changes. `--update` stops on any local changes it would carry
along. From then on, `./setup.sh --update` is enough.

### The from-source stack

The stack runs `postgres`, `server` (Tomcat), `caddy` (the edge, serving the console) and `supervisor` (the updater:
updates and the recovery page). In tunnel mode, it also runs `cloudflared`. Postgres and the server publish no host
ports.

```bash
docker compose up -d
docker compose logs -f server
docker compose down
```

Each of these commands reads the mode from `.env`: `COMPOSE_FILE` and `COMPOSE_PROFILES`, as
[each mode](#how-phones-reach-mdmesh) shows them. When you start the stack by hand, set them in `.env` too, not with
`-f` or `--profile`. The updater gets them from `.env`. Otherwise, an update or rollback in the console would
recreate the edge without its ports.

### Re-run or reset setup.sh

Re-runs reuse `.env` and never re-seed a database that holds data.

`./setup.sh --reset` regenerates `.env` and its secrets. `--reset` is only safe on an empty database. **Run
`docker compose down -v` first, which deletes all data.**

<a id="option-c--native-no-docker"></a>

## Install natively, without Docker

The native install runs the server in Tomcat as a systemd service, behind your own TLS proxy. Clone the repository,
then run the installer as root:

```bash
git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
sudo ./setup.sh --update --native    # newest signed release, then install/install-native.sh
```

The native install is tested on Debian 12, Debian 13 and Ubuntu 24.04. The installer never calls `sudo`. On a
root-only host, such as a Proxmox LXC container or a minimal Debian image, run `./setup.sh --update --native` as root.

### What the native install needs

The only prerequisite is `git`. The rest comes from apt. `sudo ./setup.sh --update --native` first installs `curl`
and `openssl` when they are missing, to check the release.

Two runtimes the distros don't all ship are downloaded into `/opt/mdmesh-runtime`. They are pinned versions, checked
against SHA-256s:

- Node 24, unless a Node 24 that the `mdmesh` service account can run is already on `PATH`. Your system Node is left
  alone.
- JDK 17, unless one is found under `/usr/lib/jvm` or `/opt`, or at `JAVA17_HOME`, or apt has `openjdk-17-jdk`.
  Where apt has none (Debian 13), the installer downloads Temurin 17.

Both downloads are pinned for x86_64 and Arm64 (aarch64), and the apt packages the installer uses are built for both.
CI tests the native install on x86_64. On another 64-bit architecture, install both runtimes yourself first. The
native install is untested there. 32-bit Arm is not supported.

Use PostgreSQL 15 or newer, as on the tested distros. With an older one already installed, the installer warns. The
install works, but [restoring a backup](docs/OPERATIONS.md#backups-and-restore) needs 15 or newer.

### Answer the native installer's questions

The installer asks you to type `yes`, then asks for the base URL and the HTTP port. `-y` skips these questions and
answers Keep on an upgrade. `--update` over an install skips them too. `-v` shows the full output.

- Base URL: set `MDMESH_BASE_URL=https://mdm.example.com` to answer it in advance. `-y` requires it on a fresh
  install. Re-runs keep the current one unless you set it ([Upgrading](docs/UPGRADING.md#native-installs)).
- Port: set `MDMESH_HTTP_PORT=9090` to answer it in advance. The default is the port the install already uses (8080
  on a fresh install), and `-y` takes that default.

### Native installer options

`--reset` is Docker-only, and `--native` ignores it. `--native` ignores `--allow-downgrade` too, except with
`--update`. There, `--allow-downgrade` lets the clone go back to the newest release
([Upgrading](docs/UPGRADING.md#from-source-docker-installs)).

To wipe a native install, choose Erase or set `MDMESH_REPLACE_DATA=yes`.

In Docker mode, setup.sh rejects options it doesn't know.

The installer also accepts the older names `BASE_URL`, `HTTP_PORT`, `REPLACE_DATA` and `ASSUME_YES`
([all the answers](#answering-the-questions-in-advance)).

Pass other settings, such as SMTP and `LEGACY_DEVICE_API`, in the installer's environment
([configuration reference](docs/OPERATIONS.md#configuration-reference)).

### What the native install puts on the host

| Part | Service | Files |
|---|---|---|
| Server: Tomcat in `/opt/mdmesh-tc` | `mdmesh-server.service`, run by the unprivileged `mdmesh` user | Settings in `/opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml`; uploaded files and backups in `/opt/mdmesh` |
| Updater | `mdmesh-supervisor.service`, listening on loopback `:9000` | Settings in `/etc/mdmesh/supervisor.env` |

```bash
systemctl status mdmesh-server        # health, PID, recent log lines
systemctl restart mdmesh-server       # after editing conf/Catalina/localhost/ROOT.xml
journalctl -u mdmesh-server -f        # follow Tomcat's stdout/stderr
```

The installer doesn't open ports 80/443, so put your own TLS proxy in front. If the chosen port is held by a process
the installer didn't start, the installer stops rather than kill that process.

### Update a native install

To upgrade, run the same command again ([Upgrading](docs/UPGRADING.md#native-installs)). A clone from 0.4.x first
needs the one-time move in [Move a 0.4.x clone to 0.5.0](#move-a-04x-clone-to-050).

<a id="answering-the-questions-in-advance"></a>

## Answer the installers' questions in advance

Every question the installers ask can be answered before they run, with an environment variable or a line in an
answers file. A question with an answer isn't asked. A question without one is asked as usual.

Each answer is checked with the same rule as its question, whether given in advance or typed at the question. A wrong
answer stops the installer before it changes anything. The tunnel token is never printed.

| Variable | Installer | Answer | If not given |
|---|---|---|---|
| `MDMESH_MODE` | quick start, from source | `tunnel` (Cloudflare Tunnel), `domain` (your own domain) or `proxy` (behind your own proxy) | asked |
| `MDMESH_HOST` | quick start, from source | the public hostname only, e.g. `mdm.example.com` (no `https://`), optionally `:port` | asked |
| `MDMESH_TUNNEL_TOKEN` | quick start, from source | the Cloudflare Tunnel token (tunnel mode) | asked |
| `MDMESH_ACME_EMAIL` | quick start, from source | the email for Let's Encrypt (domain mode); empty for none | asked |
| `MDMESH_BIND` | quick start, from source | where MDMesh listens for your proxy, `IP:port` (proxy mode) | asked, default `127.0.0.1:8080` |
| `MDMESH_TRUSTED_PROXIES` | quick start, from source | your proxy's addresses or ranges, or `host` for a proxy on this machine (proxy mode) | asked, default `host` |
| `MDMESH_ORIGIN_TLS` | quick start, from source | `1`: HTTPS from your proxy to MDMesh, with MDMesh's own CA (proxy mode) | not asked: `0` |
| `MDMESH_REPO` | quick start | the GitHub repo to install from, `owner/name` | asked, default `MDMesh-app/MDMesh` |
| `MDMESH_IMAGE_OWNER` | quick start | the GHCR owner of the images, lowercase | asked, default `mdmesh-app` |
| `MDMESH_ASSUME_YES` | native | `1`: the same as `-y` | you're asked to type `yes` |
| `MDMESH_BASE_URL` | native | the public base URL, `https://…` (`http://` works too) | asked; a re-run keeps the current one |
| `MDMESH_HTTP_PORT` | native | the HTTP port, 1-65535 | asked, default 8080 or the current port |
| `MDMESH_REPLACE_DATA` | native | `no` (Keep) or `yes` (Erase), when the database holds data | asked; `-y` keeps the data |

`MDMESH_MODE` also takes `1`, `2` and `3`. The flags `--tunnel`, `--domain` and `--proxy` answer it too.

From source, setup.sh asks only when it writes a new `.env`. A re-run reuses its `.env` and ignores these answers.

### Answers file, no-questions and dry-run settings

- `MDMESH_ANSWERS=/full/path/answers.env` reads answers from a file of `KEY=VALUE` lines. `#` comments are allowed.
  The file is never run as a script. A variable set in the environment wins over the file.
- `MDMESH_NONINTERACTIVE=1` never asks. A missing answer with a default takes it, and any other stops the installer,
  naming its variable. Use it whenever there is no terminal to answer on. The native installer also needs
  `MDMESH_ASSUME_YES=1` (or `-y`).
- `MDMESH_DRY_RUN=1` checks the answers, prints what a run would use and ask, and exits. It needs no root or Docker,
  and changes nothing. With `./setup.sh --update`, it also looks up and checks the newest release (network). It
  fetches and checks out nothing.

The answers file chooses what gets installed and may hold the tunnel token. It must belong to you (or root) with mode
600, or the installer refuses to read it. Under `sudo`, `chown root` it.

[`install/options.json`](install/options.json) lists each answer's variable, rule, default and question. The install
guide on the website reads it from the release, and CI checks it against the installers.

### Install with no questions

For a quick start on your own domain with no questions, set these, then run the
[checked install](#run-the-checked-install):

```bash
export MDMESH_MODE=domain MDMESH_HOST=mdm.example.com MDMESH_ACME_EMAIL=ops@example.com MDMESH_NONINTERACTIVE=1
```

The checked install passes them on to `quickstart.sh`. It also sets `MDMESH_VERSION` to the release it checked, which
wins over one in an answers file.

With Cloudflare Tunnel, keep the token out of `export` and the command line. Shell history and other users, through
the process list, can see it there. Put the token in a private answers file with an editor:

```bash
touch answers.env && chmod 600 answers.env
nano answers.env    # MDMESH_MODE=tunnel, MDMESH_HOST=mdm.example.com and MDMESH_TUNNEL_TOKEN=<your token>, one per line
export MDMESH_ANSWERS="$PWD/answers.env" MDMESH_NONINTERACTIVE=1
```

Then run the [checked install](#run-the-checked-install). To see what it would do first, add `MDMESH_DRY_RUN=1` to
the exports. Delete the answers file once the install is done.

The installer never prints the token, not even with `bash -x`. No program it starts sees the token in its arguments or
environment. `./setup.sh --update` hands it only to the release's setup.sh it runs next, which takes it out at once.
The native installer never gets it.

For a native install from a clone:

```bash
sudo MDMESH_ASSUME_YES=1 MDMESH_BASE_URL=https://mdm.example.com ./setup.sh --update --native
```

## First login and enrolling devices

Sign in as **admin** with the temporary password the installer printed, then set your own.

To enroll devices, open the console at your `BASE_URL` and generate the QR on the **Enroll** page. The QR holds:

- the address the console is open at;
- the APK location;
- an enrollment token.

The page warns when that address is localhost, `http://`, a local address or not `BASE_URL`. Devices keep the address
until a factory reset.

An enrollment token is single-use and valid for 24 hours by default. To set up a batch, a token can cover up to 100
devices and 30 days. The API allows up to 1000 devices. **Stop all codes** on the same page ends every code that still
works.

One prebuilt agent APK works for every deployment. The server URL travels in the enrollment QR
(`com.mdmesh.SERVER_URL`), not in the APK.

The updater serves the agent of the release the server runs at `/files/agent.apk`. The updater verifies it against
that release's signed manifest. A server whose release isn't published, such as a development build, gets the latest
release's agent. So does a server whose release has no agent in its manifest. If no agent is served, the Enroll page
says so on Docker installs. A native install can host an agent at `/files/agent.apk` by hand.

## Updates, recovery and logs

- Updates and version notes: [docs/UPGRADING.md](docs/UPGRADING.md).
- Recovery (the `/recovery` page, rollback, restoring by hand):
  [docs/UPGRADING.md, Recovery and rollback](docs/UPGRADING.md#recovery-and-rollback).
- Server logs and a temporary DEBUG log: [docs/OPERATIONS.md, Server logs](docs/OPERATIONS.md#server-logs).
- Settings: [configuration reference](docs/OPERATIONS.md#configuration-reference).
- Console accounts and roles: [docs/USER_MANAGEMENT.md](docs/USER_MANAGEMENT.md).
- Device configurations and kiosk mode: [docs/CONFIGURATIONS.md](docs/CONFIGURATIONS.md) and
  [docs/KIOSK.md](docs/KIOSK.md).
- [Health checks](docs/OPERATIONS.md#health-checks), [backups](docs/OPERATIONS.md#backups-and-restore),
  [moving to a new BASE_URL](docs/OPERATIONS.md#moving-to-a-new-base_url),
  [uninstalling](docs/OPERATIONS.md#uninstalling) and [security](docs/OPERATIONS.md#security-notes).
