# Upgrading MDMesh

<sub>[← README](../README.md) · [Install](INSTALL.md) · **Upgrading** · [Operations](OPERATIONS.md) · [Structure](../STRUCTURE.md) · [Contributing](../CONTRIBUTING.md) · [Releasing](../RELEASING.md)</sub>

This page follows `main`, which can be ahead of the latest release: **Unreleased** holds the next release's notes.
For the release you update to, read the page at [its tag](https://github.com/MDMesh-app/MDMesh/tags).

| Install | Update with | One-click rollback |
|---------|-------------|--------------------|
| Quick start | **Update** in the console, or automatic updates | Yes, from `/recovery` |
| From source | `./setup.sh --update` (from 0.4.x, first [move to 0.5.0 once](UPGRADING_OLDER.md#v050)) | Only with a registry `IMAGE_OWNER` ([below](#from-source-docker-installs)) |
| Native | `sudo ./setup.sh --update --native` (from 0.4.x, first [move to 0.5.0 once](UPGRADING_OLDER.md#v050)) | No |

If an update failed, or you want to go back, see [Backups and recovery](RECOVERY.md).

Before you update, read the [version notes](#version-notes) for each release you are moving past.

Devices or configurations from the legacy launcher: [Moving from the legacy launcher](LEGACY_LAUNCHER.md) lists the
settings to set again.

**On this page:** [How updates work](#how-updates-work) · [Quick-start installs](#quick-start-installs) · [From-source
Docker installs](#from-source-docker-installs) · [Native installs](#native-installs) · [Agent
compatibility](#agent-compatibility) · [Version notes](#version-notes)

## How updates work

The **supervisor** offers only GitHub releases whose signed manifest verifies. On quick-start installs it also applies
them: it backs up the database, then rolls back if the new version fails its health check (from 0.6.0's updater on,
the edge must also stay up) ([settings](SETTINGS.md#updater-supervisor)).

If no update shows up, see the `[verify]` line in `docker compose logs supervisor` (native:
`journalctl -u mdmesh-supervisor`).

### When an update skips a security fix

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

The install's admin (a super-admin, or the org admin of a single-customer install) selects **Review update** on the
console's server-update card, then **Update server and console**. A failed update rolls back by itself.

### Automatic updates

**Automatic updates** (Settings, or `AUTO_UPDATE=1`) apply each release without a prompt.

Once `/backups/auto.json` exists (the Settings switch, or any failed or rolled-back update, creates it), it wins over
`AUTO_UPDATE`; change it in Settings. A release that failed, or that you rolled back from, is never applied
automatically again (`autoSkipped` in `/update/status`, signed in or with the recovery token). **Update** still applies
it by hand.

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

### On 0.4.x, get the 0.5.0 supervisor first

The supervisor you run decides whether updates are pinned, and how a rollback restores the database: one from before
0.5.0 applies the 0.5.0 update by tag and can't roll it back.

So on 0.4.x, get the 0.5.0 supervisor *before* you update ([v0.5.0](UPGRADING_OLDER.md#v050)); every update from then on
is pinned. If you set `SUPERVISOR_VERSION` yourself, see [v0.5.0](UPGRADING_OLDER.md#v050).

### Updating from 0.6.x

A supervisor from before 0.7.0 can't update itself. A one-click update to 0.7.0 moves the server and the console, and
only pins the new supervisor in `.env`. Settings → Updates then says the install runs an updater from before 0.7.0.

The 0.6.x supervisor pins the new one only when `SUPERVISOR_VERSION` in `.env` is empty, `latest` or a digest. A plain
version you set by hand stays as it is: bump it yourself before you start the supervisor.

Start the pinned supervisor once. The preferred way is to move the database to [PostgreSQL 18](POSTGRESQL_18.md) now:
its last step starts the whole stack, the new supervisor included. To move the database later, start only the new
supervisor now, in the install directory:

```bash
docker compose up -d supervisor
```

From then on, each update moves the supervisor too.

A from-source install that updated from the console starts the new supervisor with `./setup.sh --update`, once its
database is on PostgreSQL 18. A native install needs no step: `sudo ./setup.sh --update --native` restarts its
supervisor.

## From-source Docker installs

```bash
./setup.sh --update
```

`--update` moves the clone to the newest signed release tag and runs its setup.sh. The clone stays on a release tag, so
don't `git pull`.

`--update` needs `git`, `curl` and `openssl` 3.0+ (or an older `openssl` and `minisign`), and says which are missing
before it does anything (Debian/Ubuntu: `sudo apt-get install git curl openssl`); as root with `--native` it installs
them itself.

### What --update does

`--update` looks up the release tags, checks the newest release's signed manifest (as the quick start does, with the
clone's `release/minisign.pub`) and that the commit it names is the one the tag points to. Then it fetches and checks
out that commit and runs that release's setup.sh.

- A newest tag whose release isn't published yet (GitHub answers 404) is skipped, saying so. Over an install it never
  goes below the release the clone is on, and it tries at most the 5 newest tags.
- If GitHub can't be reached (a timeout, DNS, TLS or a server error, each retried twice), it stops and changes nothing.
- It also stops on a manifest that doesn't verify (or, from before 0.5.0, names no commit) and on local changes.

### From 0.4.x, or a clone ahead of the release

`--update` was added in 0.5.0: a clone from 0.4.x moves to 0.5.0 once with
`git fetch --tags && git checkout v0.5.0 && ./setup.sh --update` ([v0.5.0](UPGRADING_OLDER.md#v050)), whether it is on
`main` or on a release tag. Git refuses the checkout if it would overwrite local changes, and `--update` stops on any it
would carry along.

A clone that is on `main` and already has `--update` can be ahead of the newest release: over an install, `--update`
then stops rather than run older code. Wait for the next release and run it then, or pass `--allow-downgrade` to go to
the release now. A clone still on a release branch (`release/vX.Y.Z`, squash-merged into the release) is not ahead:
`--update` moves it on.

### The backup before an update

From 0.6.0, setup.sh dumps the database to `backups/` in the clone before it moves the install to another version, after
it builds the new images. It stops before it changes the install when the build or the dump fails, with the clone left
on the new release and `.env` still naming the version that runs
([where the dumps go, what to do then, and how to restore one](RECOVERY.md#backups-and-restore)).

The update to 0.6.0 is the first that takes this dump: it is 0.6.0's setup.sh that runs it.

Don't use `docker compose up -d --build` alone: only setup.sh updates `CURRENT_VERSION` and the image tags from the
checkout's release tag. Without a release tag, it keeps the old values and warns.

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

```bash
sudo ./setup.sh --update --native
```

From 0.4.x, move the clone to 0.5.0 once with
`sudo git fetch --tags && sudo git checkout v0.5.0 && sudo ./setup.sh --update --native`
([v0.5.0](UPGRADING_OLDER.md#v050)): 0.4.x has no `--update`.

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

### A run without --update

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

## Agent compatibility

Older agents keep working across server updates ([ADR 0009](adr/0009-agent-v1-contract-stability.md)). Updating the
server doesn't update agents; roll them out from **Settings → Agent rollout** (shown once an agent APK is
available).

Agent 0.4.0 speaks protocol 1.5: it applies a configuration's connectivity mode, which older agents ignore. It also
works with a 0.3.9 server.

Agent 0.5.0 speaks protocol 1.11. It:

- applies a configuration's Location services setting (1.6) and app permissions (1.7);
- resumes an enrollment whose answer was lost (1.9: it sends an enroll attempt id, and gets back the device it already
  created instead of a used-up code);
- draws a kiosk background image with its fit and focal point (1.10);
- takes **Clear PIN lockout** (1.11).

Older agents report Location services unsupported, can't apply app permissions (their devices show as out of sync
while a configuration has a rule), ignore the background image, and don't get Clear PIN lockout (the console disables
it for a device on an older agent, and the server holds it from older agents).

Agent 0.5.0 also works with a 0.4.0 server, which sends none of these and ignores the attempt id: an enrollment there
works as before but can't be resumed.

Agent 0.6.0 speaks protocol 1.12: after a long offline period it sends up to 500 kept events in a check-in and sends
again the ones the server didn't take, and it reports how many a full buffer dropped.

Agent 0.6.0 also works with a 0.5.x server, which takes the first 100 of a check-in's events: the agent then sends at
most 100 at a time ([VERSIONING](../proto/VERSIONING.md)).

Agent 0.7.0 speaks protocol 1.13: it blocks adding and removing accounts when a configuration says so, and reports
when a configured kiosk waits for the setup wizard. Older agents report the accounts setting unsupported.

A kiosk held for the setup wizard reports **Applied**, where agent 0.6.2 reported it deferred. Older servers and
consoles ignore the new report ([VERSIONING](../proto/VERSIONING.md)).

Downgrading the agent below 0.5.1 and upgrading again can bring back agent state removed meanwhile, such as a kiosk
exited or credentials cleared while the older agent ran.

## Version notes

### Unreleased

<details>
<summary>The next release's notes. Open them when you update to it or to one of its release candidates.</summary>

Update the server, then roll out agent 0.7.0 from **Settings → Agent rollout**. Older agents keep working
([Agent compatibility](#agent-compatibility)).

From 0.6.x, in this order:

1. Make configuration names unique within each customer (the check is below). Each install type's update stops on
   duplicate names.
2. Update the server:
   - **Quick start:** select **Update** in the console. Then start the new supervisor once
     ([Updating from 0.6.x](#updating-from-06x)), or move to PostgreSQL 18, whose last step starts it.
   - **From source:** run `./setup.sh --update`. It stops until the database is on PostgreSQL 18: run
     `scripts/pg-upgrade-18.sh`, then `./setup.sh --update` again ([PostgreSQL 18](POSTGRESQL_18.md)).
   - **Native:** run `sudo ./setup.sh --update --native`.
3. Roll out agent 0.7.0.

- **Updates move the supervisor too.** From 0.7.0, a one-click update ends with the release's supervisor running, with
  no command on the host. The update from 0.6.x to 0.7.0 is applied by the 0.6.x supervisor, which can't do that:
  afterwards, start the new one once ([Updating from 0.6.x](#updating-from-06x)).
- **A stalled update or Roll back now ends with an error.** Once the 0.7.0 supervisor runs, an update gets 30 minutes
  to download its images and 5 minutes to start the new server, and a rollback 30 minutes to start the old one (it may
  download its images again). Before, a stalled download or start stayed "running", and Update and Roll back were
  refused until the supervisor restarted. A download that runs out of time changes nothing, and the old server keeps
  running. On a slow link, run the two `docker pull` commands the error shows, then select **Update** again. The
  limits are fixed: `.env` has no setting for them.
- **Docker installs move to PostgreSQL 18, once, by hand.** PostgreSQL 14 is end of life. New installs start on 18;
  an existing one keeps running on 14 until you move it with `scripts/pg-upgrade-18.sh` (a few minutes offline).
  From source, `./setup.sh --update` stops before it changes anything until you have. See
  [PostgreSQL 18](POSTGRESQL_18.md).
- **Quick starts: the `postgres` image line is no longer copied by hand.** The v0.6.0 note below says to copy the
  `cloudflared` and `postgres` `image:` lines from the release's `docker-compose.release.yml` once a year. From 0.7.0
  that file's postgres line is PostgreSQL 18, which does not start on a PostgreSQL 14 volume: copy the `cloudflared`
  line only. `scripts/pg-upgrade-18.sh` writes the postgres line when it moves the database; once it has, a later
  release's `postgres:18.x` line can be copied again.
- **`/update/status` shows the details only to signed-in users.** Without a session it answers the running version and
  an update's progress, without errors, the rollback state or missed releases.

  A script or monitor that reads it without a session sends the recovery token in an `X-Recovery-Token` header. Read
  the token with `docker compose exec supervisor cat /backups/recovery.token`, or on a native install with
  `sudo cat /opt/mdmesh/supervisor/recovery.token`.
- **New: the edge's access log**, off until you turn it on ([OPERATIONS, Access log](OPERATIONS.md#access-log)). A
  quick start keeps the compose file it was set up with: on one from before 0.7.0, add the two `EDGE_ACCESS_LOG` lines
  ([Older installs](OPERATIONS.md#older-installs)) before you turn it on.
- **Bluetooth, USB storage, Wi-Fi settings, Screenshots and Factory reset: Not managed lifts a block.** To keep one of
  these settings blocked, choose Block, not Not managed.

  A block that an older agent kept after a switch to Not managed stays until you choose Allow. The exception is a
  device that updated before it received that configuration, or while that configuration still had a failed setting.
  Agent 0.7.0 lifts the block when it applies the configuration. On a device in kiosk, the Factory reset block stays
  until kiosk ends.
- **Apps with an APK per CPU now install the APK for each phone's CPU.** A 32-bit phone that gave up on such an app
  before the update isn't retried by itself: on its page, run **Install configuration apps**.
- **Going back to 0.6.x** keeps working: it ignores who sent a command, and commands it sends show *sender not
  recorded* after you update again. It also ignores the results of commands 0.7.0 sent, and its console shows those
  results as numbers (`12-1796197387000:done`). A command can run twice, or need a device restart first:
  [Commands after a restore](RECOVERY.md#commands-after-a-restore).
- **Kiosk devices with an unfinished setup wizard leave the kiosk after the agent update**, for 30 to about 45 minutes
  or until their third restart, then return by themselves (devices kiosked over the wizard by agent 0.6.1 or earlier,
  or 0.6.2).

  During the wait the device works as it does outside kiosk, except that a volume lock and the Safe Mode block stay:
  Android asks for permissions, the kiosk apps can be removed, and Factory reset follows the configuration.

  While setup reads unfinished, every restart, even after **Enter kiosk** or **Exit kiosk**, waits again. With an
  agent 0.6.2, its **deferred: setup wizard not finished** outcome stays until the next configuration change or agent
  update. While it does, a kiosk that is off reads **Waiting for setup to finish**, even once setup is done.
- **Configuration names must be unique within a customer before you update.** The rule ignores upper and lower case
  and spaces at either end. On a quick start, run this check before you select **Update**:

  ```sh
  docker compose exec -T postgres psql -U mdmesh -d mdmesh -c "SELECT customerId, string_agg(id || ': ' || name, ', ') FROM configurations WHERE customerId IS NOT NULL GROUP BY customerId, lower(btrim(name)) HAVING count(*) > 1"
  ```

  Rename all but one configuration in each row it prints, on **Configurations**. From source, `./setup.sh --update`
  runs the same check and stops until you have renamed them.

  The native installer runs the same check and stops too. It leaves the server running. If the server doesn't start
  after an update because of duplicate names, rename with SQL, then start it again:

  ```sh
  docker compose exec -T postgres psql -U mdmesh -d mdmesh -c "UPDATE configurations SET name = 'Kiosk 2' WHERE id = 31"
  ```

  On a native install, run the same `UPDATE` with `sudo -u postgres psql mdmesh`. The update stopped before
  configurations changed. Going back to 0.6.x keeps the rule: a 0.6.x save that breaks it fails with a general error.
- **What the update changes in the database.** Configuration names get a unique index per customer. Commands and
  enrollment codes get columns for who made them; earlier rows stay *not recorded*.

  Commands also get columns for Return to configured kiosk, and devices a column for when telemetry was last reported.
  Configurations get a column for blocking accounts (`modifyAccounts`); existing configurations leave accounts
  unmanaged.

  Devices and the configuration for new devices get a key to their configuration (see the next bullet). Where a device
  has more than one install of the same app waiting, the update keeps the newest, ends the others as expired and logs
  how many.
- **A configuration for new devices that can't be used, such as a deleted one, is cleared.** Codes made without a
  configuration are then refused, and the legacy launcher creates no devices without a configuration, until you choose
  one on **Settings**.

  Devices an earlier version left on a deleted configuration stay on it. **Devices** doesn't list them, and an API
  save of one is refused with `error.configuration.not.found` and changes nothing, unless it moves the device to
  another configuration. To list them on a quick start:

  ```sh
  docker compose exec -T postgres psql -U mdmesh -d mdmesh -c "SELECT id, number FROM devices d WHERE configurationId IS NOT NULL AND NOT EXISTS (SELECT 1 FROM configurations c WHERE c.id = d.configurationId)"
  ```

  To move them to a configuration, here the one with id 4 (only the devices of its customer move):

  ```sh
  docker compose exec -T postgres psql -U mdmesh -d mdmesh -c "UPDATE devices d SET configurationId = 4 WHERE customerId = (SELECT customerId FROM configurations WHERE id = 4) AND configurationId IS NOT NULL AND NOT EXISTS (SELECT 1 FROM configurations c WHERE c.id = d.configurationId)"
  ```

  On a native install, run the same commands with `sudo -u postgres psql mdmesh`. Going back to 0.6.x keeps these
  rules: deleting the configuration for new devices there fails with a general error.
- **API clients: the legacy `POST /rest/private/settings/misc` can be refused.** A save that turns creating new devices
  off, or leaves no configuration for new devices, while enrollment codes made without a configuration still work
  answers `error.enrollment.default.codes` with their number, and nothing changes. To clear it and stop those codes in
  one step, send `PUT /rest/private/settings/newDevices` with `{"configurationId": null, "stopCodes": true}`.
- **API clients: Return to configured kiosk is `{"configured": true}`.** Queue `kiosk.enter` with that payload and the
  server sends each device the kiosk its configuration defines. A payload with `"configuredPin": true` still works.
  A device returned to its kiosk from a 0.6 console may offer Return once more; sending it again is harmless.
- **Console extensions: `apiClient` calls give up after 30 seconds.** A call with no answer by then throws an
  `ApiError` with `httpStatus` 0 (`status` `'ERROR'`), as when the server can't be reached; `postForm` uploads get 30
  minutes. If an extension's server endpoint can take longer, make it answer at once and let the page poll. A call
  cancelled through its `signal` now rejects with the signal's reason (an `AbortError`) instead of an `ApiError`:
  check `signal.aborted` rather than waiting for an `ApiError`
  ([web/EXTENDING.md](../web/EXTENDING.md#navitem-and-routepage)).
- **The enrollment QR now uses a configuration's Extra QR parameters.** A configuration carried over from the upstream
  project may hold entries there that the Enroll page's code ignored until now. Open its Enrollment section before
  making codes: the editor says which entries go in the code, which are left out and which it can't check.
- **Extra QR parameters are saved as one JSON object.** A configuration saved in this release keeps the field as an
  object instead of members without braces. This release's legacy launcher QR (`LEGACY_DEVICE_API=1`) reads both
  forms, an earlier release's reads only the members: after going back to an earlier release without restoring its
  database, remove the outer braces from the field of each configuration saved since, or its legacy QR is not valid
  JSON. The MDMesh agent's enrollment is not affected.
- **New installs start with no devices; the update leaves yours as they are.** Earlier releases seeded a device
  that was never enrolled, "My first Android device" (h0001), shown as offline. To delete it, open **Devices**,
  select **⋯** on its row, then **Delete** and **Delete h0001**.
- **Console extensions: `--hover`, `--pressed` and `--row-selected` are translucent.** Whatever is under them shows
  through. Where an extension paints one on a sticky or overlapping element, lay it over `--surface`
  ([Style an extension's pages](../web/EXTENDING.md#style-an-extensions-pages)). In the dark theme, `--elev-2` and
  `--elev-3` no longer draw a 1px ring around the surface. A floating surface with no border of its own takes
  `--elev-float` or `--elev-dialog` instead.
- **The installers check `BASE_URL`'s host as the server does.** They refuse a new address whose host the server can't
  use, such as `192.168.1.010` (a leading zero), `mdm.1x` (the last label starts with a digit) or
  `mdm-.example.com` (a label ends in `-`), and `[` or `]` in its path. If your install already has such an
  address, the update keeps it and shows a warning: enrolled devices use it, so leave it as it is. On a native install,
  you can leave `BASE_URL` out when you update: the installer keeps the current one. If you pass or type an address
  that differs from it, that one is checked as new.

  A malformed IPv6 address, such as `[1:2]`, stops the update before the install changes: the server doesn't
  start with one, in 0.6.x either. With `--update` the clone is already on the new release by then, and
  `git checkout -` takes it back (native: `sudo git checkout -`). Enrolled devices keep the address they have, so if this
  install has any, open an issue before you change `BASE_URL`.
- **Console extensions: the icons are Lucide's.** Every icon `@mdmesh/console` exports is drawn on Lucide's 24-unit
  grid, with round ends and a 1.25-pixel line at any size. What an extension passes keeps its meaning: `size`,
  `className`, and a `strokeWidth` prop or `style.strokeWidth`, which draws the line it drew in 0.6 and scales with the
  icon. A stylesheet that sets `stroke-width` on a console icon draws a different line: the value is now pixels at
  any size, not units of the icon's old 12- to 24-unit grid, and a rule less specific than `.v2-icon` no longer
  applies. Pass `strokeWidth` instead. `IconClose` is 16 pixels by default, not 12: pass `size={12}` to keep it.
  `web/src/sdk/surface.icons.txt` lists each icon's default size and the line its `strokeWidth` draws.

</details>

### v0.6.5

**An install whose first setup never finished has no working `admin` password after this update.** Such an install
has no saved settings and no devices. The update also ends every session and API token of its `admin` and
`superadmin` accounts. A seeded install keeps its passwords and sessions, except an account still stored with the
password `admin` exactly as the server first created it: that account loses the password too.

To give such an install an `admin` password, run its installer again. The installer seeds the database and prints the
new admin password:

- On a from-source Docker install, run `./setup.sh` in the clone.
- On a native install, run `sudo ./setup.sh --update --native` in the clone.
- On a quick start that stopped before it finished, run the quick start again with `MDMESH_DIR` set to its directory,
  as its error says ([The install stopped partway](INSTALL_PROBLEMS.md#the-install-stopped-partway)).

Containers you started yourself on an empty database, without an installer, are in the same state: set the `admin`
password by hand as below.

The seed deletes the database's configurations, and `./setup.sh --update` and `sudo ./setup.sh --update --native`
seed such a database as they update it. If you already use such an install, with configurations or apps you added,
sign in as `admin` before you update, change its password and save the Settings page once: the update then keeps its
data and that password. If it is already updated, set the `admin` password by hand instead:

1. In the clone, or in a quick start's directory, run `. install/lib/db.sh; mdm_pwhash 'NEW-PASSWORD'`. It prints
   the password's hash.
2. Open psql. On Docker, run `docker compose exec postgres psql -U mdmesh -d mdmesh` in the install's directory. If
   `.env` sets `DB_USER` or `DB_NAME`, use those values instead of `mdmesh`. On native, run
   `sudo -u postgres psql -d mdmesh`.
3. In psql, run `UPDATE users SET password = '<the hash>' WHERE login = 'admin';`.
4. Sign in as `admin` and save the Settings page once. Until a settings row exists, every `./setup.sh` run treats the
   database as new and seeds it again, `--update` and `--native` included.

**Check the admin accounts** if an install of yours failed partway, or was made with v0.2.2 to v0.2.6
([notes](UPGRADING_OLDER.md#v022-to-v026)). Sign in once as `admin` with the password `admin`. If that works, change the
password now. Also check that the `admin` account's email address is yours, and look under Users for accounts you didn't
create. From 0.6.5 the server log warns at every start while `admin` or `superadmin` has the password `admin`. An
install with devices but no saved settings keeps that password after this update.

### v0.6.4

Update the server. Devices need no new agent: agent 0.6.4 has no changes from 0.6.3, so rolling it out from
**Settings → Agent rollout** is optional.

- **A Roll back reads as a Roll back** ([What a rollback does](RECOVERY.md#what-a-rollback-does)). /recovery shows it
  right only with the 0.6.4 supervisor, and a one-click update doesn't restart the supervisor.

  On a quick start, run `docker compose pull && docker compose up -d` after the update ([Quick-start
  installs](#quick-start-installs)). From source, `./setup.sh --update` starts the 0.6.4 supervisor. Until it runs,
  /recovery shows a Roll back that worked as a failed update.
- **After a Roll back to 0.6.3 or earlier**, the console comes back as that release's and reads the Roll back the old
  way. Until the next update, Settings → Updates shows a failed update. The sidebar's update card and the Overview's
  Server card show "Update rolled back" with **Open recovery**. /recovery shows the Roll back right once the 0.6.4
  supervisor runs.

### v0.6.3

- **App permissions outside kiosk.** Outside kiosk, apps MDMesh didn't install now show Android's permission question
  for any permission they don't have yet. On a device nobody uses, the app then waits on that question while the
  console shows the device in sync.

  To have MDMesh grant an app's permissions, MDMesh must install it: its APK must be newer than the version on the
  device, or remove the app first. An app Google Play updates afterwards may ask again for permissions added by the
  update.

  Preinstalled apps can't be given permissions this way: run them in a kiosk
  ([KIOSK.md](KIOSK.md#app-permissions-outside-kiosk)).
- **Background location and background body sensors.** MDMesh no longer grants these by itself. An app that needs
  either (delivery tracking, for example) needs a Grant rule for it in its configuration's app permissions.
- **Roll back undoes only the last one-click update** ([What a rollback does](RECOVERY.md#what-a-rollback-does)). The
  fix comes with the 0.6.3 supervisor, which starts at your next `docker compose up -d`. Check that 0.6.3 works before
  you run it: until then the 0.6.2 supervisor's Roll back undoes the update as before.

  0.6.3's Roll back doesn't use a backup taken before 0.6.3, because such a backup doesn't record which update it
  undoes. To undo such an update, restore by hand ([Restoring by hand](RECOVERY.md#restoring-by-hand)).

### v0.6.2

- **Kiosk devices over an unfinished setup wizard.** A device whose kiosk covered a setup wizard that never finished
  shows the wizard again once its agent is updated. Finish setup on each such device; the kiosk then enters by
  itself.

### v0.6.1

- **API clients: a device's app settings need their permission.** `GET` and
  `POST /rest/private/devices/{id}/applicationSettings` now answer `PERMISSION_DENIED` unless the user's role has
  `edit_device_app_settings` (seeded for Admin and Super-admin). A script that signs in with any other role (User,
  Observer or a custom role) and uses these routes needs that permission added to the role.
- **Native installs download Tomcat 9.0.124** from `archive.apache.org` during the update. A host that can't reach it
  stops before the server or its data change; allow it and run the update again ([Native installs](#native-installs)).

### v0.6.0

- **From source, setup.sh backs up the database before an update** (this one included), to `backups/` in the clone. It
  needs free space there of at least the database's size, and stops before it changes the install when it can't take the
  dump; run it again once fixed, or `git checkout -` to go back ([Backups and
  restore](RECOVERY.md#backups-and-restore)).
- **The database update deletes the history of deleted devices.** Before, deleting a device left its commands, state,
  events and locations behind, and a device added later with the same number showed them.

  On its first start the server deletes those rows (no screen showed them), then links each history table to its
  device, so deleting a device deletes its history from then on. Devices that still exist keep everything. To keep the
  old rows, back up the database first.
- **The first start reads each history table twice** (once to delete the old rows, once to check the links).
  Measured on a 6-core test server with 5 million events and 1 million locations (1.3 GB, 9% of it from deleted
  devices): 2.4 seconds, on top of the usual start. Expect longer on slow disks. The server answers once it is done,
  and agents retry their check-ins meanwhile.
- **The database update adds `device_state.reportedImeis`**, filled once from each device's last check-in, so the
  device search finds the IMEIs agents report, also for a device that hasn't checked in since the update.
- **Quick start rolls an update back when the new server isn't healthy within 180 seconds.** With a very large history
  (tens of GB) or very slow storage, this first start could take longer, and the update would be rolled back each
  time. Take a backup first.

  To give it longer, add `HEALTH_TIMEOUT=900` (seconds, at least 30) to `.env` in the install directory.

  The 0.5.x supervisor doesn't read it, so get this release's supervisor first: set `SUPERVISOR_VERSION=latest` in
  `.env`, then, when no update or rollback is running, run
  `docker compose pull supervisor && docker compose up -d supervisor`, then apply the update from **Settings →
  Updates**. That update pins `SUPERVISOR_VERSION` to the release's supervisor by digest again.
  With automatic updates on (`AUTO_UPDATE=1`), do this as soon as you can: until then the old supervisor may apply the
  release itself, with its 180-second limit.
- **The unused two-factor setting is removed.** MDMesh has no second sign-in step, so an organization whose settings
  had two-factor sign-in on (a database carried over from the upstream project, or edited by hand) couldn't sign in at
  all.

  On its first start the server drops the setting. Those accounts then sign in with their password alone (no
  authenticator code is asked for), and get API tokens again. Two-factor sign-in for each user is planned for a later
  release.

  If an organization had it on, have its users change their passwords after the update: the password alone now signs
  in. API tokens issued before the setting was turned on work again until they expire (24 hours after they were
  issued, by default); changing a user's password ends that user's tokens at once.

  **Roll back** restores the old database, setting included, so such an organization can't sign in again until it
  updates again.
- **Going back to 0.5.1 without a restore** (`--allow-downgrade`, or a native install's WAR swapped back) works: 0.5.1
  starts on the new database unchanged. It keeps the links, so in 0.5.1 too, deleting a device deletes its history and
  renaming one carries it.

  A check-in or command that races a delete gets a server error in 0.5.1 (this release answers it as for an unknown
  device). The two-factor setting stays off: 0.5.1 reads it as off once it is gone.
- **The server first, then its agent.** New devices and rollouts get the agent of the release the server runs, never a
  newer one. Update the server, then roll out its agent from **Settings → Agent rollout**.

  After a rollback, a rollout of the newer agent stops: cancel it, or update the server again. A server whose release
  isn't published (a development build), or has no agent in its manifest, gets the latest release's agent.
- **Kiosk devices need agent 0.6.0** (security fix,
  [GHSA-m47r-3wjg-qx79](https://github.com/MDMesh-app/MDMesh/security/advisories/GHSA-m47r-3wjg-qx79)). Once the
  server is updated, roll it out from **Settings → Agent rollout**. Nothing to configure.

  A device updated while in kiosk returns to its kiosk by itself within seconds; if a launcher-grid device may not be
  showing its kiosk after the update, exit kiosk and enter it again from the console.
- **In kiosk, the device protects its kiosk.** It answers app permission requests itself, and the kiosk apps can't be
  stopped, cleared or uninstalled, the device reset, or apps from unknown sources installed, from the device until
  kiosk mode ends ([what changes](KIOSK.md#while-a-device-is-in-kiosk)).

  Devices already in kiosk get this at the update.

  On Android 12 or later devices set up without letting the admin grant sensor permissions, the agent leaves requests
  for camera, microphone, location, physical activity and body sensors to Android, and denies the kiosk's apps the
  background ones (location and body sensors) they don't already have, unless an app permission rule covers them. This
  case is untested on hardware.
- **Factory reset: Allow waits for kiosk to end.** A configuration applied in kiosk reports it as deferred, so such a
  device shows **In sync (some settings deferred)**. The result shown refreshes with the next configuration change, not
  when a device enters or leaves kiosk by itself. The console's Wipe still works.
- **Don't go back to an older agent.** Agent downgrades aren't supported. On a device that has been in kiosk under
  0.6.0, an older agent (0.5.1 or earlier) leaves the protection in place, through its own kiosk exit and after it: the
  device keeps granting permissions itself, no app can be force-stopped or cleared from Settings, the kiosk apps can't
  be uninstalled (`app.uninstall` fails), installs from unknown sources stay blocked, and factory reset stays blocked
  unless the configuration sets Factory reset to Allow. Updating to 0.6.0 or later again lifts it, at boot or right
  after the update, once the device is out of kiosk.
- **Existing installs keep their hosting mode.** Cloudflare Tunnel and own-domain installs, quick start or from
  source, keep their mode and the `.env` an installer wrote through the update. Answers files and `MDMESH_MODE=1` or
  `2` mean what they meant before; `3` (or `proxy`) is the new mode. Native is unchanged.
- **From source, with `COMPOSE_FILE` or `COMPOSE_PROFILES` edited by hand**: `./setup.sh` and `--update` now start the
  files `COMPOSE_FILE` names (without one, as before). 0.5.x, outside the tunnel, always started `docker-compose.yml`
  and `docker-compose.domain.yml`, whatever it said.

  So on your own domain, with a list that leaves `docker-compose.domain.yml` out and publishes neither port itself,
  the edge would lose ports 80 and 443. Both commands then stop, before any container is touched, and show the line
  for `.env`: your list with the domain file added, for example

  ```bash
  COMPOSE_FILE='docker-compose.yml:docker-compose.override.yml:docker-compose.domain.yml'
  ```

  Set it and run `./setup.sh` (or `./setup.sh --update`) again, before any update or rollback in the console: the
  supervisor keeps the old list until that run recreates it, and would close the ports.
  At the stop the clone is already on the new release, and the containers still run the old one.
  If the edge should give up its ports, `docker compose rm -sf caddy` and run it again (phones can't reach MDMesh
  until that run ends). With such a list, a run that ends with neither port found published says so in its last lines.

  With `COMPOSE_PROFILES` listing `cloudflare` and others (`cloudflare,backup`), 0.5.x published 80/443 as well as
  running the tunnel; now it is a tunnel install, and they close unless the files `COMPOSE_FILE` lists publish them.
- **New: behind your own proxy** (Docker). For a machine where nginx, Apache, Caddy or Traefik already does HTTPS ([Put
  MDMesh behind your own proxy](PROXY.md#put-mdmesh-behind-your-own-proxy)). To move an existing install to it, update
  to 0.6.0 first, then [change the hosting mode](PROXY.md#changing-the-hosting-mode).
- **New: your own edge rules** in `site.d/*.caddy` ([how](PROXY.md#your-own-edge-rules)). From source, the
  first `./setup.sh` run after the update makes `site.d` and adds `MDMESH_SITE_DIR` to `.env`. A quick start keeps
  the compose file it was set up with, so on one from before 0.6.0 add the directory by hand, from the install
  directory: under `caddy:` → `volumes:` in `docker-compose.yml`, indented like the lines there, add
  `- ${MDMESH_SITE_DIR:-caddy_site}:/etc/caddy/site.d:ro`, and under the top-level `volumes:` add `caddy_site:`; then

  ```bash
  mkdir -p site.d && chmod 755 site.d && echo "MDMESH_SITE_DIR=$PWD/site.d" >> .env && docker compose up -d
  ```

  (`up -d` recreates the edge with the directory mounted; updates read both files, so they keep it.)
- **API: `applications` of a configuration.** `GET /configurations/{id}` and the lists now answer `null` where they
  answered an always empty `[]` (`GET /configurations/applications/{id}` has the apps, as before). In a
  `PUT /configurations` that updates one, `applications` left out or `null` keeps the stored apps; before, leaving it
  out removed them all and `null` was refused. Send `[]` to remove them.
- **A rollback below 0.6.0** of an install you moved to the proxy mode is refused by the updater: move it back first
  ([how](PROXY.md#changing-the-hosting-mode)).
- **PostgreSQL and cloudflared run exact images.** Both compose files name them by tag and digest:
  `postgres:14.25-trixie` (the same PostgreSQL 14 and Debian release that `postgres:14` is) and `cloudflared`
  2026.11.2. From source, `./setup.sh --update` pulls them and restarts the database for a few seconds; the data is
  not touched.

  A quick start keeps the compose file it was set up with: one from before 0.6.0 keeps `postgres:14` and
  `cloudflared:latest`, and one from 0.6.0 on keeps its pinned cloudflared until you change that line.

  Cloudflare supports cloudflared releases up to a year old, so at least once a year copy the `cloudflared` and
  `postgres` `image:` lines from the release's `docker-compose.release.yml` (on GitHub, at the release's tag) into
  `docker-compose.yml`, then run `docker compose up -d`. (From 0.7.0, the `cloudflared` line only: see [PostgreSQL
  18](POSTGRESQL_18.md).) Native installs use neither image.

### v0.6.0 for forks

For forks that publish their own releases with `.github/workflows/release.yml` (RELEASING.md). Neither of these
tags or publishes anything, but either may leave untagged images in your GHCR packages:

- **Record your release certificate.** `release/agent-signature-checksum` holds MDMesh's release certificate, and
  the release stops with an error on a signed APK with another one. Put your own there in a PR to your main branch before you tag:
  `release/apk-checksum.sh` prints it for an APK signed with your key, and it is `components.apk.signatureChecksum`
  in your earlier releases' signed manifests.
- **Arm64 runners.** The images are built for linux/amd64 and linux/arm64, each on its own runner; Arm64 on
  `ubuntu-24.04-arm`, which GitHub provides free for public repositories only.
  Without one, the release doesn't fail: its Arm64 `images` jobs wait for a runner that never comes, and GitHub
  cancels them after 24 hours.

  A private fork needs a paid Arm runner under that label, or drops Arm64: remove `arm64` from the `images` job's
  `matrix.arch` and `linux/arm64` from the release job's `PLATFORMS`, in the same commit. Its releases then serve
  x86_64 only, and its quick start and updater say so on Arm64.

For forks with their own server code: `Settings.twoFactor`, `User.twoFactor`, `UnsecureDAO.isTwoFactorRequired` and
`AuthFilter.twoFactorNeeded` are gone, so code that used them no longer compiles. There is no replacement until
two-factor sign-in is built.

`Configuration.getApplications()` is null, not an empty list, on a configuration read from the database or saved
without the list. `ConfigurationDAO` now drops the permission rules for apps a configuration doesn't install, whoever
saves it.

### v0.6.0 for forks that change the console

New text in core console files should be a react-intl message; `npm test` fails on most text that isn't
(`web/src/i18n/literals.test.ts` names the file and lists its strings).

That includes text you added before merging this release: make it a message
([web/README.md](../web/README.md#translatable-text)), or raise that file's count in
`web/src/i18n/literals-baseline.json`.

If you removed core text, it fails with "fewer literals": run `npm run i18n:baseline` in `web/`. Extensions in
`web/src/extensions/` are not checked.

`Configuration.applications` is typed `ConfigApp[] | null`: the server answers null where it answered an empty list
(read the apps with `getConfigurationApps`). Code that checks it only against `undefined` must also handle `null`.

A test that ends with a `stubApi` call still unanswered now fails, and `stubApi`'s answers arrive a moment later: wait
with `findBy…` or `settled()` (in `web/src/test/console.tsx`), not `act(async () => {})`.

### Older releases

The notes for 0.5.1 and older are in [Upgrade notes for 0.5.1 and older](UPGRADING_OLDER.md).

## On other pages

These sections moved. Old links to them land here.

**Backups and recovery**

<a id="recovery-and-rollback"></a>[Recovery and rollback](RECOVERY.md#recovery-and-rollback) ·
<a id="the-recovery-page"></a>[The recovery page](RECOVERY.md#the-recovery-page) ·
<a id="the-updater-isnt-reachable-after-an-update"></a>[The updater isn't reachable after an update](RECOVERY.md#the-updater-isnt-reachable-after-an-update) ·
<a id="what-a-rollback-does"></a>[What a rollback does](RECOVERY.md#what-a-rollback-does) ·
<a id="restoring-by-hand"></a>[Restoring by hand](RECOVERY.md#restoring-by-hand)

**Your own proxy and edge rules**

<a id="changing-the-hosting-mode"></a>[Changing the hosting mode](PROXY.md#changing-the-hosting-mode) ·
<a id="move-to-behind-your-own-proxy"></a>[Move to behind your own proxy](PROXY.md#move-to-behind-your-own-proxy) ·
<a id="move-back-from-behind-your-own-proxy"></a>[Move back from behind your own proxy](PROXY.md#move-back-from-behind-your-own-proxy) ·
<a id="updates-while-behind-your-own-proxy"></a>[Updates while behind your own proxy](PROXY.md#updates-while-behind-your-own-proxy)

**PostgreSQL 18**

<a id="postgresql-18"></a>[PostgreSQL 18](POSTGRESQL_18.md) ·
<a id="what-the-move-needs"></a>[What the move needs](POSTGRESQL_18.md#what-the-move-needs) ·
<a id="what-the-script-does"></a>[What the script does](POSTGRESQL_18.md#what-the-script-does) ·
<a id="if-the-script-stops-part-way"></a>[If the script stops part way](POSTGRESQL_18.md#if-the-script-stops-part-way) ·
<a id="what-the-script-doesnt-move"></a>[What the script doesn't move](POSTGRESQL_18.md#what-the-script-doesnt-move) ·
<a id="why-a-dump-and-restore"></a>[Why a dump and restore](POSTGRESQL_18.md#why-a-dump-and-restore) ·
<a id="move-a-quick-start-to-postgresql-18"></a>[Move a quick start to PostgreSQL 18](POSTGRESQL_18.md#move-a-quick-start-to-postgresql-18) ·
<a id="move-a-from-source-install-to-postgresql-18"></a>[Move a from-source install to PostgreSQL 18](POSTGRESQL_18.md#move-a-from-source-install-to-postgresql-18) ·
<a id="going-back-to-14"></a>[Going back to PostgreSQL 14](POSTGRESQL_18.md#going-back-to-14) ·
<a id="moving-again-after-going-back"></a>[Moving to 18 again after going back](POSTGRESQL_18.md#moving-again-after-going-back) ·
<a id="afterwards"></a>[After the move](POSTGRESQL_18.md#afterwards) ·
<a id="postgresql-on-a-native-install"></a>[PostgreSQL on a native install](POSTGRESQL_18.md#postgresql-on-a-native-install)

**Older version notes**

<a id="v051"></a>[v0.5.1](UPGRADING_OLDER.md#v051) ·
<a id="v050"></a>[v0.5.0](UPGRADING_OLDER.md#v050) ·
<a id="v040"></a>[v0.4.0](UPGRADING_OLDER.md#v040) ·
<a id="v040-for-forks"></a>[v0.4.0 for forks](UPGRADING_OLDER.md#v040-for-forks) ·
<a id="v039"></a>[v0.3.9](UPGRADING_OLDER.md#v039) ·
<a id="v038"></a>[v0.3.8](UPGRADING_OLDER.md#v038) ·
<a id="customers-you-didnt-create"></a>[Customers you didn't create](UPGRADING_OLDER.md#customers-you-didnt-create) ·
<a id="v037"></a>[v0.3.7](UPGRADING_OLDER.md#v037) ·
<a id="v036"></a>[v0.3.6](UPGRADING_OLDER.md#v036) ·
<a id="v034"></a>[v0.3.4](UPGRADING_OLDER.md#v034) ·
<a id="v033"></a>[v0.3.3](UPGRADING_OLDER.md#v033) ·
<a id="v031"></a>[v0.3.1](UPGRADING_OLDER.md#v031) ·
<a id="v030"></a>[v0.3.0](UPGRADING_OLDER.md#v030) ·
<a id="v022-to-v026"></a>[v0.2.2 to v0.2.6](UPGRADING_OLDER.md#v022-to-v026)
