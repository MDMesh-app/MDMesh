# How updates work

<sub>[← README](../README.md) · [Updating](UPDATING.md) · **How updates work** · [Version notes](UPGRADING.md)</sub>

What an update checks, changes, backs up and keeps, for each kind of install. To update a server, start at
[Updating](UPDATING.md).

The **supervisor** offers only GitHub releases whose signed manifest verifies. On quick-start installs it also applies
them: it backs up the database, then rolls back if the new version fails its health check (from 0.6.0's updater on,
the edge must also stay up) ([settings](SETTINGS.md#updater-supervisor)).

## When an update skips a security fix

Say this server runs 0.5.0, 0.5.1 fixed a security issue, and 0.6.0 is on offer. The console says so in amber:

- the sidebar and Overview cards say the update "includes security fixes from 0.5.1 that this server is missing";
- the Settings list marks Updates "Security fixes";
- Settings → Updates names the releases and links their notes.

The list is the signed manifest's `securityReleases` (every release whose changelog has a Security section), read only
from a manifest that verified; the supervisor reports the skipped ones as `missedSecurity` in `/update/status` (signed
in, or with the recovery token).

Installing the offered release brings those fixes. It needs a 0.5.0 or later supervisor and releases from 0.5.0 on, so
a 0.4.x server sees no warning on its way to 0.5.0.

## Quick-start installs

### What an update runs

An update runs exactly the images its signed manifest names: from 0.5.0 the supervisor pins `SERVER_VERSION` and
`WEB_VERSION` in `.env` to their digests (`0.5.0@sha256:…`).

A release whose manifest pins no digests, or pins them under another owner than `IMAGE_OWNER` (a fork's install
following upstream releases), is refused with that reason, and nothing changes.

The quick start pins them the same way from the first install, `SUPERVISOR_VERSION` included. `CURRENT_VERSION` names
the release.

### The supervisor updates too

From 0.7.0, an update moves the supervisor too. Once the new server is healthy, the update pins `SUPERVISOR_VERSION`
in `.env` to the release's supervisor by digest (`0.7.0@sha256:…`).

The supervisor then starts a short-lived helper container, `<project>-supervisor-update` (`mdmesh-supervisor-update`
on a quick start), which recreates the supervisor on that pin. `/recovery` is down for a few seconds meanwhile.

If the new supervisor doesn't start, the helper puts the previous one back, and Settings → Updates says why. The
helper writes what it did to `supervisor-update.log` in the install directory.

A plain version you set in `SUPERVISOR_VERSION` by hand is left alone. Bump it yourself, then run
`docker compose up -d supervisor` in the install directory.

After a one-click update, the next `docker compose up -d` or `./setup.sh` on the host restarts the supervisor once, on
the same version. The host's Docker Compose and the one in the supervisor image record the same settings differently.

The helper is tested with Docker Engine on Linux. It is untested on Docker Desktop and with rootless Docker.

## From-source Docker installs

### What `--update` does

`--update` looks up the release tags, checks the newest release's signed manifest (as the quick start does, with the
clone's `release/minisign.pub`) and that the commit it names is the one the tag points to. Then it fetches and checks
out that commit and runs that release's setup.sh.

- A newest tag whose release isn't published yet (GitHub answers 404) is skipped, saying so. Over an install it never
  goes below the release the clone is on, and it tries at most the 5 newest tags.
- If GitHub can't be reached (a timeout, DNS, TLS or a server error, each retried twice), it stops and changes nothing.
- It also stops on a manifest that doesn't verify (or, from before 0.5.0, names no commit) and on local changes.

### The backup before an update

From 0.6.0, setup.sh dumps the database to `backups/` in the clone before it moves the install to another version, after
it builds the new images. It stops before it changes the install when the build or the dump fails, with the clone left
on the new release and `.env` still naming the version that runs
([where the dumps go, what to do then, and how to restore one](RECOVERY.md#backups-and-restore)).

The update to 0.6.0 is the first that takes this dump: it is 0.6.0's setup.sh that runs it.

### When setup.sh refuses to build

With a registry `IMAGE_OWNER`, one-click Update and rollback work as on the quick start, and setup.sh refuses to
build in two cases:

- **Older checkout.** The checkout is older than the running `CURRENT_VERSION`, for example
  `running 0.4.0, checkout is 0.3.1 — run ./setup.sh --update, or re-run with --allow-downgrade`. Run `./setup.sh --update`.
  `--allow-downgrade` runs the older code on purpose, against the current database, which is not rolled back.
- **No version.** setup.sh can't read a release tag (a source tarball, or tags not fetched). Build from a tagged
  checkout, or pass `--allow-downgrade`. setup.sh then keeps the versions in `.env`; on a fresh install that is
  `0.0.0`, so every release shows as an update.

## Native installs

### What an update shows and keeps

Over an install, `--update` asks nothing. It shows `MDMesh · native update, <from> → <to>` and keeps the data, the
base URL and the port, as `-y` does.

`<from>` is the release the install runs, as the install recorded it (`/etc/mdmesh/installed-version`, or for installs
from before that record `CURRENT_VERSION` in `supervisor.env`), never the release the clone is on; `?` when it has
neither. After a rollback with the installer of a release before 0.6.0, the record still names the newer release until
the next run; that is cosmetic.

From 0.5.0 it still asks once, because 0.5.0's `--update` doesn't tell the installer it is an update: it shows
`This host runs v<from>; this clone is on v<to>` under its title. Add `-y` to skip the questions. If you answer no
there, the install is unchanged but the clone is already on the new release: run `sudo ./setup.sh --update --native`
again to finish.

### A run without `--update`

Run without `--update` (`sudo ./setup.sh --native`), the installer asks you to type `yes`, then for the base URL and
the port, then to choose **Keep** (the default) or **Erase** (type `ERASE`). Keep runs migrations and leaves all data
and the enrollment secret alone. Erase starts from an empty database.

### The backup before an update

Every run over existing data, Erase included, stops the server and writes a `pg_dump` to `/opt/mdmesh/backups/`
([restore](RECOVERY.md#backups-and-restore)) before it changes the install. If the backup fails, nothing is updated or
erased, and the server is started again if it was running (the installer says so when it isn't). The updater supervisor
stays stopped until a re-run finishes. Fix the cause, such as a full disk, and run the installer again.

### What carries over

- **Base URL:** kept from the last run (`base.url` in `ROOT.xml`). An interactive run offers it as the default, and
  `--update` and `-y` use it, even when it is `http://`. Set `BASE_URL` to change it; a new `http://` one also needs
  `MDMESH_ALLOW_HTTP=1` ([why](SETTINGS.md#native-installer-options)).
- **Unattended (`--update`, `-y`):** never erases unless you set `REPLACE_DATA=yes`. It keeps the current port unless you set
  `HTTP_PORT`.
- **Interrupted run:** run the same command again. It picks up where the last run stopped.
- **Tomcat:** an update brings `/opt/mdmesh-tc` up to the release's Tomcat, downloaded from `archive.apache.org` before
  the server or its data change; a host that can't reach it stops there. Its `conf/`, `logs/`, `bin/setenv.sh` and any
  jars you added are kept. A tree without `bin/catalina.sh` (an extraction that never finished) gets the release's `conf/`.
- **Going back with an older release's installer:** follow
  [Go back to the previous release on a native install](RECOVERY.md#go-back-to-the-previous-release-on-a-native-install),
  which also puts the database back. Tomcat stays on the newer version, which older releases run on too.
- **Settings:** SMTP, `LEGACY_DEVICE_API`, `PROXY_ADDRESSES`, `AGENT_ADDRESSES`, `GITHUB_REPO` and `GITHUB_TOKEN` carry over from earlier runs, Erase
  included. Pass one to change it; `GITHUB_TOKEN=` removes the token ([how](SETTINGS.md#updater-supervisor)). On the
  first upgrade from v0.3.1 or older they are still kept, but that run's agent APK download can't read the old
  settings file in time: pass `GITHUB_TOKEN` and `GITHUB_REPO` once more if that download needs them.

**Next:** [Backups and recovery](RECOVERY.md)
