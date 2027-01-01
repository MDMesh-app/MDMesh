# PostgreSQL 18

<sub>[← README](../README.md) · [Install](INSTALL.md) · [Updating](UPDATING.md) · [Operations](OPERATIONS.md) · **PostgreSQL 18**</sub>

From 0.7.0 the Docker stack runs PostgreSQL 18 (PostgreSQL 14, which earlier releases ran, reached its end of life in
November 2026). A new major version can't open an older one's data, so an existing install moves its database once,
with `scripts/pg-upgrade-18.sh`.

For a Docker install, a quick start or from source, that was set up before 0.7.0.

**On this page:** [What the move needs](#what-the-move-needs) · [What the script does](#what-the-script-does) · [What
the script doesn't move](#what-the-script-doesnt-move) · [Move a quick start to PostgreSQL
18](#move-a-quick-start-to-postgresql-18) · [Move a from-source install to PostgreSQL
18](#move-a-from-source-install-to-postgresql-18) · [If the script stops part way](#if-the-script-stops-part-way) ·
[Afterwards](#afterwards) · [Going back to 14](#going-back-to-14) · [Moving again after going
back](#moving-again-after-going-back) · [PostgreSQL on a native install](#postgresql-on-a-native-install) · [Why a dump
and restore](#why-a-dump-and-restore)

## What the move needs

Run the script in the install directory, as the user who runs `docker compose` there. It needs Docker Compose 2.3 or
newer, and free space on Docker's disk (where its volumes are, usually `/var/lib/docker`) of about 2.5 times the size of
the PostgreSQL 14 volume (measured on the 14 volume's disk).

## What the script does

The script:

1. checks the volumes, the compose file and the free space, and pulls the PostgreSQL 14 image the install ran and
   `postgres:18`, before it changes anything;
2. asks, then stops the stack (devices and the console are offline until the end: a few minutes for a small database);
3. dumps the database from the PostgreSQL 14 volume (`pgdata`) into `./pg-upgrade-18/`;
4. restores it into PostgreSQL 18 in a new volume (`pgdata18`) and gives the database role the same password;
5. counts the rows of every table on both sides, and stops if any count differs (`pgdata18` is then removed and
   `docker compose start` starts the install on 14 as before), then marks `pgdata18` as moved;
6. on a quick start, moves the compose file's postgres service to `postgres:18` on `pgdata18`, with the release's
   check that keeps PostgreSQL 18 from starting on an unfinished or out-of-date `pgdata18` (the original is kept in
   `./pg-upgrade-18/`), then starts the stack.

While an update, **Roll back** or `./setup.sh` runs in the install, the script stops before it changes anything, and
they don't start while it runs. On a machine without `flock` (macOS) it can't tell, and says so.

The script never changes or removes the PostgreSQL 14 volume. Run it again and it says there is nothing to move.

## What the script doesn't move

Only the database role in `.env` (`DB_USER`) is carried over: a database with other roles of its own stops the
restore, and changes nothing, so move those by hand.

A database the postgres service keeps outside the volumes (a bind mount) is not the script's either: move it by hand
(`pg_dump` from 14, restore into 18 with its data mounted on `/var/lib/postgresql`); with PostgreSQL 18's data mounted
there, the script and `./setup.sh` leave it alone.

## Move a quick start to PostgreSQL 18

Quick-start installs keep running PostgreSQL 14 after the 0.7.0 update: updates never touch the database container.

Until the script has run, don't copy the `postgres` `image:` line of a 0.7.0 or later `docker-compose.release.yml`
into your compose file: PostgreSQL 18 does not start on the PostgreSQL 14 volume.

The script writes that line itself. If you changed the `image:` line by hand (to `postgres:14-trixie`, for example), the
script stops: put the line back as the release had it.

Move the database when you can be offline for a few minutes, after the update to 0.7.0 or later.

The block below downloads the script and the release's `docker-compose.release.yml` (whose postgres service the script
moves to) for the release in `.env`, checks the release's signed `manifest.json` against the release key, checks both
files against it, and only then runs the script. It needs `minisign` (`sudo apt-get install minisign`).

```bash
cd /path/to/install     # the directory with .env and docker-compose.yml
(
  V=$(sed -n "s/^CURRENT_VERSION=//p" .env); G=$(sed -n "s/^GITHUB_REPO=//p" .env)
  R=https://github.com/${G:-MDMesh-app/MDMesh}
  d=$(mktemp -d) || exit 1; trap 'rm -f -- "$d"/scripts/* "$d"/*.*; rmdir -- "$d/scripts" "$d"' EXIT
  mkdir "$d/scripts" || exit 1
  for f in manifest.json manifest.json.minisig; do
    [ -n "$V" ] && curl -fsSL -o "$d/$f" "$R/releases/download/v$V/$f" || V=
  done
  for f in docker-compose.release.yml scripts/pg-upgrade-18.sh; do
    [ -n "$V" ] && curl -fsSL -o "$d/$f" "$R/raw/refs/tags/v$V/$f" || V=
  done
  [ -n "$V" ] && minisign -V -m "$d/manifest.json" -P RWQbf0pIhddaWnDsFknIG4X325wHR05pUxEQJmuuQRdBlQm3zi8/Eqcd &&
    grep -qxF "  \"version\": \"$V\"," "$d/manifest.json" &&
    grep -qF "\"docker-compose.release.yml\": \"$(sha256sum "$d/docker-compose.release.yml" | cut -d' ' -f1)\"" "$d/manifest.json" &&
    grep -qF "\"scripts/pg-upgrade-18.sh\": \"$(sha256sum "$d/scripts/pg-upgrade-18.sh" | cut -d' ' -f1)\"" "$d/manifest.json" ||
    { echo "Not running pg-upgrade-18.sh: a download or check failed (see above). Nothing was changed." >&2; exit 1; }
  bash "$d/scripts/pg-upgrade-18.sh"
)
```

## Move a from-source install to PostgreSQL 18

`./setup.sh --update` to 0.7.0 stops with the command to run, before it backs up, writes or starts anything. Run
`scripts/pg-upgrade-18.sh`, then `./setup.sh` again: its backup before the update is then taken from the PostgreSQL 18
database.

(Running the script first, before any `./setup.sh`, works as well.) If the stack was started some other way
(`docker compose up -d`), the postgres container refuses to start next to the PostgreSQL 14 volume and logs why, and
the server waits for it: it never starts on an empty database.

## If the script stops part way

After an error, Ctrl-C or the machine going down, `pgdata18` has no mark: the postgres container won't start on it, and
running the script again starts the move over from the 14 volume.

The script removes a `pgdata18` only when that is its own unfinished move. If there is any other `pgdata18` with data in
it, or Docker can't say what the volumes hold, the script stops and changes nothing.

If the script stops after it has stopped the stack, it prints how to start the stack again: on a quick start
`docker compose start` (or `docker compose up -d`, as the message says); on a from-source install,
`docker compose start` while the old 14 container is still there, otherwise check out the release you ran before and run
`./setup.sh`.

The 14 volume keeps using its disk space until you remove it ([Afterwards](#afterwards)).

## Afterwards

Once the install has run well on 18 for a while, free the space the old volume and the dump take:

```bash
docker compose down && docker volume rm mdmesh_pgdata && docker compose up -d    # your COMPOSE_PROJECT_NAME_pgdata
rm -r pg-upgrade-18
```

(`down` without `-v`: the postgres container mounts the old volume read-only to check it, and compose creates an empty
one again, as on a new install.)

## Going back to 14

What was written since the move is not carried over.

Going back needs the PostgreSQL 14 volume (`pgdata`) with the data it had when you moved. If you have removed it
([Afterwards](#afterwards)), stay on the release you run now: 14 would start on an empty database.

If automatic updates are on, turn them off first (**Settings → Updates**), or they can install a newer release again.

**On a quick start**, bring back PostgreSQL 14:
`docker compose stop && cp pg-upgrade-18/docker-compose.yml.pg14 docker-compose.yml && docker compose up -d`.
This brings back only PostgreSQL 14: the server stays on 0.7.0 or later.

To go on to 0.6.x, then press **Roll back** on [the recovery page](RECOVERY.md#the-recovery-page). It undoes the last
one-click update with the backup taken before it, so what was written since that update is lost. Use Roll back only if
you have not updated since the move to PostgreSQL 18: a backup taken on 18 does not restore into 14.

If you have updated since, or if 0.6.x was more than one update ago, or Roll back refuses, follow [Restoring by
hand](RECOVERY.md#restoring-by-hand), but pick the newest backup from before the move to PostgreSQL 18 (by its date)
whose `SERVER_VERSION` is a 0.6.x release. It was taken on 14. Restore that one directly: what was written since is
lost.

**From source**, run `git checkout v0.6.x && ./setup.sh --allow-downgrade`, with the release you ran before.

From then on `pgdata18` is out of date: an 18 compose file's postgres container won't start on it, and the script
stops next to it, naming it.

## Moving again after going back

`pgdata18` still holds what was written on 18 before going back, and the script leaves that to you. To keep a copy,
dump it (`mdmesh_pgdata18` is your `COMPOSE_PROJECT_NAME_pgdata18`):

```bash
docker run -d --name pgdata18-copy --network none -v mdmesh_pgdata18:/var/lib/postgresql postgres:18  # or the pinned image
docker exec pgdata18-copy pg_isready      # again until it says "accepting connections"
(umask 077; docker exec pgdata18-copy pg_dump -U mdmesh -d mdmesh -Fc > pgdata18-before-going-back.dump)  # your DB_USER and DB_NAME
docker rm -f pgdata18-copy
```

Then remove it (`docker volume rm mdmesh_pgdata18`) and run the script again.

## PostgreSQL on a native install

Native installs use the distribution's PostgreSQL package and are not changed. To move one to a newer major, use the
distribution's tools (`pg_upgradecluster` on Debian and Ubuntu) after a [backup](RECOVERY.md#backups-and-restore).

## Why a dump and restore

The move is a dump and restore, not `pg_upgrade`: the official images hold one major version each, and a restore
builds every index anew under PostgreSQL 18 and its image's text sort order, where a copied data directory would keep
indexes sorted by the old image's rules.
