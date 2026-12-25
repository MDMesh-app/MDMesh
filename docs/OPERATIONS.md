# Operations

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · **Operations** · [Structure](../STRUCTURE.md) · [Contributing](../CONTRIBUTING.md) · [Releasing](../RELEASING.md)</sub>

Running an MDMesh server day to day. To install it, see [DEPLOY.md](../DEPLOY.md); to update it,
[UPGRADING.md](UPGRADING.md).

**On this page**

- **Routine tasks:** [Backups and restore](#backups-and-restore) · [Server logs](#server-logs) · [Health
  checks](#health-checks) · [Moving to a new BASE_URL](#moving-to-a-new-base_url) · [Lost passwords](#lost-passwords)
  · [Removing a customer](#removing-a-customer) · [Uninstalling](#uninstalling)
- **Settings:** [Configuration reference](#configuration-reference) · [Base URL and hostname rules](#base-url-and-hostname-rules) · [Access log](#access-log)
- **Networking and security:** [Device public address](#device-public-address) · [Sign-in limits](#sign-in-limits) · [Enrollment under load](#enrollment-under-load) · [Agent APK trust chain](#agent-apk-trust-chain) · [Security notes](#security-notes)
- **[Older installs](#older-installs)**

## Routine tasks

### Backups and restore

Updates and the uninstaller dump the database first:

| Install | Who writes the dump, and when | Where it goes |
|---|---|---|
| Docker, one-click update | The updater, before each update. A rollback restores it. | [Upgrading, recovery and rollback](UPGRADING.md#recovery-and-rollback) |
| Docker from source | `./setup.sh` (and so `--update`), before it moves the install to another version | `backups/pre-update-<time>-from-<version>.dump` in the clone |
| Native | The installer, before each upgrade or Erase | `/opt/mdmesh/backups/` |
| Native | The uninstaller | `/root` |

#### The dump setup.sh takes

setup.sh dumps the database once the new images are built, with the command in [Back up by hand](#back-up-by-hand), and
starts a stopped postgres for it. In the dump's name, `<time>` is in UTC and `<version>` is the release the dump
belongs to. The dumps are readable by their owner only, and they stay until you remove them.

If the old server is running, it keeps running until `up` replaces it, so what it writes after the dump is not in the
dump. After `scripts/pg-upgrade-18.sh` the stack is stopped, and stays so until `./setup.sh` gets through.

A checkout without a release tag takes no dump: make one by hand.

#### When setup.sh stops at the build or the dump

setup.sh stops before it changes the install when:

- the build fails (then it takes no dump);
- postgres doesn't start, or the dump fails;
- `backups/` has less free space than the database takes. Free some, or make `backups` a link to a directory on a
  larger disk.

The install is still on its version, and `.env` still names it. Only the clone has moved (to the new release, after
`--update`). Run `./setup.sh` again once fixed, or `git checkout -` to go back to the code the install is on.

#### Back up by hand

On Docker, at any time:

```bash
docker compose exec -T postgres pg_dump -U mdmesh -Fc mdmesh > mdmesh-pre-upgrade.dump
```

#### Restore a dump on Docker

To go back to it, follow these steps in order. For one of setup.sh's dumps, use its `backups/…` file in place of
`mdmesh-pre-upgrade.dump`.

> [!WARNING]
> **From 0.7.0 or later back to 0.6.x, don't use these steps** if the database has moved to PostgreSQL 18. 0.6.x runs
> PostgreSQL 14 on its own volume, so it would not see what step 2 restores. Follow
> [Going back to 14](UPGRADING.md#going-back-to-14) instead.

1. Stop the server:

   ```bash
   docker compose stop server
   ```

2. Restore the dump:

   ```bash
   { docker compose exec -T postgres pg_restore -f - < mdmesh-pre-upgrade.dump && printf 'COMMIT;\n\\echo Restored.\n'; } \
     | docker compose exec -T postgres psql -X -q -v ON_ERROR_STOP=1 -o /dev/null -U mdmesh -d mdmesh -c BEGIN \
         -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public; GRANT ALL ON SCHEMA public TO PUBLIC" -f -
   ```

   It prints `Restored.` when it committed. Anything else (an error, or no `Restored.`) means nothing changed: the
   database is as it was. Don't go on without `Restored.`: step 3 would build the old release over the upgraded
   database.
3. Build the release the dump was taken on, the release you upgraded from. With a registry `IMAGE_OWNER`, add
   `--allow-downgrade` to the `./setup.sh`:

   ```bash
   git checkout vX.Y.Z && ./setup.sh
   ```

The restore empties the database and loads the dump in one transaction. Don't use `pg_restore -c` instead: it drops
only what the dump has, so a table the upgrade added that refers to one of those (0.5.0 adds one) makes it fail.
Without a transaction, it stops halfway.

#### Restore a dump on a native install

**Native.** The installer writes a dump before each upgrade or Erase, and the uninstaller writes a final one. Both
print the command below next to the dump.

> [!WARNING]
> Restore **as the `mdmesh` role, never as `postgres`**. A superuser restore runs any function defined in the dump,
> so a tampered database could gain superuser rights.

Restoring as `mdmesh` needs PostgreSQL 15 or newer, because before 15, `postgres` owns the `public` schema. MDMesh must
be installed: to restore an uninstall dump, install again first. Then, as root:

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

As on Docker, it prints `Restored.` when it committed; anything else means nothing changed.

A restore alone doesn't undo an update. For that, follow
[Go back to the previous release on a native install](#go-back-to-the-previous-release-on-a-native-install).

#### Go back to the previous release on a native install

To undo an update on a native install, install the previous release, then restore the dump from before the update.

> [!WARNING]
> **Everything written to the database since the update is lost**, including the devices enrolled since then. A device
> that got the newer agent keeps it, because the agent refuses a downgrade.

Before you start:

- If an update stopped part way, run it again until it finishes. If it can't finish, look at what its runs printed:
  - If one of them printed `pg_dump written`, follow the steps below.
  - If none did, the update changed nothing in the install: the old release is still there, so there is nothing to go
    back from. If its server is stopped, start it with `sudo systemctl start mdmesh-server`. If the installer said the
    server lacks the new database password, do step 2 instead, and restore nothing.
  - Both hold only if every run was of 0.7.0 or later. An older installer put the new release in place before it wrote
    the dump: if one of the runs was older and stopped, don't go back. Get the update to finish instead.
- The restore needs PostgreSQL 15 or newer.

1. Find the dump from before the update, and note its name:

   ```bash
   sudo ls -lt /opt/mdmesh/backups/
   ```

   Its date must be that of the update. After one run of the newer installer, it is the newest dump. After several runs,
   counting those that stopped, it is the oldest dump written since the first of them. If no dump is from then, don't
   restore: an older dump also loses what was written before the update.
2. In your clone, install the previous release. It keeps the base URL and the port:

   ```bash
   sudo git checkout vX.Y.Z && sudo ./setup.sh --native -y
   ```

   Go on once it prints `MDMesh installed (native)`. If it stops at `Starting the server`, do step 3, then run this
   command again. If it stops earlier, fix what it names and run it again first.
3. Open a root shell with `sudo -i`, restore the dump from step 1 with the commands in
   [Restore a dump on a native install](#restore-a-dump-on-a-native-install), then leave the shell with `exit`. For
   `<dump-file>`, give the full path, `/opt/mdmesh/backups/` and the name. Go on only if the last line the commands
   print is `Restored.`; the list of dropped objects before it is expected.
4. If the previous release is 0.6.0 or later, check that this prints it (an older installer doesn't write the file):

   ```bash
   sudo cat /etc/mdmesh/installed-version
   ```

5. If the release you are leaving is older than 0.7.0, restart by hand each device that checked in after the update.
   Send it a command only once it has checked in again. If you go from 0.7.0 or later back to a release before 0.7.0,
   only the devices that checked in between steps 2 and 3 need this: the older server can have sent them commands before
   the restore. [Commands after a restore](#commands-after-a-restore) gives the reason, and says what else to expect
   from commands and devices.

Keep this order. The server brings the database up to its own release each time it starts, so a dump restored under the
newer release is upgraded again. Step 2 writes a dump too, each time it runs: that is not the one to restore.

#### Commands after a restore

A command that was still waiting for its device in the backup is sent again if it is less than an hour old, even if the
device already ran it. So a reboot or a lock sent just before an update can run a second time. A device that was wiped
and has enrolled again isn't wiped a second time: enrolling gave it a new record, without the old one's commands.

A device that enrolled after the backup isn't in the restored database, and the server refuses it: enroll it again.

**When the restored server runs 0.7.0 or later**, no device skips a new command, whatever its agent version. In one rare
case the console still shows a command as done though the device never got it: the connection dropped during its
delivery, and the device then repeated its result for an older server's command with the same number. If a 0.6.x server
sent commands after the backup was taken, check on the device itself that an important command, such as a wipe, ran.

**When it runs 0.6.x or older**, a device can skip a new command and report it done. The server numbers its commands on
from the backup, and an agent ignores a number it has already seen from a server before 0.7.0. So if an older server
sent commands after the backup was taken, restart the devices that were online then by hand (a Reboot from the console
can be skipped too), and send commands only once they have checked in again. Commands that 0.7.0 or later sent don't
count: their ids are different.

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

### Health checks

Docker installs have two unauthenticated probes for uptime monitors. Each answers `200 ok`, or `503` with a reason.
A trailing slash works too.

| Probe | `503` means |
|-------|-------------|
| `https://<host>/healthz` | `server unavailable`: the API server is stopped, starting, or erroring. This includes the minute or so an update takes. |
| `https://<host>/healthz/supervisor` | `supervisor unavailable`: devices and the console still work, but updates, `/recovery` and the `/files/agent.apk` mirror don't. |

No answer means the edge is down. For the database, `docker compose ps` shows whether `postgres` is healthy.

Native installs answer `404` on both paths, and one from before v0.3.2 answers with the console
([Older installs](#older-installs)). Point the monitor at `https://<host>/rest/public/name`. On the host, check
`curl -fsS 127.0.0.1:9000/healthz` or `systemctl is-active mdmesh-supervisor`.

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
self-signup API made before 0.3.8 ([Upgrading](UPGRADING.md#customers-you-didnt-create)), follow these steps once per
customer.

The SQL deletes the customer with its users, devices, configurations, applications, groups, uploaded-file records,
settings and plugin data, and the agent data of its devices. It keeps the customer's rows in `plugin_audit_log`, a
record of what the account did that nothing else reads.

The SQL runs in one transaction, so if any statement fails, nothing changes. It refuses customer 1.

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

## Settings

### Configuration reference

| Install | Where settings live | To apply a change |
|---|---|---|
| Docker | `.env`, in the install directory (template: [`.env.example`](../.env.example)) | `docker compose up -d` |
| Native | `/opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml` or `/etc/mdmesh/supervisor.env`, written by the installer | Pass the setting to `sudo ./setup.sh --native` in its environment |

#### What native re-runs keep

Later runs keep `BASE_URL`, `SMTP_*`, `LEGACY_DEVICE_API`, `PROXY_ADDRESSES`, `AGENT_ADDRESSES`, `GITHUB_REPO` and
`GITHUB_TOKEN` until you pass a new value. `HTTP_PORT` follows the port the install serves on, and `REPLACE_DATA`
applies to one run.

The rest of `supervisor.env` is rewritten on every run: only `GITHUB_REPO` and `GITHUB_TOKEN` survive a hand edit
there. A hand-edited `GITHUB_REPO` also needs `GITHUB_REPO_FROM=setting`, or the next run follows `origin` again.

#### Server

| Setting | Where | Default | Meaning |
|---------|-------|---------|---------|
| `BASE_URL` | `.env`; native: env or prompt → `ROOT.xml` | none | Public address of the server ([rules](#base-url-and-hostname-rules)). Open the console there to make enrollment QR codes: a code carries the address the console is open at, and Enroll warns when that isn't `BASE_URL`. |
| `AGENT_ADDRESSES` | `.env`; native env → `ROOT.xml` `agent.addresses` | empty: `BASE_URL` only | Up to 2 more addresses devices may use to reach this server, comma-separated ([more](#agent_addresses)). |
| `HTTP_PORT` | native env | current port; fresh install `8080` | Tomcat's HTTP port. |
| `REPLACE_DATA` | native env | asks; `-y`: keep | `yes` erases existing data on a re-run, after a dump to `/opt/mdmesh/backups/`. |
| `DB_PASSWORD`, `HASH_SECRET` | `.env`; native: `ROOT.xml` | generated | Don't change them: the database keeps its original password, and a new `HASH_SECRET` breaks devices running the legacy launcher (MDMesh agents don't use it). |
| `SERVER_JWT_SECRET` | `.env`; native: `ROOT.xml` `jwt.secretkey` | generated | API token signing key ([details](#api-signing-key-jwt)). |
| `SERVER_JAVA_OPTS` | `.env` (native: `JAVA_OPTS` in a `systemctl edit mdmesh-server` drop-in) | empty | Extra JVM flags, e.g. `-Xmx1g`. The server always adds `-XX:-UseBASE64Intrinsics` after them (CVE-2026-114938, OpenJDK). A quick start set up before v0.3.2 needs a line in its compose file first ([Older installs](#older-installs)). |
| `LEGACY_DEVICE_API` | `.env`; native env → `ROOT.xml` | `0` | `1` turns the legacy launcher's device routes back on ([more](#legacy_device_api)). |
| `SECURE_ENROLLMENT` | `.env`; native: always `0` | `0` | Legacy launcher setting. Leave it at `0`: `1` blocks agent downloads. |
| `SMTP_HOST`, `SMTP_PORT` | `.env`; native env → `ROOT.xml` | empty, `25` | Mail server for [kiosk alerts](#kiosk-alerts). Empty host: no email. |
| `SMTP_FROM` | same | `mdm@<hostname>` (Docker), `mdm@localhost` (native) | Sender address. |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | same | empty | Mail login. |
| `SMTP_SSL`, `SMTP_STARTTLS` | same | `false` | `SMTP_SSL=true` for port 465, `SMTP_STARTTLS=true` for 587. |
| `PROXY_ADDRESSES` | native env → `ROOT.xml` `proxy.addresses` | empty | Reverse proxies on other hosts whose `X-Forwarded-For` the server believes, comma-separated ([details](#the-client-address)). |

The Docker wizard also writes these:

| Setting | Written for | See |
|---|---|---|
| `SITE_ADDRESS`, `ACME_EMAIL`, `TUNNEL_TOKEN` | The hosting mode you choose | [DEPLOY](../DEPLOY.md#which-install-is-for-me) |
| `MDMESH_BIND`, `TRUSTED_PROXIES`, `MDMESH_ORIGIN_TLS` | Behind your own proxy | [DEPLOY, Behind your own proxy](../DEPLOY.md#3-behind-your-own-proxy) |
| `MDMESH_SITE_DIR` | The `site.d` directory of your own edge rules | [Your own edge rules](../DEPLOY.md#your-own-edge-rules) |

You set `EDGE_ACCESS_LOG` and `EDGE_ACCESS_LOG_DAYS` yourself: they turn on the edge's [access log](#access-log) and
set how long it is kept.

##### AGENT_ADDRESSES

`BASE_URL` always counts as one of the addresses, so list at most 2 more. Write an international name in its `xn--`
form. An entry that isn't an address, or more than 3 addresses in all, stops the server from starting.

Each address is as sensitive as `BASE_URL`: remove one before you lose control of its name. Devices don't use the list
yet.

##### LEGACY_DEVICE_API

The legacy launcher (`com.hmdm.launcher`) is the app devices ran before the MDMesh agent, and some may still run it.
Launcher devices need a configuration that no MDMesh agent device uses and no agent enrollment code enrolls into. In
any other, the launcher gets an error. A code without a configuration enrolls into the default one for new devices, so
that one counts too.

The routes answer requests for an agent device with the launcher's device-not-found error.

##### Kiosk alerts

When too many wrong exit PINs lock a device's kiosk exit (agent 0.3.6 or later), the server emails the users of that
device's customer who have an email address, may edit devices (or are super-admins) and can see the device (all
devices, or one of its device groups).

At most one alert per device, and ten per customer, per hour. This needs `SMTP_HOST`; without it the lockout only
shows in the device's events.

#### Email on native installs

Keep the password off the command line, where `ps` and shell history would show it:

```bash
read -rs SMTP_PASSWORD && export SMTP_PASSWORD     # type it; nothing is echoed
sudo --preserve-env=SMTP_PASSWORD SMTP_HOST=smtp.example.com SMTP_PORT=587 SMTP_STARTTLS=true SMTP_USERNAME=mdm \
  ./setup.sh --native
unset SMTP_PASSWORD
```

Later runs keep these settings unless you pass them again. An empty value clears a setting. `SMTP_PORT` must be a
number, and `SMTP_SSL` / `SMTP_STARTTLS` take `true`/`1` or `false`/`0`.

#### Updater (supervisor)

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

##### HEALTH_TIMEOUT

An update whose new server doesn't answer in time is rolled back. The value is at least `30`. A smaller value, `0`
included, is ignored, and the supervisor's log says so: `0` doesn't mean "no limit".

Raise it when a release's database update may take longer on your data. The updater reads it from `.env` when an
update starts, so adding a line there is enough. Supervisors before 0.6.0 ignore it ([Upgrading](UPGRADING.md#v060)).

##### GitHub token

Use a read-only token, either fine-grained with **Contents: read** on the repo or classic with `repo` scope. On
native, the `mdmesh` user can read it.

Pass it once, off the command line. Later runs keep it (and `GITHUB_REPO`) until you pass a new value, or
`GITHUB_TOKEN=` to remove it:

```bash
read -rs GITHUB_TOKEN && export GITHUB_TOKEN
sudo --preserve-env=GITHUB_TOKEN ./setup.sh --native     # add GITHUB_REPO=owner/repo before ./setup.sh if you use one
unset GITHUB_TOKEN
```

### Base URL and hostname rules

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

### Access log

On Docker installs, the edge can log every request it answers; a native install has no edge. The log holds the time,
the client's address (as the edge believes it, [The client address](#the-client-address)), the method and URL, the
status, the size, how long it took and the user agent.

The access log also holds requests the server's logs never see: those the edge answers itself, such as a request
[your own edge rules](../DEPLOY.md#your-own-edge-rules) refuse, and those for the recovery page and updates.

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

## Networking and security

### Device public address

A device page shows the public IP the device last checked in from. The server reads it from a header only when the
request comes from a loopback or private address, which it takes to be your proxy. From such a peer, the server takes,
in order:

1. `CF-Connecting-IP`, which Cloudflare sets.
2. Otherwise the **last** `X-Forwarded-For` entry, the one your proxy added. Earlier entries are whatever the device
   sent.
3. Otherwise the peer's own address.

A value that isn't an IP address is ignored. A request from any other address is recorded at that address.

#### On Docker

Caddy sets these headers. It sends the server one `X-Forwarded-For` value, its own view of the client, and drops any
`CF-Connecting-IP` a device sends.

| Hosting mode | Where Caddy takes the client's address from |
|---|---|
| Cloudflare | cloudflared's `CF-Connecting-IP`. The mode publishes no ports, so devices reach Caddy only through the tunnel. |
| Own domain, and the dev stack | The connection itself: nothing a device sends is believed. |
| Behind your own proxy | `X-Forwarded-For`, read from the right, only when your proxy sent the request ([more](#behind-your-own-proxy)). |

Caddy knows the Cloudflare mode from `COMPOSE_PROFILES=cloudflare` in `.env`, which the installers write. On quick
starts from before v0.3.5, Caddy looks for the `cloudflared` container instead, unless you add a line
([Older installs](#older-installs)).

##### Behind your own proxy

Your proxy is an address in `TRUSTED_PROXIES`, or `host` for one on the same machine. From anyone else, the request's
own address counts ([DEPLOY, Behind your own proxy](../DEPLOY.md#3-behind-your-own-proxy)).

#### On a native install

Tomcat's port (`HTTP_PORT`, default `8080`) serves plain HTTP on every network interface. Keep it reachable only by
your proxy.

A device on a private network that reaches Tomcat's port directly is trusted like a proxy, so it can set its own
address.

Either firewall the port, or bind it to loopback. To bind it, in `/opt/mdmesh-tc/conf/server.xml`, add
`address="127.0.0.1"` to the HTTP connector, after `protocol="HTTP/1.1"`, then run `systemctl restart mdmesh-server`.
Installer re-runs keep it there.

#### Set the headers at your proxy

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

##### Why overwrite the headers

The server reads the last `X-Forwarded-For` entry, so a proxy that appends still gets the right address recorded.
Overwriting leaves a device nothing to set.

Inherited code reads `X-Real-IP` from a proxy on the same host (or one listed in `proxy.addresses`): the IP
allowlists `ui.allowed.address` and `device.allowed.address`, and the audit log. An allowlist blocks a request whose
`X-Real-IP` isn't an IP address.

When the proxy sends no `X-Real-IP`, the audit log takes the last `X-Forwarded-For` entry, as the sign-in limit does.

### Sign-in limits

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

#### During an attack

- Sign in from a browser or an address you signed in from before. Each limit lifts by itself as failures age out of
  its window: a new browser on a new address waits until the attack has paused for 15 minutes.
- A restart clears every limit at once (`docker compose restart server`; native: `systemctl restart mdmesh-server`).
  It also forgets the known addresses, which become known again at their next sign-in. Known-browser cookies stay
  valid.
- API clients: keep the `MDMESH_SIGNIN` cookie from a sign-in and send it with the next one (for example
  `curl -c jar -b jar`), or sign in from the same host each time.

Every attempt, refused or not, first looks the login up in the database. The limit doesn't shield the database from a
flood of requests; a rate limit at your proxy does.

#### What is limited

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

#### The key that signs the cookies

Every completed sign-in, console or API, sets a cookie that names the account: `MDMESH_SIGNIN`, HttpOnly,
SameSite=Strict, sent only to `/rest/public`, for 30 days, and Secure when `BASE_URL` is https.

The cookies are signed with a key derived from the API signing key (`jwt.secretkey`, see
[API signing key](#api-signing-key-jwt)) with HMAC and a fixed label. They stay valid across restarts and upgrades.

Changing the API signing key (a new `SERVER_JWT_SECRET`, `docker compose down -v`, or a new `jwt.secretkey`) makes
every cookie invalid, as it signs out every API client. A server with no `jwt.secretkey` of at least 32 characters (a
dev setup from source) uses a key of its own process, logs a warning, and forgets every browser when it restarts.

#### The client address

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
only. Set the header as in [Device public address](#set-the-headers-at-your-proxy).

##### A CDN or another proxy in front of Docker's Caddy

This covers Cloudflare's proxy in own-domain mode, or a load balancer. Caddy believes `X-Forwarded-For` only from the
addresses in `TRUSTED_PROXIES`, by default none. Without them, Caddy reports the CDN as the client, and every client
shares one address.

The Cloudflare tunnel mode needs none of this: Caddy reads cloudflared's `CF-Connecting-IP` there. Behind your own
proxy, `TRUSTED_PROXIES` names your proxy instead, and a CDN in front of it is your proxy's to read: see the notes in
[DEPLOY, Behind your own proxy](../DEPLOY.md#3-behind-your-own-proxy).

An install set up before v0.3.9 may need a line in its compose file first ([Older installs](#older-installs)). Add the
CDN's ranges, space-separated, to `.env` in the install directory, then run `docker compose up -d caddy`:

```bash
TRUSTED_PROXIES="173.245.48.0/20 103.21.244.0/22 2400:cb00::/32"
```

That line is an example: for Cloudflare, list every range on <https://www.cloudflare.com/ips/>, and update the list
when Cloudflare changes it.

##### IPv6 clients of a Docker own-domain install

Docker's networks are IPv4-only by default. A client that connects to the host over IPv6 then reaches Caddy through
Docker's port proxy, from the network's gateway address (such as `172.18.0.1`). Caddy and the server see every IPv6
client as that one address, and all of them share one address limit. Nothing logs this.

If your domain has an AAAA record, either turn on IPv6 for the stack's network (Docker's
[IPv6 guide](https://docs.docker.com/engine/daemon/ipv6/)), or remove the AAAA record so clients use IPv4. The
Cloudflare tunnel mode is not affected.

### Enrollment under load

Each enrollment is one database transaction. It waits for its code's lock (and, on an install with several customers
and a device limit, the customer's), at most 15 s. Meanwhile it holds one of the server's 30 database connections.

A burst on one code, such as a batch of devices switched on together, runs one enrollment at a time. Past 8 at once
per code, the server answers the rest "try again" at once, and the agents retry with backoff.

That limit is per server instance: with several behind a load balancer, each allows 8 per code. Nothing is kept from
an enrollment that had to retry.

#### Enrollment key

An agent that enrolls with an attempt id (MDMesh agent 0.5.0 and later) gets a device secret derived from that attempt
with a key only the server has. Deriving it this way gives every retry of one enrollment the same secret, so a late
duplicate of a request can't lock a device out.

The key is 32 random bytes the server makes the first time a device enrolls. It is kept in the database (table
`agentEnrollmentKey`, one row) and in its backups, and in no setting, file, log or API answer.

#### Rotate the enrollment key

Delete the row in the `agentEnrollmentKey` table and restart the server. Devices already enrolled keep working. A
device still inside its 24 h retry window gets a secret derived with the new key on its next retry, or recovers it on a
refused check-in.

### Agent APK trust chain

`setup.sh` and the native installer trust a release's agent APK only after three checks pass:

1. Its `manifest.json` verifies with `minisign` against `release/minisign.pub`.
2. The manifest names that same release.
3. The APK matches the manifest's SHA-256.

Then they put the APK's checksum in the enrollment QR. The native installer also hosts the APK at `/files/agent.apk`.
It fetches the checkout's own release, or the latest when that isn't published; the updater does the same and keeps
serving it.

#### When a check fails

If a check fails, or `minisign` is missing, the install still completes and prints the reason. For `setup.sh`, a
missing `python3` or `curl` has the same effect. Re-run once the check passes.

Until then, the QR keeps the agent an earlier run verified, since the supervisor keeps serving it. setup.sh takes its
checksum from `.env`, and the native installer from the supervisor's kept signed manifest (from 0.6.0 on, checked again
with `minisign`).

With nothing to keep, the console keeps its debug enrollment defaults: the debug agent's package
(`com.mdmesh.agent.debug`) and its signing checksum. Phones then can't enroll with the release agent from that QR.

When setup.sh runs as root on Debian/Ubuntu, it installs `minisign` itself; otherwise it uses the copy inside the
supervisor image.

### Security notes

| Area | What MDMesh does |
|---|---|
| Secrets | Each install generates its own secrets. `.env` is mode 600. |
| Legacy and push | The legacy launcher endpoints are off by default (404). MQTT push is off; agents are woken over a WebSocket. |
| Passwords | Setting a password ends that account's other sessions and API tokens. Password reset links work once, for 24 hours. |
| Sessions | The console session cookie is `SameSite=Lax`, and `Secure` when `BASE_URL` is https. |
| Sign-ins | Failed sign-ins are limited per address and per account ([Sign-in limits](#sign-in-limits)). |
| Headers | Responses carry no-framing, `nosniff`, `Referrer-Policy` and, on https, HSTS headers. A request path with a `;` or an encoded separator or dot is refused (400). |

#### Transport

Traffic uses TLS: on Docker through Cloudflare, Caddy or your own proxy, on native through your own proxy. Docker
never publishes the database and server ports.

Behind your own proxy, the hop from it to MDMesh's edge is plain HTTP unless `MDMESH_ORIGIN_TLS=1`
([DEPLOY](../DEPLOY.md#3-behind-your-own-proxy)).

Give devices an `https://` server address. With a plain `http://` one, the agent can't reach the server on Android 9
and later, and on Android 7.0 to 8.1 its traffic goes unencrypted.

#### First sign-in

The admin must set a new password at first sign-in. A database the server created without an installer run has an
admin no password works for (since 0.6.5), until an installer (or `scripts/dev-seed.sh`) sets one.

#### The updater

The supervisor mounts the Docker socket, so it is trusted. It acts only on minisign-verified manifests, and runs only
the images they pin by digest.

It checks for updates, applies them and switches automatic updates only for the session of an admin who may update: a
super-admin, or the org admin of a single-customer install. Roll back also takes the recovery token. The status shows
its details only to signed-in users or with the token.

Apply and rollback only recreate `server` and `caddy`.

#### Enrollment codes

Enrollment codes are stored hashed. A code for a batch enrolls devices for anyone who has it until it expires or its
devices are used up.

If one is shared further than meant, use **Stop all codes** on the Enroll page (or
`POST /rest/private/agent/v1/token/revoke-all`). Every code of the customer that still works stops, and enrolled
devices stay enrolled.

The server log names the token that enrolled each device, and logs each refused enrollment with its reason: unknown,
expired, used up or stopped code, never the code itself. The audit log records making and stopping codes.

#### Native installs

- Tomcat and the supervisor run as the unprivileged `mdmesh` user, which can read `GITHUB_TOKEN`
  ([use a read-only one](#github-token)).
- The installer and uninstaller use the `postgres` superuser only to create, alter or drop the role and database.
  All other database work runs as the `mdmesh` role. Your shell's `PGHOST` and similar variables are ignored.
- The installer stops if the `mdmesh` user has crontab or `at` jobs. Inspect them (`crontab -l -u mdmesh`, `atq`),
  remove them (`crontab -r -u mdmesh`, `atrm <id>`), then re-run.

#### API signing key (JWT)

This key signs tokens for REST API clients (`/rest/public/jwt/login`); the console uses a session cookie. The key is
generated once and kept, so tokens survive restarts and upgrades. Changing it also makes every browser and API client
new to the [sign-in limits](#the-key-that-signs-the-cookies).

| Install | Where the key is kept |
|---|---|
| Docker | The server's data volume, `/opt/mdmesh/jwt.secret`, so `docker compose down -v` deletes it and API clients have to sign in again. To pin a key, set `SERVER_JWT_SECRET=<output of openssl rand -hex 64>` in `.env`; it takes priority over the file. A quick start set up before v0.3.2 needs a line in its compose file first ([Older installs](#older-installs)). |
| Native | `jwt.secretkey` in `ROOT.xml`, kept across re-runs. |

The key must be hex, a multiple of 4 characters, and at least 128 long. The Docker server refuses to start with any
other `SERVER_JWT_SECRET`, and the native installer replaces an invalid `jwt.secretkey`.

## Older installs

Updates don't change your `docker-compose.yml`, so an install set up by an older release may need a line added by
hand. Add each line under the named service's `environment:` in `docker-compose.yml`, indented like the lines there.

| Set up before | Service | Line to add | For |
|---|---|---|---|
| v0.3.2, quick start | `server:` | `JAVA_OPTS: ${SERVER_JAVA_OPTS:-}` | [`SERVER_JAVA_OPTS`](#temporary-debug-log) |
| v0.3.2, quick start | `server:` | `JWT_SECRET: ${SERVER_JWT_SECRET:-}` | [`SERVER_JWT_SECRET`](#api-signing-key-jwt) |
| v0.3.5, quick start | `caddy:` | `COMPOSE_PROFILES: ${COMPOSE_PROFILES:-}` | Caddy knowing the [Cloudflare mode](#on-docker) |
| v0.3.9 | `caddy:` | `TRUSTED_PROXIES: ${TRUSTED_PROXIES:-}` | [A CDN in front of Caddy](#a-cdn-or-another-proxy-in-front-of-dockers-caddy) |
| 0.7.0, quick start | `caddy:` | `EDGE_ACCESS_LOG: ${EDGE_ACCESS_LOG:-0}` | The [access log](#access-log) |
| 0.7.0, quick start | `caddy:` | `EDGE_ACCESS_LOG_DAYS: ${EDGE_ACCESS_LOG_DAYS:-30}` | How long the [access log](#access-log) is kept |

To see whether a line is there, grep for its variable, such as `grep TRUSTED_PROXIES docker-compose.yml`.

An install upgraded from v0.2.1–v0.3.x may still have `/opt/mdmesh/log4j-mdmesh.xml` and `/opt/mdmesh/logs/`. Both are
unused and safe to delete.

Older native installs:

- One from before v0.3.2 serves the console on the health-check paths until you [re-run the
  installer](UPGRADING.md#native-installs).
- A pre-0.2.9 install that ran Tomcat as root may need `--no-backup` to uninstall, when `ROOT.xml` is gone or
  unreadable.

### Audit records after 0.5.1

After an upgrade to 0.5.1, the server scrubs the audit records older releases stored, in the background
([UPGRADING](UPGRADING.md#v051)). After an error it tries again later, waiting up to 5 minutes.

A fatal JVM error (out of memory) stops the scrub until the next restart, logged at ERROR as "Audit record scrub
stopped". After the restart, it goes on from where it stopped.

After running 0.5.0 again without restoring its backup, see [UPGRADING, v0.5.1](UPGRADING.md#v051) for the SQL that
makes the scrub take in what 0.5.0 wrote.
