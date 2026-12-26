# Server security

<sub>[← README](../README.md) · [Install](INSTALL.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · **Server security**</sub>

How an MDMesh server limits sign-ins, checks what it installs, and keeps its keys. If you can't sign in during an
attack, start at [During an attack](#during-an-attack). To report a vulnerability, see the [security
policy](../SECURITY.md).

**On this page:** [Sign-in limits](#sign-in-limits) · [Enrollment under load](#enrollment-under-load) · [Agent APK trust
chain](#agent-apk-trust-chain) · [Security notes](#security-notes)

## Sign-in limits

Failed sign-ins are limited per browser, per address and per account. Someone failing sign-ins for your account
locks out only browsers and addresses new to it: your browser, your office or home, and the host your API client runs
on keep signing in.

While an account is over its limit, new browsers on new addresses are refused for it, even with the right password. A
refused attempt isn't checked, and every limit's refusal looks the same:

| Where | What it shows |
|---|---|
| The console | "Too many failed sign-ins" |
| `/rest/public/jwt/login` | `429` with `Retry-After: 900`, the 15-minute window: try again then |
| `/rest/private/users`, `/rest/private/customers` | HTTP `200` with `{"status":"ERROR","message":"error.auth.too.many.attempts"}` and no `Retry-After`: a script has to read `message` |

### During an attack

- Sign in from a browser or an address you signed in from before. Each limit lifts by itself as failures age out of
  its window: a new browser on a new address waits until the attack has paused for 15 minutes.
- A restart clears every limit at once (`docker compose restart server`; native: `systemctl restart mdmesh-server`).
  It also forgets the known addresses, which become known again at their next sign-in. Known-browser cookies stay
  valid.
- API clients: keep the `MDMESH_SIGNIN` cookie from a sign-in and send it with the next one (for example
  `curl -c jar -b jar`), or sign in from the same host each time.

Every attempt, refused or not, first looks the login up in the database. The limit doesn't shield the database from a
flood of requests; a rate limit at your proxy does.

### What is limited

The limits cover all of these, counted together:

- the console (`/rest/public/auth/login`);
- API clients (`/rest/public/jwt/login`);
- the current-password check of account changes: creating or deleting an account or customer, changing another
  account's password or e-mail (`/rest/private/users`, including `/users/details` and `/users/superadmin/password`,
  and `/rest/private/customers`), and changing your own password or e-mail.

A wrong `oldPassword` is a failed sign-in for the caller's own account, not for the account being changed. A script
should stop at the first `error.password.wrong` rather than retry.

Each attempt is counted under the first of these that applies:

| Counted as | When | Limit |
|---|---|---|
| Known browser | It sends back the `MDMESH_SIGNIN` cookie ([The key that signs the cookies](#the-key-that-signs-the-cookies)) | 10 failures in 15 minutes, for that browser |
| Known address | It completed a sign-in to the account in the last 30 days (up to 16 per account) | 10 failures in 15 minutes, for that account, on top of the account's limit |
| Anything else | Every other attempt | Per address: 10 failures in 15 minutes, and 50 in 6 hours, across all accounts. Per account: 20 failures in 15 minutes, from all addresses together |

<details>
<summary>The finer rules</summary>

A known address's failures don't count toward the account's limit; they come on top of it. So someone at an address
you signed in from (a shared office NAT, say) gets 10 guesses per 15 minutes in addition to the account's 20: at most
20 + 10 per known address, 180 with all 16.

A sign-in that names no account is limited the same way as one that does, so a refusal doesn't tell whether the
account exists.

The cookie goes only to `/rest/public`, so the current-password checks on `/rest/private` never count as a known
browser: they count under a known address, or else as anything else. A session signed in as another account is refused
these changes outright (`error.password.impersonated`), and nothing is counted.

An IPv6 address counts by its /56, so a household or a small site is one address and shares its limit. The limits are
held in memory, at most 20,000 addresses, accounts, browsers and known addresses each.

A flood of new addresses past that shares one coarse limit instead of being let through, so during such a flood new
addresses can be refused more often, never less. Known browsers and known addresses aren't affected. Logins that name
no account share 4,096 counters, so a flood of made-up names can't fill memory or lock out a real account.

</details>

### The key that signs the cookies

Every completed sign-in, console or API, sets a cookie that names the account: `MDMESH_SIGNIN`, HttpOnly,
SameSite=Strict, sent only to `/rest/public`, for 30 days, and Secure when `BASE_URL` is https.

The cookies are signed with a key derived from the API signing key (`jwt.secretkey`, see
[API signing key](#api-signing-key-jwt)) with HMAC and a fixed label. They stay valid across restarts and upgrades.

Changing the API signing key (a new `SERVER_JWT_SECRET`, `docker compose down -v`, or a new `jwt.secretkey`) makes
every cookie invalid, as it signs out every API client. A server with no `jwt.secretkey` of at least 32 characters (a
dev setup from source) uses a key of its own process, logs a warning, and forgets every browser when it restarts.

### The client address

The address is the one your proxy reports in `X-Forwarded-For` (its last entry), never `CF-Connecting-IP`.

**On Docker**, that is Caddy's view of the client, in every hosting mode.

**On a native install**, the server believes the header only from a proxy on loopback (the same host, not in a
container), or one whose address you list in `proxy.addresses`. Any other client is limited by its own address,
whatever it sends: on a LAN-only install with no proxy, each browser on the LAN counts on its own.

To list a proxy, run the installer with `PROXY_ADDRESSES=192.168.1.2` (comma-separated for several). Or edit
`<Parameter name="proxy.addresses" value="192.168.1.2"/>` in `ROOT.xml` and restart the server. Installer re-runs keep
it. Write each address as Tomcat reports it: an IPv4 address as usual, an IPv6 one in full, uncompressed form
(`2001:db8:0:0:0:0:0:2`); no ranges.

Two setups make every client look alike. The server logs a warning the first time it sees each one:

**A proxy that isn't listed** in `proxy.addresses`, on another host or in a container on this one. The server
takes the proxy for a single client, so every client behind it shares the proxy's address limit, and 10 failed sign-ins
from anyone refuse every new browser for 15 minutes (longer once there have been 50 in 6 hours). Browsers and addresses that signed in before keep signing in.

The log names each such peer: `A sign-in from <proxy> carried X-Forwarded-For, but <proxy> is not a trusted proxy`. Add
that address to `proxy.addresses` and restart the server. The server doesn't guess that a private peer sending the
header is a proxy: any LAN client can send one, and it would then pick its own address.

**A proxy that sends no `X-Forwarded-For`.** The server can't tell the clients behind it apart and limits by account
only. Set the header as in [Device public address](PROXY.md#set-the-headers-at-your-proxy).

#### A CDN or another proxy in front of Docker's Caddy

This covers Cloudflare's proxy in own-domain mode, or a load balancer. Caddy believes `X-Forwarded-For` only from the
addresses in `TRUSTED_PROXIES`, by default none. Without them, Caddy reports the CDN as the client, and every client
shares one address.

The Cloudflare tunnel mode needs none of this: Caddy reads cloudflared's `CF-Connecting-IP` there. Behind your own
proxy, `TRUSTED_PROXIES` names your proxy instead, and a CDN in front of it is your proxy's to read: see the notes in
[Put MDMesh behind your own proxy](PROXY.md#put-mdmesh-behind-your-own-proxy).

An install set up before v0.3.9 may need a line in its compose file first ([Older
installs](OPERATIONS.md#older-installs)). Add the CDN's ranges, space-separated, to `.env` in the install directory,
then run `docker compose up -d caddy`:

```bash
TRUSTED_PROXIES="173.245.48.0/20 103.21.244.0/22 2400:cb00::/32"
```

That line is an example: for Cloudflare, list every range on <https://www.cloudflare.com/ips/>, and update the list
when Cloudflare changes it.

#### IPv6 clients of a Docker own-domain install

Docker's networks are IPv4-only by default. A client that connects to the host over IPv6 then reaches Caddy through
Docker's port proxy, from the network's gateway address (such as `172.18.0.1`). Caddy and the server see every IPv6
client as that one address, and all of them share one address limit. Nothing logs this.

If your domain has an AAAA record, either turn on IPv6 for the stack's network (Docker's
[IPv6 guide](https://docs.docker.com/engine/daemon/ipv6/)), or remove the AAAA record so clients use IPv4. The
Cloudflare tunnel mode is not affected.

## Enrollment under load

Each enrollment is one database transaction. It waits for its code's lock (and, on an install with several customers
and a device limit, the customer's), at most 15 s. Meanwhile it holds one of the server's 30 database connections.

A burst on one code, such as a batch of devices switched on together, runs one enrollment at a time. Past 8 at once
per code, the server answers the rest "try again" at once, and the agents retry with backoff.

That limit is per server instance: with several behind a load balancer, each allows 8 per code. Nothing is kept from
an enrollment that had to retry.

### Enrollment key

An agent that enrolls with an attempt id (MDMesh agent 0.5.0 and later) gets a device secret derived from that attempt
with a key only the server has. Deriving it this way gives every retry of one enrollment the same secret, so a late
duplicate of a request can't lock a device out.

The key is 32 random bytes the server makes the first time a device enrolls. It is kept in the database (table
`agentEnrollmentKey`, one row) and in its backups, and in no setting, file, log or API answer.

### Rotate the enrollment key

Delete the row in the `agentEnrollmentKey` table and restart the server. Devices already enrolled keep working. A
device still inside its 24 h retry window gets a secret derived with the new key on its next retry, or recovers it on a
refused check-in.

## How an install is checked

Before using anything from the release, the quick start checks its `manifest.json` against the release signing key
(minisign format, checked with `openssl` 3.0+, or with `minisign` when that is installed).

The signed manifest holds the image digests and the SHA-256 of the compose files, the seed and `install/lib/db.sh`,
which come from the release's tag. A file that doesn't match stops the install.

The trust root is `quickstart.sh` itself, which carries a copy of `release/minisign.pub`. How you ran it decides what
you trust:

| How you ran it | How the script was checked |
|---|---|
| [The checked install](INSTALL.md#check-the-script-before-it-runs) | Against the signed manifest, before it ran |
| The one-line command | Taken on trust, as the release asset |
| The block that runs it from the release's tag | Taken on trust, from that tag |

The checked install downloads `quickstart.sh` and the signed manifest from the latest release. It checks the manifest's
signature with `minisign` against the release key (the key line of `release/minisign.pub`), then that the manifest is
that release's and that it holds `quickstart.sh`'s SHA-256. Only then does it run the script, with `MDMESH_VERSION` set
to that release.

A fork with its own signing key sets `MDMESH_RELEASE_PUBKEY` to the key line of its `release/minisign.pub`.

## Agent APK trust chain

`setup.sh` and the native installer trust a release's agent APK only after three checks pass:

1. Its `manifest.json` verifies with `minisign` against `release/minisign.pub`.
2. The manifest names that same release.
3. The APK matches the manifest's SHA-256.

Then they put the APK's checksum in the enrollment QR. The native installer also hosts the APK at `/files/agent.apk`.
It fetches the checkout's own release, or the latest when that isn't published; the updater does the same and keeps
serving it.

### The agent the server hands out

One prebuilt agent APK works for every deployment. The server URL travels in the enrollment QR
(`com.mdmesh.SERVER_URL`), not in the APK.

The updater serves the agent of the release the server runs at `/files/agent.apk`, verified against that release's
signed manifest. A server whose release isn't published, such as a development build, or has no agent in its manifest,
gets the latest release's. If none is served, the Enroll page says so on Docker installs (a native install can host one
there by hand).

### When a check fails

If a check fails, or `minisign` is missing, the install still completes and prints the reason. For `setup.sh`, a
missing `python3` or `curl` has the same effect. Re-run once the check passes.

Until then, the QR keeps the agent an earlier run verified, since the supervisor keeps serving it. setup.sh takes its
checksum from `.env`, and the native installer from the supervisor's kept signed manifest (from 0.6.0 on, checked again
with `minisign`).

With nothing to keep, the console keeps its debug enrollment defaults: the debug agent's package
(`com.mdmesh.agent.debug`) and its signing checksum. Phones then can't enroll with the release agent from that QR.

When setup.sh runs as root on Debian/Ubuntu, it installs `minisign` itself; otherwise it uses the copy inside the
supervisor image.

## Security notes

| Area | What MDMesh does |
|---|---|
| Secrets | Each install generates its own secrets. `.env` is mode 600. |
| Legacy and push | The legacy launcher endpoints are off by default (404). MQTT push is off; agents are woken over a WebSocket. |
| Passwords | Setting a password ends that account's other sessions and API tokens. Password reset links work once, for 24 hours. |
| Sessions | The console session cookie is `SameSite=Lax`, and `Secure` when `BASE_URL` is https. |
| Sign-ins | Failed sign-ins are limited per address and per account ([Sign-in limits](#sign-in-limits)). |
| Headers | Responses carry no-framing, `nosniff`, `Referrer-Policy` and, on https, HSTS headers. A request path with a `;` or an encoded separator or dot is refused (400). |

### Transport

Traffic uses TLS: on Docker through Cloudflare, Caddy or your own proxy, on native through your own proxy. Docker
never publishes the database and server ports.

Behind your own proxy, the hop from it to MDMesh's edge is plain HTTP unless `MDMESH_ORIGIN_TLS=1`
([Put MDMesh behind your own proxy](PROXY.md#put-mdmesh-behind-your-own-proxy)).

Give devices an `https://` server address. With a plain `http://` one, the agent can't reach the server on Android 9
and later, and on Android 7.0 to 8.1 its traffic goes unencrypted.

### First sign-in

The admin must set a new password at first sign-in. A database the server created without an installer run has an
admin no password works for (since 0.6.5), until an installer (or `scripts/dev-seed.sh`) sets one.

### The updater

The supervisor mounts the Docker socket, so it is trusted. It acts only on minisign-verified manifests, and runs only
the images they pin by digest.

It checks for updates, applies them and switches automatic updates only for the session of an admin who may update: a
super-admin, or the org admin of a single-customer install. Roll back also takes the recovery token. The status shows
its details only to signed-in users or with the token.

Apply and rollback only recreate `server` and `caddy`.

### Enrollment codes

Enrollment codes are stored hashed. A code for a batch enrolls devices for anyone who has it until it expires or its
devices are used up.

If one is shared further than meant, use **Stop all codes** on the Enroll page (or
`POST /rest/private/agent/v1/token/revoke-all`). Every code of the customer that still works stops, and enrolled
devices stay enrolled.

The server log names the token that enrolled each device, and logs each refused enrollment with its reason: unknown,
expired, used up or stopped code, never the code itself. The audit log records making and stopping codes.

### Native installs

- Tomcat and the supervisor run as the unprivileged `mdmesh` user, which can read `GITHUB_TOKEN`
  ([use a read-only one](SETTINGS.md#github-token)).
- The installer and uninstaller use the `postgres` superuser only to create, alter or drop the role and database.
  All other database work runs as the `mdmesh` role. Your shell's `PGHOST` and similar variables are ignored.
- The installer stops if the `mdmesh` user has crontab or `at` jobs. Inspect them (`crontab -l -u mdmesh`, `atq`),
  remove them (`crontab -r -u mdmesh`, `atrm <id>`), then re-run.

### API signing key (JWT)

This key signs tokens for REST API clients (`/rest/public/jwt/login`); the console uses a session cookie. The key is
generated once and kept, so tokens survive restarts and upgrades. Changing it also makes every browser and API client
new to the [sign-in limits](#the-key-that-signs-the-cookies).

| Install | Where the key is kept |
|---|---|
| Docker | The server's data volume, `/opt/mdmesh/jwt.secret`, so `docker compose down -v` deletes it and API clients have to sign in again. To pin a key, set `SERVER_JWT_SECRET=<output of openssl rand -hex 64>` in `.env`; it takes priority over the file. A quick start set up before v0.3.2 needs a line in its compose file first ([Older installs](OPERATIONS.md#older-installs)). |
| Native | `jwt.secretkey` in `ROOT.xml`, kept across re-runs. |

The key must be hex, a multiple of 4 characters, and at least 128 long. The Docker server refuses to start with any
other `SERVER_JWT_SECRET`, and the native installer replaces an invalid `jwt.secretkey`.
