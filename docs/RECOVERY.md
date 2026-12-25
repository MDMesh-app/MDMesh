# Backups and recovery

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · **Backups and recovery**</sub>

How to get an MDMesh server or its data back: after an update that failed, or from a backup. Find what happened, and
follow that section from its first line.

| What happened | Go to |
|---|---|
| A one-click update failed, or you want to undo it | [The recovery page](#the-recovery-page) |
| It said "could not start the old server" or "still unhealthy after the rollback". Restore no backup | [Start the old server](#restoring-by-hand) |
| **Roll back** refuses, and says why | [What a rollback does](#what-a-rollback-does) |
| You need an older one-click backup | [Restoring by hand](#restoring-by-hand) |
| The updater isn't reachable, or `/recovery` doesn't load | [Start the updater](#the-updater-isnt-reachable-after-an-update) |
| `./setup.sh` stopped at the build or the dump | [What state the install is in](#when-setupsh-stops-at-the-build-or-the-dump) |
| A native update was cut off part way | Run the same command again ([why](UPGRADING.md#what-carries-over)) |
| You have a dump, from `./setup.sh` or made by hand | [Restore on Docker](#restore-a-dump-on-docker) |
| You have a dump, from the native installer or uninstaller | [Restore on a native install](#restore-a-dump-on-a-native-install) |
| You moved to PostgreSQL 18 and want 0.6.x back | [Going back to 14](POSTGRESQL_18.md#going-back-to-14) |

**On this page:** [Recovery and rollback](#recovery-and-rollback) · [The recovery page](#the-recovery-page) · [The
updater isn't reachable after an update](#the-updater-isnt-reachable-after-an-update) · [What a rollback
does](#what-a-rollback-does) · [Restoring by hand](#restoring-by-hand) · [Backups and restore](#backups-and-restore) ·
[The dump setup.sh takes](#the-dump-setupsh-takes) · [When setup.sh stops at the build or the
dump](#when-setupsh-stops-at-the-build-or-the-dump) · [Back up by hand](#back-up-by-hand) · [Restore a dump on
Docker](#restore-a-dump-on-docker) · [Restore a dump on a native install](#restore-a-dump-on-a-native-install)

## Recovery and rollback

### The recovery page

With one-click updates (`APPLY_SUPPORTED=1`), `https://<host>/recovery` shows the update status and a **Roll back**
button. Signed in as an admin who can update, you need no token.

If the server is down, use the recovery token instead:

```bash
docker compose exec supervisor cat /backups/recovery.token
```

Other installs (`IMAGE_OWNER=local`, and native) get the [update commands](UPGRADING.md) instead of the button.
On native, open it on the host: `curl 127.0.0.1:9000/recovery`.

### The updater isn't reachable after an update

If Settings says the updater isn't reachable after an update, or `/recovery` doesn't load, start the supervisor. Run
this in the install directory:

```bash
docker compose up -d supervisor
```

If it doesn't stay up, read `docker compose logs supervisor`, and `supervisor-update.log` in the install directory.
That file holds the last run of the helper that updates the supervisor.

A failed supervisor update stays in Settings → Updates until a later one succeeds, even once you have fixed its cause.

### What a rollback does

A rollback, after a failed update or from **Roll back**:

1. stops `server`;
2. restores the database dump taken just before the update;
3. sets the image tags and `CURRENT_VERSION` in `.env` back to the old release;
4. starts the old `server` and `caddy`.

**Anything written to the database after the update is lost.**

**Roll back** undoes only the last one-click update, and only once. It changes nothing and says why when:

- that update already rolled back by itself, or **Roll back** already undid it;
- `./setup.sh` changed the version since;
- its backup is missing a file, or was taken before 0.6.3.

To restore an older backup, see [Restoring by hand](#restoring-by-hand). If the old server did not start after a
rollback, restore nothing: start it, as that section's first paragraph says.

If the restore fails, nothing changes: it runs in one transaction, and `.env` still matches the database.

`server` stays **stopped** on purpose, so the old version can't run on the wrong database.

Fix the cause, then press **Roll back** again; it reuses the same backup. psql's full output:

```bash
docker compose exec supervisor cat /backups/<stamp>.restore.log
```

### Restoring by hand

If the last update or **Roll back** said "could not start the old server" or "still unhealthy after the rollback",
don't restore a backup. Its rollback already restored the database and `.env`, and the rule below would pick the
backup of the update before, losing everything written since.

Start the old server instead with `docker compose up -d server caddy`, and see why it stopped with
`docker compose logs server`.

Otherwise, from the install directory, list the backups, newest first, and the version that runs now:

```bash
docker compose exec -T supervisor sh -c 'cd /backups && for f in $(ls -t *.env); do echo "${f%.env}: $(tr "\n" " " < "$f")"; done'
grep '^SERVER_VERSION=' .env | tail -n 1
```

Pick a backup, and set `STAMP` to its name, the part before the colon:

- A backup taken from 0.6.3 on has an `UPDATED_TO` line: the update it undoes. Pick the newest one whose
  `UPDATED_TO` equals the `SERVER_VERSION` that runs now. An older one with the same `UPDATED_TO` comes from an
  earlier try of that update: restoring it loses what was written since.
- A newer backup with another `UPDATED_TO` comes from an update that stopped or rolled back, at the download for
  example. It was taken after the update you undo: don't restore it.
- A backup with no `UPDATED_TO` was taken before 0.6.3. Pick the one taken just before the update you undo, by its
  date.

Then restore it:

```bash
: "${STAMP:?set STAMP to the backup you picked, for example STAMP=20261204-101500}"
docker compose exec -T supervisor cat "/backups/$STAMP.env"   # the pre-update versions
docker compose stop server
docker compose exec -T supervisor cat "/backups/$STAMP.sql" \
  | awk -v q="'" '!set && $0 == "SET lock_timeout = 0;" { $0 = "SET lock_timeout = " q "60s" q ";"; set = 1 }
      $0 == "-- PostgreSQL database dump complete" { complete = 1 }
      { print }
      END { if (complete) print "COMMIT;\n\\echo Restored."
            else print "DO $$ BEGIN RAISE EXCEPTION " q "the backup is incomplete" q "; END $$;" }' \
  | docker compose exec -T postgres psql -X -q -v ON_ERROR_STOP=1 -o /dev/null -U mdmesh -d mdmesh \
      -c BEGIN -c "SET lock_timeout = '60s'" \
      -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = current_database() AND pid <> pg_backend_pid()" \
      -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public; GRANT ALL ON SCHEMA public TO PUBLIC" \
      -f -
```

Then:

```bash
# only if it printed Restored.: copy SERVER_VERSION, WEB_VERSION and CURRENT_VERSION from the .env snapshot above into .env
docker compose up -d --no-deps server caddy
```

Sign in to the console and turn automatic updates off (**Settings → Updates**) if they are on, or the updater can
install the newer release again. Then restart the updater, so it reads the restored version from `.env`:

```bash
docker compose restart supervisor
```

**What the restore does.** It ends other sessions, empties the database and loads the dump, all in one transaction,
and prints `Restored.` when it committed. Anything else (an error, or no `Restored.`) means nothing changed: the
database is as it was.

The restore gives up after 60 seconds without a lock.

**Keep the `awk` and the `DROP SCHEMA` line.** The `awk` sends the `COMMIT` only after a backup that ends like a
complete `pg_dump` (one cut short fails with "the backup is incomplete"), and it rewrites the dump's own
`SET lock_timeout = 0;`, which would remove that limit.

The `DROP SCHEMA` line is there because the dump's own DROPs only know the tables from before the update, and one the
update added that refers to them makes the restore fail.

## Backups and restore

Updates and the uninstaller dump the database first:

| Install | Who writes the dump, and when | Where it goes |
|---|---|---|
| Docker, one-click update | The updater, before each update. A rollback restores it. | [Recovery and rollback](#recovery-and-rollback) |
| Docker from source | `./setup.sh` (and so `--update`), before it moves the install to another version | `backups/pre-update-<time>-from-<version>.dump` in the clone |
| Native | The installer, before each upgrade | `/opt/mdmesh/backups/` |
| Native | The uninstaller | `/root` |

### The dump setup.sh takes

setup.sh dumps the database once the new images are built, with the command in [Back up by hand](#back-up-by-hand), and
starts a stopped postgres for it. In the dump's name, `<time>` is in UTC and `<version>` is the release the dump
belongs to. The dumps are readable by their owner only, and they stay until you remove them.

If the old server is running, it keeps running until `up` replaces it, so what it writes after the dump is not in the
dump. After `scripts/pg-upgrade-18.sh` the stack is stopped, and stays so until `./setup.sh` gets through.

A checkout without a release tag takes no dump: make one by hand.

### When setup.sh stops at the build or the dump

setup.sh stops before it changes the install when:

- the build fails (then it takes no dump);
- postgres doesn't start, or the dump fails;
- `backups/` has less free space than the database takes. Free some, or make `backups` a link to a directory on a
  larger disk.

The install is still on its version, and `.env` still names it. Only the clone has moved (to the new release, after
`--update`). Run `./setup.sh` again once fixed, or `git checkout -` to go back to the code the install is on.

### Back up by hand

On Docker, at any time:

```bash
docker compose exec -T postgres pg_dump -U mdmesh -Fc mdmesh > mdmesh-pre-upgrade.dump
```

### Restore a dump on Docker

To go back to it, follow these steps in order. For one of setup.sh's dumps, use its `backups/…` file in place of
`mdmesh-pre-upgrade.dump`.

> [!WARNING]
> **From 0.7.0 or later back to 0.6.x, don't use these steps** if the database has moved to PostgreSQL 18. 0.6.x runs
> PostgreSQL 14 on its own volume, so it would not see what step 2 restores. Follow
> [Going back to 14](POSTGRESQL_18.md#going-back-to-14) instead.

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

### Restore a dump on a native install

**Native.** The installer writes a dump before each upgrade, and the uninstaller writes a final one. Both print the
command below next to the dump.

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
