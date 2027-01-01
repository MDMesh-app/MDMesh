# Version notes by release

<sub>[← README](../README.md) · [Updating](UPDATING.md) · [How updates work](UPDATE_DETAILS.md) · **Version notes** · [Older version notes](UPGRADING_OLDER.md)</sub>

<a id="upgrading-mdmesh"></a>What to do, or to know, when you move past each release. Read the notes of every release you
are moving past, then follow [Updating](UPDATING.md).

This page follows `main`, which can be ahead of the latest release: **Unreleased** holds the next release's notes.
For the release you update to, read the page at [its tag](https://github.com/MDMesh-app/MDMesh/tags).

## Version notes

### Unreleased

<details>
<summary>The next release's notes. Open them when you update to it or to one of its release candidates.</summary>

Update the server, then roll out agent 0.7.0 from **Settings → Agent rollout**. Older agents keep working
([Agent compatibility](UPDATE_AGENT.md#agent-compatibility)).

From 0.6.x, in this order:

1. Make configuration names unique within each customer (the check is below). Each install type's update stops on
   duplicate names.
2. Update the server:
   - **Quick start:** select **Update** in the console. Then start the new supervisor once
     ([Updating from 0.6.x](UPDATING.md#updating-from-06x)), or move to PostgreSQL 18, whose last step starts it.
   - **From source:** run `./setup.sh --update`. It stops until the database is on PostgreSQL 18: run
     `scripts/pg-upgrade-18.sh`, then `./setup.sh --update` again ([PostgreSQL 18](POSTGRESQL_18.md)).
   - **Native:** run `sudo ./setup.sh --update --native`.
3. Roll out agent 0.7.0.

- **Updates move the supervisor too.** From 0.7.0, a one-click update ends with the release's supervisor running, with
  no command on the host. The update from 0.6.x to 0.7.0 is applied by the 0.6.x supervisor, which can't do that:
  afterwards, start the new one once ([Updating from 0.6.x](UPDATING.md#updating-from-06x)).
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
- **Swagger (`/rest/swagger.json`, `/rest/swagger.yaml`) is off by default and requires signing in.** Earlier releases
  served it without authentication. If you export the API spec, opt in with `SWAGGER_ENABLED=1` in `.env` (on a quick
  start from before 0.7.0, add `SWAGGER_ENABLED: ${SWAGGER_ENABLED:-0}` under `server.environment` in
  `docker-compose.release.yml` first), or `SWAGGER_ENABLED=1` on a native install rerun (`swagger.enabled=1` in
  `ROOT.xml`), and pass a console session cookie or JWT ([API reference (Swagger)](DEV.md#api-reference-swagger)).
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
  Configurations get a column for blocking accounts (`modifyAccounts`) and a JSONB `policies` column (defaulting to
  `{}`) for the new policy engine; existing configurations leave those policies unmanaged.

  For the connectivity schedule, `device_state` gets `quietFrom` and `quietUntil`, `devices` gets
  `capabilitiesUpdatedAt` and `scheduleRevokedAt`, and commands (`agentCommand`) get `pendingExpiresAt` and
  `configManaged`. Commands also get `rolloutId`, the agent rollout that queued them. Commands queued before the update
  have no `rolloutId`: when you cancel or finish a rollout, its installs from before the update stay queued.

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
- **Native: the installer refuses a new `http://` base URL.** The agent on Android 9 and later can't enroll against an
  `http://` address, and the address can't change once devices have enrolled. If your install already uses an
  `http://` address, a re-run or an update keeps it.

  For a lab or test install, set `MDMESH_ALLOW_HTTP=1` to allow a new one
  ([Native installer options](SETTINGS.md#native-installer-options)):

  ```sh
  sudo MDMESH_ALLOW_HTTP=1 BASE_URL=http://192.168.1.10:8080 ./setup.sh --native
  ```
- **Native: a database password with special characters is replaced.** The installer reads `JDBC.password` in
  `ROOT.xml`. It keeps a password of only letters and digits, such as the 48 hex characters the installer itself writes.
  If you set one by hand with any other character, each run of the installer replaces it, updates included, as earlier
  releases did with every password. The new one is in `ROOT.xml`: update any script that uses the old one.

  It also replaces a password of only letters and digits in one case: an interrupted run left `ROOT.xml` owned by root.
  The installer then says that `ROOT.xml` is root-owned, and can read it only after it has set a new password.

  If a run stops after it replaced the password, finish it before you rely on the server:
  - **Duplicate configuration names stopped it:** the running server may not reach its database. Rename the
    configurations with SQL (above), then run the installer again.
  - **The backup failed:** the server stays stopped. Fix the cause, then run the installer again.
- **`UPDATE_CHANNEL=beta` now brings release candidates.** MDMesh publishes release candidates (`vX.Y.0-rc.N`) as GitHub
  pre-releases, for testing. A Docker install with `UPDATE_CHANNEL=beta` in `.env` is offered them, and installs them
  unattended while **Install updates automatically** is on. To get releases only, set `UPDATE_CHANNEL=stable` (the
  default), then run `docker compose up -d supervisor`: `restart` keeps the old setting. Native installs are always on
  `stable`. To test a release candidate, use a test server ([Testing a release candidate](TESTING-RC.md)).
- **The connectivity schedule needs agent 0.7.0 (protocol 1.15).** Roll out the agent before you rely on a
  [Connectivity schedule](CONFIGURATION_SETTINGS.md#connectivity-schedule). Devices on an older agent, those on
  0.7.0-rc.1 and 0.7.0-rc.2 included, stay connected as before and apply the rest of the configuration. The console
  shows **Some configuration sections not applied** for them and names **Connectivity schedule**.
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
  installs](UPDATING.md#quick-start-installs)). From source, `./setup.sh --update` starts the 0.6.4 supervisor. Until it
  runs, /recovery shows a Roll back that worked as a failed update.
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
  ([Kiosk settings](KIOSK_SETTINGS.md#app-permissions-outside-kiosk)).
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
  stops before the server or its data change; allow it and run the update again ([Native installs](UPDATING.md#native-installs)).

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
  kiosk mode ends ([what changes](KIOSK_SETTINGS.md#while-a-device-is-in-kiosk)).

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

**Updating**

<a id="how-updates-work"></a>[How updates work](UPDATE_DETAILS.md) ·
<a id="when-an-update-skips-a-security-fix"></a>[When an update skips a security fix](UPDATE_DETAILS.md#when-an-update-skips-a-security-fix) ·
<a id="quick-start-installs"></a>[Quick-start installs](UPDATING.md#quick-start-installs) ·
<a id="automatic-updates"></a>[Automatic updates](UPDATING.md#automatic-updates) ·
<a id="what-an-update-runs"></a>[What an update runs](UPDATE_DETAILS.md#what-an-update-runs) ·
<a id="the-supervisor-updates-too"></a>[The supervisor updates too](UPDATE_DETAILS.md#the-supervisor-updates-too) ·
<a id="on-04x-get-the-050-supervisor-first"></a>[On 0.4.x, get the 0.5.0 supervisor first](UPDATING.md#on-04x-get-the-050-supervisor-first) ·
<a id="updating-from-06x"></a>[Updating from 0.6.x](UPDATING.md#updating-from-06x) ·
<a id="from-source-docker-installs"></a>[From-source Docker installs](UPDATING.md#from-source-docker-installs) ·
<a id="what---update-does"></a>[What `--update` does](UPDATE_DETAILS.md#what---update-does) ·
<a id="from-04x-or-a-clone-ahead-of-the-release"></a>[From 0.4.x, or a clone ahead of the release](UPDATING.md#from-04x-or-a-clone-ahead-of-the-release) ·
<a id="the-backup-before-an-update"></a>[The backup before an update (from source)](UPDATE_DETAILS.md#the-backup-before-an-update) ·
<a id="when-setupsh-refuses-to-build"></a>[When setup.sh refuses to build](UPDATE_DETAILS.md#when-setupsh-refuses-to-build) ·
<a id="native-installs"></a>[Native installs](UPDATING.md#native-installs) ·
<a id="what-an-update-shows-and-keeps"></a>[What an update shows and keeps](UPDATE_DETAILS.md#what-an-update-shows-and-keeps) ·
<a id="a-run-without---update"></a>[A run without `--update`](UPDATE_DETAILS.md#a-run-without---update) ·
<a id="the-backup-before-an-update-1"></a>[The backup before an update (native)](UPDATE_DETAILS.md#the-backup-before-an-update-1) ·
<a id="what-carries-over"></a>[What carries over](UPDATE_DETAILS.md#what-carries-over) ·
<a id="agent-compatibility"></a>[Agent compatibility](UPDATE_AGENT.md#agent-compatibility)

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
