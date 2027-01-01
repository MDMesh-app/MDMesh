# Operations

<sub>[← README](../README.md) · [Install](INSTALL.md) · [Updating](UPDATING.md) · **Operations** · [Structure](../STRUCTURE.md) · [Contributing](../CONTRIBUTING.md) · [Releasing](../RELEASING.md)</sub>

Running an MDMesh server day to day. To install it, see [Install MDMesh](INSTALL.md); to update it,
see [Updating](UPDATING.md); to restore a backup, [Backups and recovery](RECOVERY.md).

**On this page:** [Start and stop the stack](#start-and-stop-the-stack) · [The services of a native
install](#the-services-of-a-native-install) · [Server logs](#server-logs) · [Access log](#access-log) · [Health
checks](#health-checks) · [Moving to a new BASE_URL](#moving-to-a-new-base_url) · [Lost passwords](#lost-passwords) ·
[Removing a customer](#removing-a-customer) · [Uninstalling](#uninstalling) · [Older installs](#older-installs)

## Routine tasks

### Start and stop the stack

A Docker install runs `postgres`, `server` (Tomcat), `caddy` (the edge, serving the console), `supervisor` (updates and
the recovery page) and, in tunnel mode, `cloudflared`. Postgres and the server publish **no** host ports.

Run every `docker compose` command from the install directory, where `.env` lives: `./mdmesh` for a quick start, the
clone for a from-source install.

```bash
docker compose up -d
docker compose logs -f server
docker compose down
```

Each reads the mode from `.env`: `COMPOSE_FILE` and `COMPOSE_PROFILES`, as [each mode](HOSTING.md) shows them. Starting
the stack by hand, set them there too, not with `-f` or `--profile`: the supervisor gets them from `.env`, so an update
or rollback in the console would otherwise recreate the edge without its ports.

Re-runs of `./setup.sh` reuse `.env` and never re-seed a database that holds data.

> [!CAUTION]
> `./setup.sh --reset` regenerates `.env` and its secrets. It is only safe on an empty database, so run
> `docker compose down -v` first, which deletes all data.

### The services of a native install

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

### Server logs

The server logs to stdout at INFO.

| Install | Follow the log | Tomcat's own files (`catalina.<date>.log`, the access log) |
|---|---|---|
| Docker | `docker compose logs -f server` | `/usr/local/tomcat/logs` in the container |
| Native | `journalctl -u mdmesh-server -f` | `/opt/mdmesh-tc/logs` |

While the account `admin` (or `superadmin`, on a multi-customer install) still has the password `admin`, the server
logs a warning at every start.

The enrollment QR's key is part of its URL (`/rest/public/qr/<key>`), so the access logs of Tomcat and of a reverse
proxy record it. The key fetches the QR, Wi-Fi password included: keep those logs as private as the database. The
edge's own [access log](#access-log) replaces the key.

Docker keeps container logs without a size limit. To cap them, set this in `/etc/docker/daemon.json`, then recreate
the containers:

```json
"log-opts": {"max-size": "10m", "max-file": "5"}
```

#### Audit events

`AuditLogger` logs sign-ins, password changes and resets, account and role changes, signing in as another account,
edits, commands sent to devices, and agent rollouts started, promoted or stopped. The events are also stored in the
`plugin_audit_log` table. To read them on Docker:

```bash
docker compose logs server | grep AuditLogger
```

| Record | What is stored |
|---|---|
| A configuration or device change | Only the fields that hold no secret. |
| Bulk regroup, force sync, device app settings/notify, or device description | Request metadata only (method, URI and User-Agent); the request body is never read or stored. |
| Any other body | Everything, with passwords, tokens, PINs and signed-URL parameters masked. A body that can't be read as JSON, or is over 1 MB, is not stored. |
| A sign-in (`/rest/public/auth/login`, `/rest/public/jwt/login`) | At most its first 8 KB, masked, then "(truncated)". Its login is cut to 100 characters. |
| An action while signed in as another account | Also the admin who signed in (`impersonatedBy`, in the table and the audit API). |

To users with the settings permission, a device's command history names the admin who signed in and the account they
signed in as (Support, for an admin of another customer). The audit log names the account acted as.

#### Temporary DEBUG log

Write a log4j 1.2 XML config, `log4j-debug.xml`, then point the JVM at it.

Undo it afterwards: DEBUG logs every SQL statement.

On **Docker** (a quick start set up before v0.3.2 needs a line in its compose file first
([Older installs](#older-installs))):

1. Copy it into the container: `docker compose cp log4j-debug.xml server:/opt/mdmesh/`
2. Add `SERVER_JAVA_OPTS=-Dlog4j.configuration=file:///opt/mdmesh/log4j-debug.xml` to `.env`. If the value holds
   several flags, quote it: `SERVER_JAVA_OPTS="-Xmx1g -Dlog4j.configuration=file:///opt/mdmesh/log4j-debug.xml"`.
3. `docker compose up -d server`

On a **native** install:

1. Put it at `/opt/mdmesh/log4j-debug.xml`, readable by the `mdmesh` user.
2. Run `systemctl edit mdmesh-server`, and under `[Service]` add
   `Environment=JAVA_OPTS=-Dlog4j.configuration=file:///opt/mdmesh/log4j-debug.xml`.
3. `systemctl restart mdmesh-server`

### Access log

On Docker installs, the edge can log every request it answers; a native install has no edge. The log holds the time, the
client's address (as the edge believes it, [The client address](SERVER_SECURITY.md#the-client-address)), the method and
URL, the status, the size, how long it took and the user agent.

The access log also holds requests the server's logs never see: those the edge answers itself, such as a request
[your own edge rules](PROXY.md#your-own-edge-rules) refuse, and those for the recovery page and updates.

#### Turn the access log on

The access log is off by default. A quick start set up before 0.7.0 needs two lines in its compose file first
([Older installs](#older-installs)).

To turn the log on, set this in `.env` and run `docker compose up -d` (`EDGE_ACCESS_LOG_DAYS` is optional):

```bash
EDGE_ACCESS_LOG=1
EDGE_ACCESS_LOG_DAYS=30    # days to keep, 1 to 3650 (default 30)
```

When the log is on, the edge says so in `docker compose logs caddy` at each start
(`MDMesh edge: access log on: …`). With a value in `.env` the edge doesn't take, or a file it can't open, the edge
starts without the log and says why there.

Turning the log off (`EDGE_ACCESS_LOG=0`, then `docker compose up -d`) keeps what it wrote.

The log still records who asked for what. Keep it as private as the database, and no longer than your retention rules
allow.

`EDGE_ACCESS_LOG_DAYS` limits how long the log is kept and how many files it has, not how much disk space they take
under heavy traffic. The files share the volume with the edge's certificates and CA: watch the free space on Docker's
disk.

#### Read or delete the access log

| To | Run |
|---|---|
| Read it | `docker compose exec caddy cat /data/access-log/access.log` |
| List the earlier files | `docker compose exec caddy ls /data/access-log` |
| Read an earlier file | `docker compose exec caddy zcat /data/access-log/<file>` |
| Delete it, after turning the log off | `docker compose exec caddy rm -rf /data/access-log` |

<details>
<summary>Where the log is kept, and how much</summary>

The log is in `/data/access-log/` in the edge's `caddy_data` volume, so an update, which recreates the edge, keeps
it. `access.log` holds one JSON line per request. A new file starts at 00:00 UTC, and at 100 MB.

Earlier ones are gzipped and deleted after `EDGE_ACCESS_LOG_DAYS`, and at most 24 × `EDGE_ACCESS_LOG_DAYS` files are
kept in all, so a flood of requests shortens what is kept.

</details>

<details>
<summary>What the log leaves out</summary>

The log leaves out every header but the user agent: no cookie, `Authorization` or `Referer`.

Secrets in a URL are replaced with `REDACTED`: the QR key (`/rest/public/qr/<key>`), the password-reset token and
login (`/rest/public/passwordReset/…`), and the value of a query parameter named like a secret. Those are `sig`,
`key`, `code`, `X-Amz-…`, `X-Goog-…`, or one with any name the audit log masks in it, such as `token`, `secret`,
`password`, `pin`, `apikey`, `credential` or `sessionid`, or a parameter with an encoded name.

A path that isn't written plainly, which the server may still read as one of those, is cut at that segment. That
covers an encoded letter, digit, dot, slash or other ASCII sign, a `;`, `//`, or a `.` or `..` segment:
`/rest/public/%71r/…` is logged as `/rest/public/REDACTED`. An encoded space or non-ASCII letter stays readable.

A request line in absolute form (`GET http://host/… HTTP/1.1`, which only a forward proxy gets from a real client)
is logged as `http://host/REDACTED`, without any `user:password@`.

</details>

### Health checks

Docker installs have two unauthenticated probes for uptime monitors. Each answers `200 ok`, or `503` with a reason.
A trailing slash works too.

| Probe | `503` means |
|-------|-------------|
| `https://<host>/healthz` | `server unavailable`: the API server is stopped, starting, or erroring. This includes the minute or so an update takes. |
| `https://<host>/healthz/supervisor` | `supervisor unavailable`: devices and the console still work, but updates, `/recovery` and the `/files/agent.apk` mirror don't. |

No answer means the edge is down. `docker compose ps` shows whether `postgres` and `server` are healthy. A quick start
set up before 0.7.0 shows no health for `server`, as updates leave its compose file alone. Docker doesn't restart a
container because it is unhealthy.

Native installs answer `404` on both paths, and one from before v0.3.2 answers with the console
([Older installs](#older-installs)). Point the monitor at `https://<host>/rest/public/name`. On the host, check
`curl -fsS 127.0.0.1:9000/healthz` or `systemctl is-active mdmesh-supervisor`.

### When the server doesn't start

At a start the server waits up to a minute for the database, then migrates it. If that fails, it logs a line with
`FATAL` and the cause, and exits about 15 seconds later. Docker or systemd starts it again, so a server that restarts
over and over has its reason in the [log](#server-logs).

A server that was killed in the middle of a migration leaves a lock in the table `databasechangeloglock`. The next
start clears it and logs `Clearing the database migration lock`. To do that by hand, for example before going back to a
release older than 0.7.0, which waits for the lock and then fails:

1. Stop the server: `docker compose stop server`, or `systemctl stop mdmesh-server` on a native install.
2. Look at the lock. On a native install, run the SQL of this step and the next with `sudo -u postgres psql mdmesh`.

   ```bash
   docker compose exec -T postgres psql -U mdmesh -d mdmesh -c "SELECT locked, lockgranted, lockedby FROM databasechangeloglock"
   docker compose exec -T postgres psql -U mdmesh -d mdmesh -c "SELECT pid, state, query_start, left(query, 80) AS query FROM pg_stat_activity WHERE datname = 'mdmesh' AND pid <> pg_backend_pid()"
   ```

   The second command must list no connection of a server: one there may still be finishing a migration, so wait until
   it is gone.
3. If `locked` is `t`, clear it:

   ```bash
   docker compose exec -T postgres psql -U mdmesh -d mdmesh -c "UPDATE databasechangeloglock SET locked = false, lockgranted = NULL, lockedby = NULL"
   ```

4. Start the server: `docker compose start server`, or `systemctl start mdmesh-server`.

### Moving to a new BASE_URL

Enrolled devices keep polling the old URL until you factory-reset or re-provision them. Keep the old address
reachable, or point its DNS at the new host.

Library APKs keep the address they were uploaded under, and agents from v0.3.2 on download from exactly that
address. After a move, re-upload them.

With `AGENT_ADDRESSES` set, keep at most 2 addresses in it besides the new `BASE_URL`, or the server won't start. A
native re-run keeps the old list unless you pass a new one, and checks it before it stops the running server.

### Lost passwords

The console has no password recovery. An account administrator can set a new password for another account in
**Settings → Users & roles**, and only a super-admin can for a super-admin ([details](USER_MANAGEMENT.md)).

### Removing a customer

A single-customer install has no super-admin, so the console can't delete a customer. To remove one, such as one the
self-signup API made before 0.3.8 ([Customers you didn't create](UPGRADING_OLDER.md#customers-you-didnt-create)), follow
these steps once per customer.

The SQL deletes the customer with its users, devices, configurations, applications, groups, uploaded-file records,
settings and plugin data, and the agent data of its devices. It keeps the customer's rows in `plugin_audit_log`, a
record of what the account did that nothing else reads.

The SQL runs in one transaction, so if any statement fails, nothing changes. It refuses customer 1.

1. Dump the database ([Backups and restore](RECOVERY.md#backups-and-restore)). Then, in the install directory (Docker)
   or as root (native), set up the `psql` command, which runs as the `mdmesh` role:

   ```bash
   PSQL=(docker compose exec -T postgres psql -X -U mdmesh -d mdmesh)              # Docker
   export PGPASSWORD="$(setpriv --reuid=mdmesh --regid=mdmesh --init-groups \
     sed -n 's/.*name="JDBC.password" value="\([^"]*\)".*/\1/p' \
     /opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml | head -n1)"                  # native: these two lines
   PSQL=(psql -h 127.0.0.1 -p 5432 -U mdmesh -d mdmesh -X)
   ```

2. Find the customer's `id`:

   ```bash
   "${PSQL[@]}" -c "SELECT c.id, c.name, c.email, to_timestamp(c.registrationTime / 1000) AS created,
     to_timestamp(c.lastLoginTime / 1000) AS last_sign_in,
     (SELECT string_agg(u.login, ', ') FROM users u WHERE u.customerId = c.id) AS logins,
     (SELECT count(*) FROM devices d WHERE d.customerId = c.id) AS devices
     FROM customers c WHERE c.id > 1 ORDER BY c.id"
   ```

   To see what the account did (here customer 5):
   `"${PSQL[@]}" -c "SELECT to_timestamp(createTime / 1000), login, action, ipAddress FROM plugin_audit_log WHERE customerId = 5 ORDER BY createTime"`.
3. Save this as `remove-customer.sql`:

   ```sql
   SELECT count(*) = 1 AS found FROM customers WHERE id = :cid AND id > 1 AND NOT master \gset
   \if :found
   SELECT filesDir AS files_dir FROM customers WHERE id = :cid
     AND filesDir ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$';
   CREATE TEMP TABLE gone ON COMMIT DROP AS SELECT number FROM devices WHERE customerId = :cid;
   DELETE FROM agentCommand WHERE deviceNumber IN (SELECT number FROM gone);
   DELETE FROM device_state WHERE deviceNumber IN (SELECT number FROM gone);
   DELETE FROM device_event WHERE deviceNumber IN (SELECT number FROM gone);
   DELETE FROM device_location WHERE deviceNumber IN (SELECT number FROM gone);
   DELETE FROM agentRolloutCanary WHERE rolloutId IN (SELECT id FROM agentRollout WHERE customerId = :cid);
   DELETE FROM agentRollout WHERE customerId = :cid;
   DELETE FROM agentEnrollmentToken WHERE customerId = :cid;
   DELETE FROM configurations WHERE customerId = :cid;
   DELETE FROM customers WHERE id = :cid AND id > 1 AND NOT master;
   \else
   \echo 'No customer with that id above 1: nothing changed.'
   \endif
   ```

4. Stop the server (`docker compose stop server`, or `systemctl stop mdmesh-server`), then run the file with the
   customer's id:

   ```bash
   "${PSQL[@]}" -v ON_ERROR_STOP=1 --single-transaction -v cid=5 < remove-customer.sql
   ```

5. Start the server again: `docker compose start server`, or `systemctl start mdmesh-server`.
6. If step 4 printed a `files_dir`, delete that directory. `${DIR:?}` refuses an empty name, which would delete every
   customer's files:

   ```bash
   DIR=<files_dir>
   docker compose exec -T server rm -r -- "/opt/mdmesh/files/${DIR:?}"     # native: rm -r -- "/opt/mdmesh/files/${DIR:?}"
   ```

The removed customer's users are signed out, since every request re-reads its user. Once no customer above id 1 is
left, the server logs no `SECURITY:` lines about customers at startup, and the install's org admin can update again.

<details>
<summary>Why the SQL deletes in this order</summary>

The agent tables and enrollment tokens name devices and customers without a foreign key, so they go first.
Configurations go before the customer because they point at its application versions with `ON DELETE RESTRICT`.
Deleting the customer removes the rest through `ON DELETE CASCADE`.

</details>

### Uninstalling

#### Docker (`setup.sh` or the quick start)

```bash
docker compose exec -T postgres pg_dump -U mdmesh -Fc mdmesh > mdmesh-final.dump
docker compose down -v --remove-orphans     # stops containers and DELETES the volumes (database, uploads, certs, backups)
rm -f .env                                  # secrets; the directory itself can go too for a quick-start install
docker image rm $(docker image ls 'ghcr.io/mdmesh-app/mdmesh-*' -q) 2>/dev/null   # optional: free the images
```

To keep the data volumes instead, run `docker compose down` without `-v`. A later `./setup.sh` picks up where you
left off.

#### Native

```bash
sudo ./install/uninstall-native.sh
```

The uninstaller lists what it will remove, writes a final dump to `/root`, and waits until you type `UNINSTALL`. It
never touches apt packages, your proxy or the git checkout. It removes:

- `/opt/mdmesh-tc`, `/opt/mdmesh` and `/opt/mdmesh-runtime`;
- the `mdmesh-server` and `mdmesh-supervisor` units, and `/etc/mdmesh`;
- the `mdmesh` user, the install log, and the `mdmesh` database and role.

| Flag | Effect |
|---|---|
| `--keep-data` | Keeps the database, `/opt/mdmesh/files`, `/opt/mdmesh/backups` and the `mdmesh` user. |
| `-y` | Skips the prompt. |
| `--no-backup` | Skips the dump. You need it if `ROOT.xml` is gone or unreadable, because the dump is taken as the `mdmesh` role ([Older installs](#older-installs)). |

## Older installs

Updates don't change your `docker-compose.yml`, so an install set up by an older release may need a line added by
hand. Add each line under the named service's `environment:` in `docker-compose.yml`, indented like the lines there.

| Set up before | Service | Line to add | For |
|---|---|---|---|
| v0.3.2, quick start | `server:` | `JAVA_OPTS: ${SERVER_JAVA_OPTS:-}` | [`SERVER_JAVA_OPTS`](#temporary-debug-log) |
| v0.3.2, quick start | `server:` | `JWT_SECRET: ${SERVER_JWT_SECRET:-}` | [`SERVER_JWT_SECRET`](SERVER_SECURITY.md#api-signing-key-jwt) |
| v0.3.5, quick start | `caddy:` | `COMPOSE_PROFILES: ${COMPOSE_PROFILES:-}` | Caddy knowing the [Cloudflare mode](PROXY.md#on-docker) |
| v0.3.9 | `caddy:` | `TRUSTED_PROXIES: ${TRUSTED_PROXIES:-}` | [A CDN in front of Caddy](SERVER_SECURITY.md#a-cdn-or-another-proxy-in-front-of-dockers-caddy) |
| 0.7.0, quick start | `caddy:` | `EDGE_ACCESS_LOG: ${EDGE_ACCESS_LOG:-0}` | The [access log](#access-log) |
| 0.7.0, quick start | `caddy:` | `EDGE_ACCESS_LOG_DAYS: ${EDGE_ACCESS_LOG_DAYS:-30}` | How long the [access log](#access-log) is kept |

To see whether a line is there, grep for its variable, such as `grep TRUSTED_PROXIES docker-compose.yml`.

An install upgraded from v0.2.1–v0.3.x may still have `/opt/mdmesh/log4j-mdmesh.xml` and `/opt/mdmesh/logs/`. Both are
unused and safe to delete.

Older native installs:

- One from before v0.3.2 serves the console on the health-check paths until you [re-run the
  installer](UPDATE_DETAILS.md#native-installs).
- A pre-0.2.9 install that ran Tomcat as root may need `--no-backup` to uninstall, when `ROOT.xml` is gone or
  unreadable.

### Audit records after 0.5.1

After an upgrade to 0.5.1, the server scrubs the audit records older releases stored, in the background
([the v0.5.1 notes](UPGRADING_OLDER.md#v051)). After an error it tries again later, waiting up to 5 minutes.

A fatal JVM error (out of memory) stops the scrub until the next restart, logged at ERROR as "Audit record scrub
stopped". After the restart, it goes on from where it stopped.

After running 0.5.0 again without restoring its backup, see [the v0.5.1 notes](UPGRADING_OLDER.md#v051) for the SQL that
makes the scrub take in what 0.5.0 wrote.

## On other pages

These sections moved. Old links to them land here.

**Backups and recovery**

<a id="backups-and-restore"></a>[Backups and restore](RECOVERY.md#backups-and-restore) ·
<a id="the-dump-setupsh-takes"></a>[The dump setup.sh takes](RECOVERY.md#the-dump-setupsh-takes) ·
<a id="when-setupsh-stops-at-the-build-or-the-dump"></a>[When setup.sh stops at the build or the dump](RECOVERY.md#when-setupsh-stops-at-the-build-or-the-dump) ·
<a id="back-up-by-hand"></a>[Back up by hand](RECOVERY.md#back-up-by-hand) ·
<a id="restore-a-dump-on-docker"></a>[Restore a dump on Docker](RECOVERY.md#restore-a-dump-on-docker) ·
<a id="restore-a-dump-on-a-native-install"></a>[Restore a dump on a native install](RECOVERY.md#restore-a-dump-on-a-native-install) ·
<a id="go-back-to-the-previous-release-on-a-native-install"></a>[Go back to the previous release on a native install](RECOVERY.md#go-back-to-the-previous-release-on-a-native-install) ·
<a id="commands-after-a-restore"></a>[Commands after a restore](RECOVERY.md#commands-after-a-restore)

**Your own proxy and edge rules**

<a id="device-public-address"></a>[Device public address](PROXY.md#device-public-address) ·
<a id="on-docker"></a>[The device address on Docker](PROXY.md#on-docker) ·
<a id="behind-your-own-proxy"></a>[The device address behind your own proxy](PROXY.md#behind-your-own-proxy) ·
<a id="on-a-native-install"></a>[The device address on a native install](PROXY.md#on-a-native-install) ·
<a id="set-the-headers-at-your-proxy"></a>[Set the headers at your proxy](PROXY.md#set-the-headers-at-your-proxy) ·
<a id="why-overwrite-the-headers"></a>[Why overwrite the headers](PROXY.md#why-overwrite-the-headers)

**Settings**

<a id="settings"></a>[All settings](SETTINGS.md) ·
<a id="configuration-reference"></a>[Configuration reference](SETTINGS.md#configuration-reference) ·
<a id="what-native-re-runs-keep"></a>[What native re-runs keep](SETTINGS.md#what-native-re-runs-keep) ·
<a id="server"></a>[Server settings](SETTINGS.md#server) ·
<a id="agent_addresses"></a>[AGENT_ADDRESSES](SETTINGS.md#agent_addresses) ·
<a id="legacy_device_api"></a>[LEGACY_DEVICE_API](SETTINGS.md#legacy_device_api) ·
<a id="kiosk-alerts"></a>[Kiosk alerts](SETTINGS.md#kiosk-alerts) ·
<a id="email-on-native-installs"></a>[Email on native installs](SETTINGS.md#email-on-native-installs) ·
<a id="updater-supervisor"></a>[Updater settings](SETTINGS.md#updater-supervisor) ·
<a id="health_timeout"></a>[HEALTH_TIMEOUT](SETTINGS.md#health_timeout) ·
<a id="github-token"></a>[GitHub token](SETTINGS.md#github-token) ·
<a id="base-url-and-hostname-rules"></a>[Base URL and hostname rules](SETTINGS.md#base-url-and-hostname-rules)

**Server security**

<a id="networking-and-security"></a>[Networking and security](SERVER_SECURITY.md) ·
<a id="sign-in-limits"></a>[Sign-in limits](SERVER_SECURITY.md#sign-in-limits) ·
<a id="during-an-attack"></a>[During an attack](SERVER_SECURITY.md#during-an-attack) ·
<a id="what-is-limited"></a>[What is limited](SERVER_SECURITY.md#what-is-limited) ·
<a id="the-key-that-signs-the-cookies"></a>[The key that signs the cookies](SERVER_SECURITY.md#the-key-that-signs-the-cookies) ·
<a id="the-client-address"></a>[The client address](SERVER_SECURITY.md#the-client-address) ·
<a id="a-cdn-or-another-proxy-in-front-of-dockers-caddy"></a>[A CDN or another proxy in front of Docker's Caddy](SERVER_SECURITY.md#a-cdn-or-another-proxy-in-front-of-dockers-caddy) ·
<a id="ipv6-clients-of-a-docker-own-domain-install"></a>[IPv6 clients of a Docker own-domain install](SERVER_SECURITY.md#ipv6-clients-of-a-docker-own-domain-install) ·
<a id="enrollment-under-load"></a>[Enrollment under load](SERVER_SECURITY.md#enrollment-under-load) ·
<a id="enrollment-key"></a>[Enrollment key](SERVER_SECURITY.md#enrollment-key) ·
<a id="rotate-the-enrollment-key"></a>[Rotate the enrollment key](SERVER_SECURITY.md#rotate-the-enrollment-key) ·
<a id="agent-apk-trust-chain"></a>[Agent APK trust chain](SERVER_SECURITY.md#agent-apk-trust-chain) ·
<a id="when-a-check-fails"></a>[When a check fails](SERVER_SECURITY.md#when-a-check-fails) ·
<a id="security-notes"></a>[Security notes](SERVER_SECURITY.md#security-notes) ·
<a id="transport"></a>[Transport](SERVER_SECURITY.md#transport) ·
<a id="first-sign-in"></a>[First sign-in](SERVER_SECURITY.md#first-sign-in) ·
<a id="the-updater"></a>[The updater](SERVER_SECURITY.md#the-updater) ·
<a id="enrollment-codes"></a>[Enrollment codes](SERVER_SECURITY.md#enrollment-codes) ·
<a id="native-installs"></a>[Native installs, security](SERVER_SECURITY.md#native-installs) ·
<a id="api-signing-key-jwt"></a>[API signing key (JWT)](SERVER_SECURITY.md#api-signing-key-jwt)
