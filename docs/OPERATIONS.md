# Operations

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · **Operations** · [Structure](../STRUCTURE.md) · [Contributing](../CONTRIBUTING.md) · [Releasing](../RELEASING.md)</sub>

This page is for people who run an MDMesh server: backups, logs, health checks, settings and security. To install
MDMesh, see [DEPLOY.md](../DEPLOY.md). To update it, see [UPGRADING.md](UPGRADING.md).

| Look after it | Change it | How it works |
|---|---|---|
| [Backups and restore](#backups-and-restore)<br>[Server logs](#server-logs)<br>[Health checks](#health-checks)<br>[Moving to a new BASE_URL](#moving-to-a-new-base_url)<br>[Removing a customer](#removing-a-customer)<br>[Uninstalling](#uninstalling) | [Configuration reference](#configuration-reference)<br>[Base URL and hostname rules](#base-url-and-hostname-rules)<br>[Access log](#access-log)<br>[Older installs](#older-installs) | [Device public address](#device-public-address)<br>[Sign-in limits](#sign-in-limits)<br>[Enrollment under load](#enrollment-under-load)<br>[Agent APK trust chain](#agent-apk-trust-chain)<br>[Security notes](#security-notes) |

## <img src="icons/database.svg" width="27" height="20" alt="">Backups and restore

Updates and the uninstaller dump the database first:

| Install | Who writes the dump, and when | Where it goes |
|---|---|---|
| Docker, one-click update | The updater, before each update. A rollback restores it. | [Upgrading, recovery and rollback](UPGRADING.md#recovery-and-rollback) |
| Docker from source | `./setup.sh` (and so `--update`), before it moves the install to another version | `backups/pre-update-<time>-from-<version>.dump` in the clone |
| Native | The installer, before each upgrade | `/opt/mdmesh/backups/` |
| Native | The uninstaller | `/root` |

In a setup.sh dump's name, `<time>` is in UTC and `<version>` is the release the dump belongs to.

<details>
<summary>When setup.sh takes its dump, and when it stops</summary>

setup.sh dumps with the command in [Back up by hand](#back-up-by-hand). The dumps are readable by their owner only,
and they stay until you remove them. A checkout without a release tag takes none: make one by hand. A stopped postgres
is started for the dump.

setup.sh stops before it changes the install when it can't take the dump: when postgres doesn't start, the dump
fails, or `backups/` has less free space than the database takes. Free some space, or make `backups` a link to a
directory on a larger disk. The install still runs its version, and only the clone has moved (to the new release,
after `--update`). Run `./setup.sh` again once fixed, or `git checkout -` to go back to the code the install runs.

</details>

### Back up by hand

On Docker, at any time:

```bash
docker compose exec -T postgres pg_dump -U mdmesh -Fc mdmesh > mdmesh-pre-upgrade.dump
```

### Restore on Docker

Stop the server, restore, then build the release the dump was taken on. For one of setup.sh's dumps, use its
`backups/…` file in place of `mdmesh-pre-upgrade.dump`. With a registry `IMAGE_OWNER`, add `--allow-downgrade` to
that `./setup.sh`.

```bash
docker compose stop server
{ docker compose exec -T postgres pg_restore -f - < mdmesh-pre-upgrade.dump && printf 'COMMIT;\n\\echo Restored.\n'; } \
  | docker compose exec -T postgres psql -X -q -v ON_ERROR_STOP=1 -o /dev/null -U mdmesh -d mdmesh -c BEGIN \
      -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public; GRANT ALL ON SCHEMA public TO PUBLIC" -f -
git checkout vX.Y.Z && ./setup.sh      # the release you upgraded from
```

The restore empties the database and loads the dump in one transaction. It prints `Restored.` when it committed.
Anything else, an error or no `Restored.`, means nothing changed: the database is as it was.

Don't use `pg_restore -c` instead. It drops only what the dump has, so a table the upgrade added that refers to one of
those makes it fail (0.5.0 adds one). Without a transaction, it stops halfway.

### Restore on a native install

> [!WARNING]
> Restore **as the `mdmesh` role, never as `postgres`**. A superuser restore runs any function defined in the dump,
> so a tampered database could gain superuser rights.

This needs PostgreSQL 15 or newer, because before 15, `postgres` owns the `public` schema. With the install present,
as root:

```bash
systemctl stop mdmesh-server
{ pg_restore -f - <dump-file> && printf 'COMMIT;\n\\echo Restored.\n'; } \
  | PGPASSWORD="$(setpriv --reuid=mdmesh --regid=mdmesh --init-groups \
      sed -n 's/.*name="JDBC.password" value="\([^"]*\)".*/\1/p' \
      /opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml | head -n1)" \
    psql -h 127.0.0.1 -p 5432 -U mdmesh -d mdmesh -X -q -v ON_ERROR_STOP=1 -o /dev/null -c BEGIN \
      -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public AUTHORIZATION pg_database_owner; GRANT USAGE ON SCHEMA public TO PUBLIC" -f -
systemctl start mdmesh-server
```

As on Docker, it prints `Restored.` when it committed; anything else means nothing changed. The installer and
uninstaller print this command next to each dump they write. To restore an uninstall dump, install again first.

## <img src="icons/scroll-text.svg" width="27" height="20" alt="">Server logs

The server logs to stdout at INFO.

| Install | Follow the log | Tomcat's own files (`catalina.<date>.log`, the access log) |
|---|---|---|
| Docker | `docker compose logs -f server` | `/usr/local/tomcat/logs` in the container |
| Native | `journalctl -u mdmesh-server -f` | `/opt/mdmesh-tc/logs` |

While the account `admin` (or `superadmin`, on a multi-customer install) still has the password `admin`, the server
logs a warning at every start.

Docker keeps container logs without a size limit. To cap them, set
`"log-opts": {"max-size": "10m", "max-file": "5"}` in `/etc/docker/daemon.json`, then recreate the containers.

> [!IMPORTANT]
> The enrollment QR's key is part of its URL (`/rest/public/qr/<key>`), so the access logs of Tomcat and of a reverse
> proxy record it. The key fetches the QR, Wi-Fi password included: keep those logs as private as the database. The
> edge's own [access log](#access-log) replaces the key.

### Audit events

`AuditLogger` logs sign-ins, password changes and resets, account and role changes, signing in as another account,
edits, commands sent to devices, and agent rollouts started, promoted or stopped. For example:
`docker compose logs server | grep AuditLogger`. The events are also stored in the `plugin_audit_log` table.

<details>
<summary>What an audit record keeps, and what it masks</summary>

A configuration or device change keeps only the fields that hold no secret. Every other body has its passwords,
tokens, PINs and signed-URL parameters masked. A body that can't be read as JSON, or is over 1 MB, is not stored.

For an action in a session signed in as another account, the record also holds the admin who signed in
(`impersonatedBy`, in the table and the audit API). A sign-in (`/rest/public/auth/login`, `/rest/public/jwt/login`)
keeps at most its first 8 KB, masked, then "(truncated)". Its login is cut to 100 characters.

To users with the settings permission, a device's command history names the admin who signed in and the account they
signed in as (Support, for an admin of another customer). The audit log names the account acted as.

</details>

### Temporary DEBUG log

Write a log4j 1.2 XML config, `log4j-debug.xml`, then point the JVM at it. Undo it afterwards: DEBUG logs every SQL
statement.

On **Docker**:

1. Copy it into the container: `docker compose cp log4j-debug.xml server:/opt/mdmesh/`
2. Add `SERVER_JAVA_OPTS=-Dlog4j.configuration=file:///opt/mdmesh/log4j-debug.xml` to `.env`. If the value holds
   several flags, quote it: `SERVER_JAVA_OPTS="-Xmx1g -Dlog4j.configuration=file:///opt/mdmesh/log4j-debug.xml"`.
3. `docker compose up -d server`

On a **native** install:

1. Put it at `/opt/mdmesh/log4j-debug.xml`, readable by the `mdmesh` user.
2. Run `systemctl edit mdmesh-server`, and under `[Service]` add
   `Environment=JAVA_OPTS=-Dlog4j.configuration=file:///opt/mdmesh/log4j-debug.xml`.
3. `systemctl restart mdmesh-server`

## <img src="icons/heart-pulse.svg" width="27" height="20" alt="">Health checks

Docker installs have two unauthenticated probes for uptime monitors. Each answers `200 ok`, or `503` with a reason.
A trailing slash works too.

| Probe | `503` means |
|-------|-------------|
| `https://<host>/healthz` | `server unavailable`: the API server is stopped, starting, or erroring. This includes the minute or so an update takes. |
| `https://<host>/healthz/supervisor` | `supervisor unavailable`: devices and the console still work, but updates, `/recovery` and the `/files/agent.apk` mirror don't. |

No answer means the edge is down. For the database, `docker compose ps` shows whether `postgres` is healthy.

Native installs answer `404` on both paths. Point the monitor at `https://<host>/rest/public/name`, and on the host
check `curl -fsS 127.0.0.1:9000/healthz` or `systemctl is-active mdmesh-supervisor`.

## <img src="icons/arrow-right-left.svg" width="27" height="20" alt="">Moving to a new BASE_URL

Enrolled devices keep polling the old URL until you factory-reset or re-provision them. Keep the old address
reachable, or point its DNS at the new host.

Library APKs keep the address they were uploaded under, and agents from v0.3.2 on download from exactly that
address. After a move, re-upload them.

With `AGENT_ADDRESSES` set, keep at most 2 addresses in it besides the new `BASE_URL`, or the server won't start. A
native re-run keeps the old list unless you pass a new one, and checks it before it stops the running server.

## <img src="icons/user-x.svg" width="27" height="20" alt="">Removing a customer

A single-customer install has no super-admin, so the console can't delete a customer. To remove one, such as one the
self-signup API made before 0.3.8 ([Upgrading](UPGRADING.md#customers-you-didnt-create)), follow these steps once per
customer. The SQL refuses customer 1, and if any statement fails, nothing changes.

<details>
<summary>What the SQL deletes, and what it keeps</summary>

The SQL deletes the customer with its users, devices, configurations, applications, groups, uploaded-file records,
settings and plugin data, and the agent data of its devices. It runs in one transaction, so if any statement fails,
nothing changes. It refuses customer 1. It keeps the customer's rows in `plugin_audit_log`, a record of what the
account did that nothing else reads.

</details>

1. Dump the database ([Backups and restore](#backups-and-restore)). Then, in the install directory (Docker) or as
   root (native), set up the `psql` command, which runs as the `mdmesh` role:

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

## <img src="icons/trash-2.svg" width="27" height="20" alt="">Uninstalling

### Docker (`setup.sh` or the quick start)

```bash
docker compose exec -T postgres pg_dump -U mdmesh -Fc mdmesh > mdmesh-final.dump
docker compose down -v --remove-orphans     # stops containers and DELETES the volumes (database, uploads, certs, backups)
rm -f .env                                  # secrets; the directory itself can go too for a quick-start install
docker image rm $(docker image ls 'ghcr.io/mdmesh-app/mdmesh-*' -q) 2>/dev/null   # optional: free the images
```

To keep the data volumes instead, run `docker compose down` without `-v`. A later `./setup.sh` picks up where you
left off.

### Native

```bash
sudo ./install/uninstall-native.sh
```

The uninstaller lists what it will remove, writes a final dump to `/root`, and waits until you type `UNINSTALL`. It
removes `/opt/mdmesh-tc`, `/opt/mdmesh` and `/opt/mdmesh-runtime`; the `mdmesh-server` and `mdmesh-supervisor` units
and `/etc/mdmesh`; and the `mdmesh` user, the install log, and the `mdmesh` database and role. It never touches apt
packages, your proxy or the git checkout.

| Flag | Effect |
|---|---|
| `--keep-data` | Keeps the database, `/opt/mdmesh/files`, `/opt/mdmesh/backups` and the `mdmesh` user. |
| `-y` | Skips the prompt. |
| `--no-backup` | Skips the dump. You need it if `ROOT.xml` is gone or unreadable, because the dump is taken as the `mdmesh` role ([Older installs](#older-installs)). |

## <img src="icons/settings.svg" width="27" height="20" alt="">Configuration reference

On **Docker**, settings live in `.env`, in the install directory (template: [`.env.example`](../.env.example)). After
you edit it, run `docker compose up -d`.

On a **native** install, pass a setting to `sudo ./setup.sh --native` in its environment. The installer writes it to
`/opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml` or `/etc/mdmesh/supervisor.env`.

<details>
<summary>Which native settings later runs keep</summary>

Later runs keep `BASE_URL`, `SMTP_*`, `LEGACY_DEVICE_API`, `PROXY_ADDRESSES`, `AGENT_ADDRESSES`, `GITHUB_REPO` and
`GITHUB_TOKEN` until you pass a new value. `HTTP_PORT` follows the port the install serves on, and `REPLACE_DATA`
applies to one run. The rest of `supervisor.env` is rewritten on every run: only `GITHUB_REPO` and `GITHUB_TOKEN`
survive a hand edit there. A hand-edited `GITHUB_REPO` also needs `GITHUB_REPO_FROM=setting`, or the next run follows
`origin` again.

</details>

### Server

| Setting | Where | Default | Meaning |
|---------|-------|---------|---------|
| `BASE_URL` | `.env`; native: env or prompt → `ROOT.xml` | none | Public address of the server ([rules](#base-url-and-hostname-rules), [more](#base_url-and-agent_addresses)). |
| `AGENT_ADDRESSES` | `.env`; native env → `ROOT.xml` `agent.addresses` | empty: `BASE_URL` only | Up to 2 more addresses devices may use to reach this server, comma-separated ([more](#base_url-and-agent_addresses)). |
| `HTTP_PORT` | native env | current port; fresh install `8080` | Tomcat's HTTP port. |
| `REPLACE_DATA` | native env | asks; `-y`: keep | `yes` erases existing data on a re-run. |
| `DB_PASSWORD`, `HASH_SECRET` | `.env`; native: `ROOT.xml` | generated | Don't change them ([why](#db_password-and-hash_secret)). |
| `SERVER_JWT_SECRET` | `.env`; native: `ROOT.xml` `jwt.secretkey` | generated | API token signing key ([details](#api-signing-key-jwt)). |
| `SERVER_JAVA_OPTS` | `.env` (native: `JAVA_OPTS` in a `systemctl edit mdmesh-server` drop-in) | empty | Extra JVM flags, e.g. `-Xmx1g` ([more](#server_java_opts)). |
| `LEGACY_DEVICE_API` | `.env`; native env → `ROOT.xml` | `0` | `1` turns the legacy launcher's device routes back on ([more](#legacy_device_api)). |
| `SECURE_ENROLLMENT` | `.env`; native: always `0` | `0` | Legacy launcher setting. Leave it at `0`: `1` blocks agent downloads. |
| `SMTP_HOST`, `SMTP_PORT` | `.env`; native env → `ROOT.xml` | empty, `25` | Mail server for [kiosk alerts](#kiosk-alerts). Empty host: no email. |
| `SMTP_FROM` | same | `mdm@<hostname>` (Docker), `mdm@localhost` (native) | Sender address. |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | same | empty | Mail login. |
| `SMTP_SSL`, `SMTP_STARTTLS` | same | `false` | `SMTP_SSL=true` for port 465, `SMTP_STARTTLS=true` for 587. |
| `PROXY_ADDRESSES` | native env → `ROOT.xml` `proxy.addresses` | empty | Reverse proxies on other hosts whose `X-Forwarded-For` the server believes, comma-separated ([details](#the-client-address)). |

The wizard writes `SITE_ADDRESS`, `ACME_EMAIL` and `TUNNEL_TOKEN` for the hosting mode you choose. Behind your own
proxy, it also writes `MDMESH_BIND`, `TRUSTED_PROXIES` and `MDMESH_ORIGIN_TLS`
([DEPLOY, Behind your own proxy](../DEPLOY.md#3-behind-your-own-proxy)). `MDMESH_SITE_DIR` is the `site.d` directory
of [your own edge rules](../DEPLOY.md#your-own-edge-rules). `EDGE_ACCESS_LOG` and `EDGE_ACCESS_LOG_DAYS` turn on the
edge's [access log](#access-log) and set how long it is kept.

<details>
<summary>More about the server settings</summary>

#### BASE_URL and AGENT_ADDRESSES

Open the console at `BASE_URL` to make enrollment QR codes: a code carries the address the console is open at, and
Enroll warns when that isn't `BASE_URL`.

`BASE_URL` is always one of the `AGENT_ADDRESSES`. Write an international name in its `xn--` form. An entry that
isn't an address, or more than 3 addresses in all, stops the server from starting. Each address is as sensitive as
`BASE_URL`: remove one before you lose control of its name. Devices don't use the list yet.

#### DB_PASSWORD and HASH_SECRET

The database keeps its original password. A new `HASH_SECRET` breaks devices running the legacy launcher; MDMesh
agents don't use it.

#### SERVER_JAVA_OPTS

The server always adds `-XX:-UseBASE64Intrinsics` after your flags (CVE-2026-114938, OpenJDK).

#### LEGACY_DEVICE_API

The legacy launcher (`com.hmdm.launcher`) is the app devices ran before the MDMesh agent, and some may still run it.
Launcher devices need a configuration that no MDMesh agent device uses and no agent enrollment code enrolls into. A
code without a configuration enrolls into the default one for new devices. In any other configuration, the launcher
gets an error. The routes answer requests for an agent device with the launcher's device-not-found error.

#### Kiosk alerts

When too many wrong exit PINs lock a device's kiosk exit (agent 0.3.6 or later), the server emails the users of that
device's customer who have an email address, may edit devices (or are super-admins) and can see the device (all
devices, or one of its device groups). At most one alert per device, and ten per customer, per hour. This needs
`SMTP_HOST`; without it the lockout only shows in the device's events.

The console has no password recovery. An account administrator can set a new password for another account in
**Settings → Users & roles**, and only a super-admin can for a super-admin ([details](USER_MANAGEMENT.md)).

</details>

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
| `SUPERVISOR_VERSION` | `.env` | quick start: the installed release by digest | Supervisor image tag ([more](#supervisor_version)). |
| `APPLY_SUPPORTED` | `.env` (native: always `0`) | `1` with a registry `IMAGE_OWNER`, else `0` | `1` shows one-click **Update**, `0` shows manual steps. |
| `AUTO_UPDATE` | `.env` | `0` | `1` applies releases unattended ([details](UPGRADING.md#quick-start-installs)). |
| `HEALTH_TIMEOUT` | `.env` (not on native) | `180` | Seconds a new server gets to answer after an update or a rollback before it counts as failed ([more](#health_timeout)). |

`./setup.sh` rewrites the version variables and `APPLY_SUPPORTED` from the clone on every run
([Upgrading](UPGRADING.md#from-source-docker-installs)).

<details>
<summary>More about the updater settings</summary>

#### SUPERVISOR_VERSION

When `SUPERVISOR_VERSION` is `latest` or a digest pin, each update moves it to the release's signed digest, and from
0.7.0 the supervisor then moves itself to that image ([Upgrading](UPGRADING.md#quick-start-installs)). Any other
value is left alone.

#### HEALTH_TIMEOUT

An update whose new server doesn't answer in time is rolled back. The value is at least `30`. A smaller value, `0`
included, is ignored, and the supervisor's log says so: `0` doesn't mean "no limit". Raise it when a release's
database update may take longer on your data. The updater reads it from `.env` when an update starts, so adding a line
there is enough. Supervisors before 0.6.0 ignore it ([Upgrading](UPGRADING.md#v060)).

</details>

#### GitHub token

Use a read-only token, either fine-grained with **Contents: read** on the repo or classic with `repo` scope. On
native, the `mdmesh` user can read it. Pass it once, off the command line. Later runs keep it (and `GITHUB_REPO`)
until you pass a new value, or `GITHUB_TOKEN=` to remove it:

```bash
read -rs GITHUB_TOKEN && export GITHUB_TOKEN
sudo --preserve-env=GITHUB_TOKEN ./setup.sh --native     # add GITHUB_REPO=owner/repo before ./setup.sh if you use one
unset GITHUB_TOKEN
```

## <img src="icons/link.svg" width="27" height="20" alt="">Base URL and hostname rules

The installers check `BASE_URL` before they change anything. On a native re-run after an interrupted run, the check
may come only once the old server is stopped. The rule is an allowlist
([`install/lib/url.sh`](../install/lib/url.sh)):

| Part | Accepted |
|---|---|
| Scheme | `http://` or `https://`, in any case (stored in lowercase) |
| Host | a host name or IPv4 address (letters, digits, `.`, `-`; no leading or trailing `.` or `-`; no `..`), or a `[bracketed]` IPv6 address |
| Port | optional `:port` |
| Path | optional, of letters, digits and `. _ : / + = , -` |

Nothing else is accepted: no spaces, quotes, `$`, `\`, `;` or `~`, no `user@`, no `?` or `#`, and no `%` escapes.

The native installer takes a new `http://` address only with `MDMESH_ALLOW_HTTP=1`, for a lab: the agent on Android 9
and later can't reach it.

The hostname prompts take the host alone, with an optional port, such as `mdm.example.com` or
`mdm.example.com:8443`. In own-domain mode, Caddy also gets its certificate for that name. When you re-run
`./setup.sh`, it checks the `BASE_URL` already in `.env` against the same rule.

## <img src="icons/file-text.svg" width="27" height="20" alt="">Access log

On Docker installs, the edge can log every request it answers. A native install has no edge. The log holds the time,
the client's address (as the edge believes it, [The client address](#the-client-address)), the method and URL, the
status, the size, how long it took and the user agent. That includes what the server's logs never see: requests the
edge answers itself, such as one [your own edge rules](../DEPLOY.md#your-own-edge-rules) refuse, and those for the
recovery page and updates.

The log is off until you turn it on in `.env`, then run `docker compose up -d`:

```bash
EDGE_ACCESS_LOG=1
EDGE_ACCESS_LOG_DAYS=30    # days to keep, 1 to 3650 (default 30)
```

When the log is on, the edge says so in `docker compose logs caddy` at each start
(`MDMesh edge: access log on: …`). With a value in `.env` the edge doesn't take, or a file it can't open, the edge
starts without the log and says why there.

| To | Run |
|---|---|
| Read it | `docker compose exec caddy cat /data/access-log/access.log` |
| List the earlier files | `docker compose exec caddy ls /data/access-log` |
| Read an earlier file | `docker compose exec caddy zcat /data/access-log/<file>` |
| Delete it | `docker compose exec caddy rm -rf /data/access-log` |

Turning the log off (`EDGE_ACCESS_LOG=0`, then `docker compose up -d`) keeps what it wrote. A quick start set up
before 0.7.0 needs a line in its compose file first ([Older installs](#older-installs)).

> [!IMPORTANT]
> The log still records who asked for what. Keep it as private as the database, and no longer than your retention
> rules allow.

<details>
<summary>Where the log is kept, and how much</summary>

The log is in `/data/access-log/` in the edge's `caddy_data` volume, so an update, which recreates the edge, keeps
it. `access.log` holds one JSON line per request. A new file starts at 00:00 UTC, and at 100 MB. Earlier ones are
gzipped and deleted after `EDGE_ACCESS_LOG_DAYS`, and at most 24 × `EDGE_ACCESS_LOG_DAYS` files are kept in all, so a
flood of requests shortens what is kept.

That limits how long the log is kept and how many files it has, not how much room they take under heavy traffic. The
files share the volume with the edge's certificates and CA: watch the free space on Docker's disk.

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

## <img src="icons/globe.svg" width="27" height="20" alt="">Device public address

A device page shows the public IP the device last checked in from. The server reads it from a header only when the
request comes from a loopback or private address, which it takes to be your proxy. From such a peer, the server takes,
in order:

1. `CF-Connecting-IP`, which Cloudflare sets.
2. Otherwise the **last** `X-Forwarded-For` entry, the one your proxy added. Earlier entries are whatever the device
   sent.
3. Otherwise the peer's own address.

A value that isn't an IP address is ignored. A request from any other address is recorded at that address.

On **Docker**, Caddy sets these headers, so there is nothing to do. On a **native** install, protect Tomcat's port and
[set the headers at your proxy](#set-the-headers-at-your-proxy).

<details>
<summary>How Caddy sets the headers on Docker</summary>

Caddy sets these headers. It sends the server one `X-Forwarded-For` value, its own view of the client, and drops any
`CF-Connecting-IP` a device sends.

| Hosting mode | Where Caddy takes the client's address from |
|---|---|
| Cloudflare | cloudflared's `CF-Connecting-IP`. The mode publishes no ports, so devices reach Caddy only through the tunnel. |
| Own domain, and the dev stack | The connection itself: nothing a device sends is believed. |
| Behind your own proxy | `X-Forwarded-For`, read from the right, only when your proxy sent the request ([more](#behind-your-own-proxy)). |

Caddy knows the Cloudflare mode from `COMPOSE_PROFILES=cloudflare` in `.env`, which the installers write. Older
quick-start installs need a line in their compose file ([Older installs](#older-installs)).

#### Behind your own proxy

Your proxy is an address in `TRUSTED_PROXIES`, or `host` for one on the same machine. From anyone else, the request's
own address counts ([DEPLOY, Behind your own proxy](../DEPLOY.md#3-behind-your-own-proxy)).

</details>

### On a native install

Tomcat's port (`HTTP_PORT`, default `8080`) serves plain HTTP on every network interface. Keep it reachable only by
your proxy. A device on a private network that reaches it directly is trusted like a proxy, so it can set its own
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

<details>
<summary><a id="why-overwrite-the-headers"></a>Why overwrite the headers</summary>

The server reads the last `X-Forwarded-For` entry, so a proxy that appends still gets the right address recorded.
Overwriting leaves a device nothing to set.

Inherited code reads `X-Real-IP` from a proxy on the same host (or one listed in `proxy.addresses`): the IP
allowlists `ui.allowed.address` and `device.allowed.address`, and the audit log. An allowlist blocks a request whose
`X-Real-IP` isn't an IP address. When the proxy sends no `X-Real-IP`, the audit log takes the last `X-Forwarded-For`
entry, as the sign-in limit does.

</details>

## <img src="icons/key-round.svg" width="27" height="20" alt="">Sign-in limits

Failed sign-ins are limited per browser, per address and per account. Someone failing sign-ins for your account
locks out only browsers and addresses new to it. Your browser, your office or home, and the host your API client runs
on keep signing in. While an account is over its limit, new browsers on new addresses are refused for it, even with
the right password.

A refused attempt isn't checked, even with the right password. A refusal looks the same whichever limit refused:

| Where | What a refusal looks like |
|---|---|
| The console | "Too many failed sign-ins" |
| `/rest/public/jwt/login` | `429` with `Retry-After: 900`, the 15-minute window: try again then |
| `/rest/private/users`, `/rest/private/customers` | HTTP `200` with `{"status":"ERROR","message":"error.auth.too.many.attempts"}` and no `Retry-After`: a script has to read `message` |

<details>
<summary>What is limited, and how attempts are counted</summary>

The limits cover the console (`/rest/public/auth/login`), API clients (`/rest/public/jwt/login`) and the
current-password check of account changes, all together. Those account changes are creating or deleting an account
or customer, changing another account's password or e-mail (`/rest/private/users`, including `/users/details` and
`/users/superadmin/password`, and `/rest/private/customers`), and changing your own password or e-mail.

Each attempt is counted under the first of these that applies:

| Counted as | When | Limit |
|---|---|---|
| Known browser | It sends back the `MDMESH_SIGNIN` cookie ([The key that signs the cookies](#the-key-that-signs-the-cookies)) | 10 failures in 15 minutes, for that browser |
| Known address | It completed a sign-in to the account in the last 30 days (up to 16 per account) | 10 failures in 15 minutes, for that account, on top of the account's limit |
| Anything else | Every other attempt | Per address: 10 failures in 15 minutes, and 50 in 6 hours, across all accounts. Per account: 20 failures in 15 minutes, from all addresses together |

</details>

### During an attack

1. Sign in from a browser or an address you signed in from before. Each limit lifts by itself as failures age out of
   its window: a new browser on a new address waits until the attack has paused for 15 minutes.
2. To clear every limit at once, restart the server: `docker compose restart server`, or on native
   `systemctl restart mdmesh-server`. A restart also forgets the known addresses, which become known again at their
   next sign-in. Known-browser cookies stay valid.
3. For API clients, keep the `MDMESH_SIGNIN` cookie from a sign-in and send it with the next one (for example
   `curl -c jar -b jar`), or sign in from the same host each time.

<details>
<summary>The finer rules</summary>

A known address's failures don't count toward the account's limit; they come on top of it. So someone at an address
you signed in from (a shared office NAT, say) gets 10 guesses per 15 minutes in addition to the account's 20: at most
20 + 10 per known address, 180 with all 16.

A sign-in that names no account is limited the same way as one that does, so a refusal doesn't tell whether the
account exists.

A wrong `oldPassword` is a failed sign-in for the caller's own account, not for the account being changed. A script
should stop at the first `error.password.wrong` rather than retry. The cookie goes only to `/rest/public`, so these
checks on `/rest/private` never count as a known browser: they count under a known address, or else as anything
else. A session signed in as another account is refused these changes outright (`error.password.impersonated`), and
nothing is counted.

An IPv6 address counts by its /56, so a household or a small site is one address and shares its limit. The limits are
held in memory, at most 20,000 addresses, accounts, browsers and known addresses each. A flood of new addresses past
that shares one coarse limit instead of being let through, so during such a flood new addresses can be refused more
often, never less. Known browsers and known addresses aren't affected. Logins that name no account share 4,096
counters, so a flood of made-up names can't fill memory or lock out a real account.

Every attempt, refused or not, first looks the login up in the database. The limit doesn't shield the database from a
flood of requests; a rate limit at your proxy does.

</details>

### The key that signs the cookies

Every completed sign-in, console or API, sets a cookie that names the account: `MDMESH_SIGNIN`, HttpOnly,
SameSite=Strict, sent only to `/rest/public`, for 30 days, and Secure when `BASE_URL` is https.

<details>
<summary>How the cookies are signed</summary>

The cookies are signed with a key derived from the API signing key (`jwt.secretkey`, see
[API signing key](#api-signing-key-jwt)) with HMAC and a fixed label. They stay valid across restarts and upgrades.
Changing the API signing key (a new `SERVER_JWT_SECRET`, `docker compose down -v`, or a new `jwt.secretkey`) makes
every cookie invalid, as it signs out every API client. A server with no `jwt.secretkey` of at least 32 characters (a
dev setup from source) uses a key of its own process, logs a warning, and forgets every browser when it restarts.

</details>

### The client address

The address is the one your proxy reports in `X-Forwarded-For` (its last entry), never `CF-Connecting-IP`.

On **Docker**, it is Caddy's view of the client, in every hosting mode.

On a **native** install, the address is believed only from a proxy on loopback (the same host, not in a container),
or one whose address you list in `proxy.addresses`. To list one, run the installer with
`PROXY_ADDRESSES=192.168.1.2` (comma-separated for several), or edit
`<Parameter name="proxy.addresses" value="192.168.1.2"/>` in `ROOT.xml` and restart the server. Installer re-runs keep
it. Write each address as Tomcat reports it: an IPv4 address as usual, an IPv6 one in full, uncompressed form
(`2001:db8:0:0:0:0:0:2`); no ranges. Any other client is limited by its own address, whatever it sends: on a LAN-only
install with no proxy, each browser on the LAN counts on its own.

Two setups make every client look alike. The server logs a warning the first time it sees each one:

| Setup | What happens, and the fix |
|---|---|
| A proxy that isn't listed in `proxy.addresses`: on another host, or in a container on this one | The server takes the proxy for a single client ([more](#a-proxy-that-isnt-listed)). Add its address to `proxy.addresses` and restart the server. |
| A proxy that sends no `X-Forwarded-For` | The server can't tell the clients behind it apart and limits by account only. Set the header as in [Device public address](#set-the-headers-at-your-proxy). |

<details>
<summary><a id="a-proxy-that-isnt-listed"></a>A proxy that isn't listed</summary>

A missing entry has this expected effect: every client behind the proxy shares the proxy's address limit, and 10
failed sign-ins from anyone refuse every new browser for 15 minutes (longer once there have been 50 in 6 hours).
Browsers and addresses that signed in before keep signing in. The log names each such peer:
`A sign-in from <proxy> carried X-Forwarded-For, but <proxy> is not a trusted proxy`.

The server doesn't guess that a private peer sending the header is a proxy: any LAN client can send one, and it would
then pick its own address.

</details>

<details>
<summary>A CDN or another proxy in front of Docker's Caddy</summary>

This covers Cloudflare's proxy in own-domain mode, or a load balancer. Caddy believes `X-Forwarded-For` only from the
addresses in `TRUSTED_PROXIES`, by default none. Without them, Caddy reports the CDN as the client, and every client
shares one address. Add the CDN's ranges, space-separated, to `.env` in the install directory, then run
`docker compose up -d caddy`:

```bash
TRUSTED_PROXIES="173.245.48.0/20 103.21.244.0/22 2400:cb00::/32"
```

That line is an example: for Cloudflare, list every range on <https://www.cloudflare.com/ips/>, and update the list
when Cloudflare changes it. An install set up before v0.3.9 may need a line in its compose file first
([Older installs](#older-installs)). The Cloudflare tunnel mode needs none of this: Caddy reads cloudflared's
`CF-Connecting-IP` there.

Behind your own proxy, `TRUSTED_PROXIES` names your proxy instead, and a CDN in front of it is your proxy's to read:
see the notes in [DEPLOY, Behind your own proxy](../DEPLOY.md#3-behind-your-own-proxy).

</details>

<details>
<summary>IPv6 clients of a Docker own-domain install</summary>

Docker's networks are IPv4-only by default. A client that connects to the host over IPv6 then reaches Caddy through
Docker's port proxy, from the network's gateway address (such as `172.18.0.1`). Caddy and the server see every IPv6
client as that one address, and all of them share one address limit. Nothing logs this.

If your domain has an AAAA record, either turn on IPv6 for the stack's network
(Docker's [IPv6 guide](https://docs.docker.com/engine/daemon/ipv6/)), or remove the AAAA record so clients use IPv4.
The Cloudflare tunnel mode is not affected.

</details>

## <img src="icons/qr-code.svg" width="27" height="20" alt="">Enrollment under load

Each enrollment is one database transaction that waits for its code's lock, at most 15 s. On an install with several
customers and a device limit, it also waits for the customer's lock. Meanwhile it holds one of the server's 30
database connections.

A burst on one code, such as a batch of devices switched on together, runs one enrollment at a time. Past 8 at once
per code, the server answers the rest "try again" at once, and the agents retry with backoff. That limit is per server
instance: with several behind a load balancer, each allows 8 per code. Nothing is kept from an enrollment that had to
retry.

<details>
<summary><a id="enrollment-key"></a>The enrollment key, and how to rotate it</summary>

An agent that enrolls with an attempt id (MDMesh agent 0.5.0 and later) gets a device secret derived from that attempt
with a key only the server has. The key is 32 random bytes the server makes the first time a device enrolls, kept in
the database (table `agentEnrollmentKey`, one row) and in its backups. It is in no setting, file, log or API answer.
Deriving it this way gives every retry of one enrollment the same secret, so a late duplicate of a request can't lock
a device out.

To rotate the key, delete the row and restart the server. Devices already enrolled keep working. A device still
inside its 24 h retry window gets a secret derived with the new key on its next retry, or recovers it on a refused
check-in.

</details>

## <img src="icons/shield-check.svg" width="27" height="20" alt="">Agent APK trust chain

`setup.sh` and the native installer trust a release's agent APK only after three checks pass:

1. Its `manifest.json` verifies with `minisign` against `release/minisign.pub`.
2. The manifest names that same release.
3. The APK matches the manifest's SHA-256.

Then they put the APK's checksum in the enrollment QR. The native installer also hosts the APK at `/files/agent.apk`.
The native installer fetches the checkout's own release, or the latest when that isn't published. The updater does
the same and keeps serving it.

If a check fails, or `minisign` is missing, the install still completes and prints the reason. Re-run once the check
passes.

<details>
<summary>What the QR uses until a check passes</summary>

Until then, the QR keeps the agent an earlier run verified, since the supervisor keeps serving it. setup.sh
takes its checksum from `.env`, and the native installer from the supervisor's kept signed manifest (from 0.6.0 on,
checked again with `minisign`). With nothing to keep, the console keeps its debug enrollment defaults: the debug
agent's package (`com.mdmesh.agent.debug`) and its signing checksum. Phones then can't enroll with the release agent
from that QR.

For `setup.sh`, a missing `python3` or `curl` has the same effect. When it runs as root on Debian/Ubuntu, setup.sh
installs `minisign` itself; otherwise it uses the copy inside the supervisor image.

</details>

## <img src="icons/lock.svg" width="27" height="20" alt="">Security notes

| Area | What MDMesh does |
|---|---|
| Secrets | Each install generates its own secrets. `.env` is mode 600. |
| Transport | Traffic uses TLS: on Docker through Cloudflare, Caddy or your own proxy, on native through your own proxy. Docker never publishes the database and server ports. |
| First sign-in | The admin must set a new password at first sign-in. |
| Legacy and push | The legacy launcher endpoints are off by default (404). MQTT push is off; agents are woken over a WebSocket. |
| Updater | The supervisor mounts the Docker socket, so it is trusted. |
| Passwords | Setting a password ends that account's other sessions and API tokens. Password reset links work once, for 24 hours. |
| Enrollment codes | Stored hashed. A batch code enrolls devices for anyone who has it. |
| Sessions | The console session cookie is `SameSite=Lax`, and `Secure` when `BASE_URL` is https. |
| Sign-ins | Failed sign-ins are limited per address and per account ([Sign-in limits](#sign-in-limits)). |
| Headers | Responses carry no-framing, `nosniff`, `Referrer-Policy` and, on https, HSTS headers. A request path with a `;` or an encoded separator or dot is refused (400). |

<details>
<summary>More on transport, the first sign-in, the updater and enrollment codes</summary>

#### Transport

Behind your own proxy, the hop from it to MDMesh's edge is plain HTTP unless `MDMESH_ORIGIN_TLS=1`
([DEPLOY](../DEPLOY.md#3-behind-your-own-proxy)). Give devices an `https://` server address. With a plain `http://`
one, the agent can't reach the server on Android 9 and later, and on Android 7.0 to 8.1 its traffic goes unencrypted.

#### First sign-in

A database the server created without an installer run has an admin no password works for, until an installer (or
`scripts/dev-seed.sh`) sets one.

#### The updater

The supervisor acts only on minisign-verified manifests, runs only the images they pin by digest, and answers only
authorized callers. Those are the recovery token, or the session of an admin who may update: a super-admin, or the org
admin of a single-customer install. Apply and rollback only recreate `server` and `caddy`.

#### Enrollment codes

A code for a batch enrolls devices for anyone who has it until it expires or its devices are used up. If one is
shared further than meant, use **Stop all codes** on the Enroll page (or
`POST /rest/private/agent/v1/token/revoke-all`). Every code of the customer that still works stops, and enrolled
devices stay enrolled. The server log names the token that enrolled each device, and logs each refused enrollment with
its reason: unknown, expired, used up or stopped code, never the code itself. The audit log records making and
stopping codes.

</details>

### Native installs

- Tomcat and the supervisor run as the unprivileged `mdmesh` user, which can read `GITHUB_TOKEN`
  ([use a read-only one](#github-token)).
- The installer and uninstaller use the `postgres` superuser only to create, alter or drop the role and database.
  All other database work runs as the `mdmesh` role. Your shell's `PGHOST` and similar variables are ignored.
- The installer stops if the `mdmesh` user has crontab or `at` jobs. Inspect them (`crontab -l -u mdmesh`, `atq`),
  remove them (`crontab -r -u mdmesh`, `atrm <id>`), then re-run.

### API signing key (JWT)

This key signs tokens for REST API clients (`/rest/public/jwt/login`); the console uses a session cookie. The key is
generated once and kept, so tokens survive restarts and upgrades. Changing it also makes every browser and API client
new to the [sign-in limits](#the-key-that-signs-the-cookies).

On **Docker**, the key is kept in the server's data volume at `/opt/mdmesh/jwt.secret`, so `docker compose down -v`
deletes it and API clients have to sign in again. To pin a key, set
`SERVER_JWT_SECRET=<output of openssl rand -hex 64>` in `.env`; it takes priority over the file.

On a **native** install, the key is `jwt.secretkey` in `ROOT.xml`, kept across re-runs.

The key must be hex, a multiple of 4 characters, and at least 128 long. The Docker server refuses to start with any
other `SERVER_JWT_SECRET`, and the native installer replaces an invalid `jwt.secretkey`.

## <img src="icons/history.svg" width="27" height="20" alt="">Older installs

Updates don't change your `docker-compose.yml`, so an install set up by an older release may need a line added by
hand. Add each line under the named service's `environment:` in `docker-compose.yml`, indented like the lines there.

| Set up before | Service | Line to add | For |
|---|---|---|---|
| v0.3.2, quick start | `server:` | `JAVA_OPTS: ${SERVER_JAVA_OPTS:-}` | [`SERVER_JAVA_OPTS`](#temporary-debug-log) |
| v0.3.2, quick start | `server:` | `JWT_SECRET: ${SERVER_JWT_SECRET:-}` | [`SERVER_JWT_SECRET`](#api-signing-key-jwt) |
| v0.3.5, quick start | `caddy:` | `COMPOSE_PROFILES: ${COMPOSE_PROFILES:-}` | Caddy knowing the [Cloudflare mode](#device-public-address) |
| v0.3.9 | `caddy:` | `TRUSTED_PROXIES: ${TRUSTED_PROXIES:-}` | A CDN in front of Caddy ([The client address](#the-client-address)) |
| 0.7.0, quick start | `caddy:` | `EDGE_ACCESS_LOG: ${EDGE_ACCESS_LOG:-0}` and `EDGE_ACCESS_LOG_DAYS: ${EDGE_ACCESS_LOG_DAYS:-30}` | The [access log](#access-log) |

The compose file passes `TRUSTED_PROXIES` from `.env` to the `caddy` service from v0.3.9 on. To check an older
install, run `grep TRUSTED_PROXIES docker-compose.yml`: if nothing is found, add the line. Without `COMPOSE_PROFILES`,
Caddy on a quick-start install from before v0.3.5 looks for the `cloudflared` container instead.

A quick start set up before 0.7.0 keeps its compose file, which doesn't pass the access-log settings to the edge. Add
both lines:

```yaml
    EDGE_ACCESS_LOG: ${EDGE_ACCESS_LOG:-0}
    EDGE_ACCESS_LOG_DAYS: ${EDGE_ACCESS_LOG_DAYS:-30}
```

### Health-check paths on native

A native install from before v0.3.2 serves the console on the health-check paths until you
[re-run the installer](UPGRADING.md#native-installs).

### Log files

Installs upgraded from v0.2.1–v0.3.x may still have `/opt/mdmesh/log4j-mdmesh.xml` and `/opt/mdmesh/logs/`. Both are
unused and safe to delete.

### Uninstalling an old native install

A pre-0.2.9 install that ran Tomcat as root may need `--no-backup`, when `ROOT.xml` is gone or unreadable.

### Audit records after 0.5.1

After an upgrade to 0.5.1, the server scrubs the audit records older releases stored, in the background
([UPGRADING](UPGRADING.md#v051)). After an error it tries again later, waiting up to 5 minutes.

A fatal JVM error (out of memory) stops the scrub until the next restart, logged at ERROR as "Audit record scrub
stopped". After the restart, it goes on from where it stopped. After running 0.5.0 again without restoring its backup,
see [UPGRADING, v0.5.1](UPGRADING.md#v051) for the SQL that makes the scrub take in what 0.5.0 wrote.
