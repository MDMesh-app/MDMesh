# Your own proxy and edge rules

<sub>[← README](../README.md) · [Install](INSTALL.md) · [Updating](UPDATING.md) · [Operations](OPERATIONS.md) · **Your own proxy and edge rules**</sub>

For a server whose HTTPS is done by a proxy you run, and for adding rules of your own to MDMesh's edge (Caddy). To
install MDMesh, start at [Install MDMesh](INSTALL.md) and choose **3 Behind your own proxy**: this page has the answers
to its questions. To move an install that already runs, see [Changing the hosting mode](#changing-the-hosting-mode).

A native install has no edge and always runs behind your own proxy: see
[Put a TLS proxy in front](#put-a-tls-proxy-in-front-of-a-native-install) and
[Set the headers at your proxy](#set-the-headers-at-your-proxy).

**On this page:** [Put MDMesh behind your own proxy](#put-mdmesh-behind-your-own-proxy) · [Put a TLS proxy in front
of a native install](#put-a-tls-proxy-in-front-of-a-native-install) · [Changing the hosting
mode](#changing-the-hosting-mode) · [Your own edge rules](#your-own-edge-rules) · [Device public
address](#device-public-address)

## Put MDMesh behind your own proxy

For a machine where nginx, Apache, Caddy or Traefik already does HTTPS for other sites. Your proxy keeps ports 80/443
and its certificate, and forwards one hostname to MDMesh.

MDMesh's edge gets no certificate of its own and listens on one address, `127.0.0.1:8080` by default. This mode asks
three questions. The first is the hostname your proxy serves, e.g. `mdm.example.com`
(`BASE_URL=https://mdm.example.com`).

### Where MDMesh listens

`MDMESH_BIND`, default `127.0.0.1:8080`. Keep the default for a proxy on this machine.

For a proxy on another machine, give the address of this one on the network the proxy reaches it by, e.g.
`10.0.0.5:8080` (a private interface, not `0.0.0.0`, which also listens on a public one), and keep that port off the
internet.

A firewall rule must go in Docker's `DOCKER-USER` chain: Docker publishes ports past ufw, firewalld and your own
`INPUT` rules. For example, with eth0 the public interface:
`iptables -I DOCKER-USER -i eth0 -p tcp -m conntrack --ctorigdstport 8080 ! -s <your proxy's IP> -j DROP`, with
your `MDMESH_BIND` port in place of 8080, and the same with `ip6tables` for an IPv6 `MDMESH_BIND`
([Docker and iptables](https://docs.docker.com/engine/network/packet-filtering-firewalls/)).

With Docker's nftables firewall backend there is no `DOCKER-USER` chain: filter in your own nftables table, and check
from another machine that only your proxy reaches the port.

### Your proxy's address, as MDMesh sees it

`TRUSTED_PROXIES`, default `host`. MDMesh believes `X-Forwarded-For` (the client's address, for sign-in limits, the
audit log and a device's public IP) and `X-Forwarded-Proto` from these addresses only. Anyone else's
`X-Forwarded-For` and `X-Forwarded-Proto` are ignored.

| Your proxy | Value |
|---|---|
| On this machine | `host`: Docker delivers its connections from the stack network's gateway, which `host` stands for. |
| Elsewhere | Its IP address (or a range, no wider than an IPv4 /8 or IPv6 /16, holding your proxies and not your clients; IPv4 addresses as IPv4, not `::ffff:…`), several separated by spaces or commas. |

`host` is accepted only with a loopback `MDMESH_BIND` (`127.0.0.1` or `[::1]`). On any other address, other machines'
connections can arrive from that same gateway (Docker Desktop, rootless Docker, IPv6), so the installers and the edge
refuse it there.

`host` trusts every program on this machine, not only your proxy: anyone who can run commands here can reach the edge
from that gateway and name any client address (past the sign-in limits, and a `client_ip` rule of your own). Keep it
for a machine where only your proxy runs, or nobody else has a shell; otherwise list your proxy's own address.

### What setup writes

`.env` then holds `COMPOSE_FILE=docker-compose.yml:docker-compose.proxy.yml`, `MDMESH_BIND`, `TRUSTED_PROXIES` and
`MDMESH_ORIGIN_TLS`; the overlay publishes the edge on `MDMESH_BIND` and nothing else. Write `COMPOSE_FILE` and
`TRUSTED_PROXIES` out in full: the installers and the updater read them as written, not a `${VAR}` in them.

### Your proxy's configuration

Ready ones, each tested in front of MDMesh by `tests/proxy-e2e`:

| Proxy | File |
|---|---|
| nginx | [`docs/proxies/nginx.conf`](proxies/nginx.conf) |
| Apache httpd 2.4.47+ | [`docs/proxies/apache.conf`](proxies/apache.conf) |
| Caddy | [`docs/proxies/Caddyfile`](proxies/Caddyfile) |
| Traefik v3 | [`docs/proxies/traefik.yml`](proxies/traefik.yml) and [`traefik-dynamic.yml`](proxies/traefik-dynamic.yml) |

Replace `mdm.example.com` and the certificate paths. Whatever the proxy, it must:

- forward every path unchanged (no prefix stripped, nothing decoded), with the public `Host`;
- set `X-Forwarded-For` to the address it sees (overwriting, or appending a plain IP: MDMesh reads it from the right)
  and send `X-Forwarded-Proto`;
- pass WebSocket upgrades: the agent's wake socket at `/agent/ws/…` stays open while idle (the agent pings every 50
  seconds), so allow at least 60 seconds of quiet, an hour in the examples. If Sync now says a device on Always-on or
  charging isn't connected, the wake socket isn't getting through;
- accept request bodies of 500 MB (APK uploads in the console) and not time out a long upload.

### HTTPS between your proxy and MDMesh

For a proxy on another machine. Set `MDMESH_ORIGIN_TLS=1` in `.env` (or [answer it in
advance](SETTINGS.md#answering-the-questions-in-advance)), then `docker compose up -d caddy`.

MDMesh's edge then speaks HTTPS on `MDMESH_BIND`, with a certificate for your public hostname from its own CA (Caddy's
internal CA, kept in the `caddy_data` volume). Copy the CA's root certificate to your proxy and have it check MDMesh's
certificate against it:

```bash
docker compose cp caddy:/data/caddy/pki/authorities/local/root.crt ./mdmesh-origin-ca.crt
```

Each example has the lines for it, commented out (nginx: `proxy_ssl_name` and `proxy_ssl_trusted_certificate`). Your
proxy must send the public hostname as `Host`; a proxy that sends no TLS server name still gets the certificate.
Keep the `caddy_data` volume: a new one makes a new CA, which your proxy would have to trust again.

### Things to watch for

- On a Docker version before 28, a port published on `127.0.0.1` can be reached by other machines on the same local
  network ([moby#45610](https://github.com/moby/moby/issues/45610)); they could then name their own address. Update
  Docker, or drop such traffic in the firewall.
- With rootless Docker or Docker Desktop, every connection to `MDMESH_BIND` arrives from Docker's gateway, so MDMesh
  can't see a proxy on another machine by its address: it then believes no one's `X-Forwarded-For`, and every client
  counts as one address for the sign-in limits. The installers warn about it. Keep the proxy on the same machine and
  MDMesh on `127.0.0.1` there.
- The installers check that nothing listens on `MDMESH_BIND` before they write `.env`. If the edge still can't
  publish it, set another one in `.env` and run `docker compose up -d` (a quick start: run the quick start again, as
  it says; it finishes the install with the same `.env`).
- Behind a CDN or a load balancer in front of your proxy, have your proxy take the client's address from it first
  (nginx: `set_real_ip_from` and `real_ip_header`), so the address it forwards is the client's.
- Traefik with the Docker provider: run Traefik with `network_mode: host`, or point its file provider at
  `MDMESH_BIND`, as in the example.

## Put a TLS proxy in front of a native install

The native installer doesn't open ports 80/443, so put your own TLS proxy in front. Tomcat serves plain HTTP on its
port, on every network interface, and the installer leaves it that way because a proxy on another machine must reach it.

Let only your proxy reach the port: firewall it, or, with the proxy on the same machine, bind Tomcat to loopback
([how](#on-a-native-install)).

With the proxy on another machine, run the installer with `PROXY_ADDRESSES=<its address>` (comma-separated for several),
or every client behind it shares one sign-in limit ([details](SERVER_SECURITY.md#the-client-address)). The
installer doesn't ask for it, a re-run keeps the current list, and an answers file that sets it stops the installer.

Then [set the headers at your proxy](#set-the-headers-at-your-proxy).

## Changing the hosting mode

Updates, rollbacks and `setup.sh` re-runs keep the mode an install was set up with ([the three
modes](HOSTING.md)); `--proxy` or `MDMESH_MODE` on a re-run doesn't change it.

To move an install, edit `.env` in the install directory, when no update or rollback is running. The database, devices
and secrets stay as they are.

### Move to behind your own proxy

Docker, 0.6.0 or later: update to 0.6.0 first; the edge of an older release doesn't know the mode.

1. Have `docker-compose.proxy.yml` in the install directory. A clone has it. A quick start set up with 0.6.0 or later
   has it too.

   An older one fetches it from the release it runs (`CURRENT_VERSION` in `.env`), checked against that release's
   signed manifest. The supervisor does the work, with the `minisign` and release key it already has, so the host
   needs neither `minisign` nor OpenSSL 3; the file lands in the install directory only once it checks out. From the
   install directory:

   ```bash
   docker compose exec -T supervisor sh -euc '
     V=$(sed -n "s/^CURRENT_VERSION=//p" /project/.env); G=$(sed -n "s/^GITHUB_REPO=//p" /project/.env)
     G=${G:-MDMesh-app/MDMesh}; R=https://github.com/$G/releases/download/v$V; T=$(mktemp -d); trap "rm -rf $T" EXIT; cd "$T"
     curl -fsSL -o manifest.json "$R/manifest.json"; curl -fsSL -o manifest.json.minisig "$R/manifest.json.minisig"
     minisign -Vq -m manifest.json -p /app/minisign.pub
     grep -qF "\"version\": \"$V\"" manifest.json
     curl -fsSL -o proxy.yml "https://raw.githubusercontent.com/$G/v$V/docker-compose.proxy.yml"
     grep -qF "\"docker-compose.proxy.yml\": \"$(sha256sum proxy.yml | cut -d" " -f1)\"" manifest.json
     cat proxy.yml' > docker-compose.proxy.yml.new &&
     mv docker-compose.proxy.yml.new docker-compose.proxy.yml && echo "docker-compose.proxy.yml verified" ||
     { rm -f docker-compose.proxy.yml.new; echo "not verified: nothing changed" >&2; }
   ```

2. In `.env`, set (and leave `TUNNEL_TOKEN` and `ACME_EMAIL` as they are; this mode doesn't read them):

   ```bash
   COMPOSE_FILE=docker-compose.yml:docker-compose.proxy.yml
   COMPOSE_PROFILES=
   MDMESH_BIND=127.0.0.1:8080
   TRUSTED_PROXIES="host"
   MDMESH_ORIGIN_TLS=0
   ```

   `MDMESH_BIND` and `TRUSTED_PROXIES` as in [Put MDMesh behind your own proxy](#put-mdmesh-behind-your-own-proxy).
3. Leaving the tunnel: `docker compose --profile cloudflare rm -sf cloudflared`.
4. `docker compose up -d`. It recreates the edge (now on `MDMESH_BIND`, no longer on 80/443) and the supervisor
   (whose updates and rollbacks then use the new `COMPOSE_FILE`). From source, run `./setup.sh` instead; it reads the
   mode from `.env`.
5. Point your proxy at `MDMESH_BIND` ([ready configurations](#put-mdmesh-behind-your-own-proxy)).

### Move back from behind your own proxy

Back to your own domain: `COMPOSE_FILE=docker-compose.yml:docker-compose.domain.yml` and
`SITE_ADDRESS=<your hostname>`; to the tunnel: `COMPOSE_FILE=docker-compose.yml`, `COMPOSE_PROFILES=cloudflare`,
`SITE_ADDRESS=:80` and `TUNNEL_TOKEN`.

In both, set `TRUSTED_PROXIES=` (empty: devices reach the edge directly, so no peer is believed; `host` means nothing
outside the proxy mode, and the edge ignores it, saying so in `docker compose logs caddy`). `MDMESH_BIND` and
`MDMESH_ORIGIN_TLS` can stay; nothing else reads them. Then do step 4 of
[Move to behind your own proxy](#move-to-behind-your-own-proxy).

### Updates while behind your own proxy

A release before 0.6.0 doesn't know the proxy mode, so while an install runs behind your own proxy the updater (and
`./setup.sh --update`) refuses an update or a Roll back to one, saying so, and changes nothing.

Move the install back to its old mode first. The updater refuses one too while `TRUSTED_PROXIES` still says `host`:
set `TRUSTED_PROXIES=`.

## Your own edge rules

Add an IP allowlist for the console, an extra header or a redirect. The edge imports every `*.caddy` file in
`site.d/` in the install directory into its site, after MDMesh's own settings. Hidden ones (`.*.caddy`, such as an
editor's lock file or a rule you set aside as `.office.caddy`) are skipped.

`.env`'s `MDMESH_SITE_DIR` names the directory (an absolute path, so the updater mounts the same one). An install from
before 0.6.0 gets it at its first `./setup.sh` run (from source), or as in
[Version notes, v0.6.0](UPGRADING.md#v060) (quick start).

Updates and rollbacks never touch `site.d`, and the installers create it (with a short README). For example,
`site.d/office-only.caddy`:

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

`scripts/edge-check.sh` runs this example.

### The order rules run in

1. MDMesh's path checks: a request with a `;` or an encoded `/` in a server path is refused, also under a rule of
   yours.
2. Your files.
3. MDMesh's own routes.

The first `handle` that matches answers, so wrap a rule that answers requests in `handle`, as here. A directive outside
a `handle` applies to every request that gets that far: a bare `respond` would answer all of them.

### Which files are loaded

What anyone else could change is never loaded, since your rules reach every visitor:

- `site.d` must be a real directory (not a link), yours or root's, that nobody else may write. Otherwise the quick
  start stops, saying so (as for any path in its install directory), and `./setup.sh` leaves it unconnected, saying
  why, and connects it on a later run once it is.
- Each `*.caddy` file in it must be a regular file (not a link), owned by `site.d`'s owner or root, and writable by its
  owner only: `chmod 644`. The edge checks every file when it starts and leaves out any other, saying why in
  `docker compose logs caddy`; it starts without it (and without all of them if `site.d` itself is open to others).
  Under rootless Docker or userns-remap, a file of the host's root shows up as uid 65534 and is left out: make the
  files yours.
- Each file stands alone: it is pasted into MDMesh's site, inside its route, so it can't define a snippet
  (`(name) { … }`), and one with an `import` line is left out (the file it imports wouldn't be checked). Repeat a
  shared directive in each file, or put one that applies to every request in a file of its own.
- On Windows (WSL2, Docker Desktop), keep the install directory inside the Linux filesystem (`~/…`), not on a Windows
  drive (`/mnt/c/…`): files there show as writable by everyone, so every rule would be left out.

### Check and load a new rule

Check a new file, then restart the edge. The check runs at start: a `caddy reload` (which keeps the edge's settings)
reloads the files checked then, not a new one.

```bash
docker compose exec -e MDMESH_RAW_SITE_D=1 caddy caddy validate --config /etc/caddy/Caddyfile && docker compose restart caddy
```

`MDMESH_RAW_SITE_D=1` checks `site.d` as it is now, through the same per-file check as a start: it validates exactly
the files a restart would load. It fails, saying why, if a restart would leave any file out (hidden ones aside: they
are never rules), couldn't read `site.d`, or finds no `*.caddy` file at all (most likely `site.d` isn't mounted: see
`MDMESH_SITE_DIR` in [Your own edge rules](#your-own-edge-rules)).

So the restart after `&&` never runs without a rule you expect. The start itself still starts without such a file.

### When a rule breaks the edge

A rule that doesn't parse stops the edge, and with it the console and `/recovery`, until it is fixed.

The [check of a new rule](#check-and-load-a-new-rule) needs a running edge, so it can't run then: fix or remove the
file, and Docker's next restart of the edge loads it (`docker compose logs caddy` says why it stopped).

An update whose edge doesn't start with your rules (a rule the new Caddy refuses) is rolled back by itself, like one
whose server fails its health check; `docker compose logs caddy` says which rule.

## Device public address

A device page shows the public IP the device last checked in from. The server reads it from a header only when the
request comes from a loopback or private address, which it takes to be your proxy. From such a peer, the server takes,
in order:

1. `CF-Connecting-IP`, which Cloudflare sets.
2. Otherwise the **last** `X-Forwarded-For` entry, the one your proxy added. Earlier entries are whatever the device
   sent.
3. Otherwise the peer's own address.

A value that isn't an IP address is ignored. A request from any other address is recorded at that address.

### On Docker

Caddy sets these headers. It sends the server one `X-Forwarded-For` value, its own view of the client, and drops any
`CF-Connecting-IP` a device sends.

| Hosting mode | Where Caddy takes the client's address from |
|---|---|
| Cloudflare | cloudflared's `CF-Connecting-IP`. The mode publishes no ports, so devices reach Caddy only through the tunnel. |
| Own domain, and the dev stack | The connection itself: nothing a device sends is believed. |
| Behind your own proxy | `X-Forwarded-For`, read from the right, only when your proxy sent the request ([more](#behind-your-own-proxy)). |

Caddy knows the Cloudflare mode from `COMPOSE_PROFILES=cloudflare` in `.env`, which the installers write. On quick
starts from before v0.3.5, Caddy looks for the `cloudflared` container instead, unless you add a line
([Older installs](OPERATIONS.md#older-installs)).

#### Behind your own proxy

Your proxy is an address in `TRUSTED_PROXIES`, or `host` for one on the same machine. From anyone else, the request's
own address counts ([Put MDMesh behind your own proxy](#put-mdmesh-behind-your-own-proxy)).

### On a native install

Tomcat's port (`HTTP_PORT`, default `8080`) serves plain HTTP on every network interface. Keep it reachable only by
your proxy.

A device on a private network that reaches Tomcat's port directly is trusted like a proxy, so it can set its own
address.

Either firewall the port, or bind it to loopback. To bind it, in `/opt/mdmesh-tc/conf/server.xml`, add
`address="127.0.0.1"` to the HTTP connector, after `protocol="HTTP/1.1"`, then run `systemctl restart mdmesh-server`.
Installer re-runs keep it there.

### Set the headers at your proxy

Your proxy must set the headers itself and not pass on what the device sent:

| Header | What the proxy does |
|---|---|
| `X-Forwarded-For` | Overwrite it with the address the proxy sees; don't append to it ([why](#why-overwrite-the-headers)). |
| `CF-Connecting-IP` | Remove it, unless the proxy is cloudflared, or sits behind Cloudflare and accepts connections only from Cloudflare. Otherwise a client that bypasses Cloudflare can set it. |
| `X-Real-IP` | Overwrite it the same way ([why](#why-overwrite-the-headers)). |

Behind a load balancer, have nginx take the client's address from it first (`set_real_ip_from <balancer address>;`
and `real_ip_header X-Forwarded-For;`), so `$remote_addr` below is the client, not the balancer.

nginx:

```nginx
proxy_set_header X-Forwarded-For  $remote_addr;
proxy_set_header X-Real-IP        $remote_addr;
proxy_set_header CF-Connecting-IP "";
```

Caddy:

```caddyfile
reverse_proxy 127.0.0.1:8080 {
	header_up X-Forwarded-For {client_ip}
	header_up X-Real-IP {client_ip}
	header_up -CF-Connecting-IP
}
```

#### Why overwrite the headers

The server reads the last `X-Forwarded-For` entry, so a proxy that appends still gets the right address recorded.
Overwriting leaves a device nothing to set.

Inherited code reads `X-Real-IP` from a proxy on the same host (or one listed in `proxy.addresses`): the IP
allowlists `ui.allowed.address` and `device.allowed.address`, and the audit log. An allowlist blocks a request whose
`X-Real-IP` isn't an IP address.

When the proxy sends no `X-Real-IP`, the audit log takes the last `X-Forwarded-For` entry, as the sign-in limit does.
