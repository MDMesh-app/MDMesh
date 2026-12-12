# Changelog

What changed in each MDMesh release, for the people running it, newest first. A version's section is its tag
annotation and GitHub release notes, word for word ([RELEASING.md](RELEASING.md)). From v0.3.2 on, its sections come
in this order, empty ones left out: Upgrading, Heads-up, Security, New, Fixes, Under the hood. A release that fixes a
security issue has a Security section, and only such a release has one. Feature releases (0.x.0) ship every three
weeks; patch releases (0.x.y) only for a security fix or something broken in the field. Each PR adds its line under
Unreleased.

## Unreleased

- Notify Rules defaults new rules to every event and places the confirmed clear action in the History and Diagnostics title bars.
- Notify Rules offers repeat intervals from 0 to 120 seconds in 5-second steps, limits rule names to 100 characters and search and notification text to 200 characters, and validates the same limits in imports.
- Notify Rules migrates saved rules that still contain the retired sound-volume setting, preserving their settings and restoring stable IDs when needed.
- Notify Rules keeps the title and controls visible on the independently scrolling history and diagnostics screens.
- Notify Rules provides a Back button on the trigger and action editor screens, labels the completion controls separately from action tests, and uses a checkmark for Done.
- Home shows the enabled-rule count; the Actions editor separates settings, tests, and system-channel controls and labels the selected sound for screen readers.
- Notify Rules rules can optionally match notifications from a selected app or the Android system package; the source filter is preserved in version 2 backups.
- Tapping a Notify Rules alert stops its signal, keeps the alert in the notification shade, and opens the matching rule.
- Notify Rules requires unique rule IDs in stored rules and backups, and caps notification text recorded in diagnostics.
- Notify Rules sizes the independently scrolling history and diagnostics sections from the available window height.
- Notify Rules keeps history and diagnostic controls separate from independently scrollable result lists.
- Notify Rules can toggle a rule from its card and offers confirmed deletion in the card menu.
- Notify Rules uses compact rounded action buttons with contextual icons and places Back beside screen titles.
- Notify Rules closes an unchanged rule editor without a discard prompt; edits still require confirmation.
- Notify Rules rule cards summarize trigger mode, repeat interval, and actions; import and diagnostics explain their data behavior, and clearing logs asks for confirmation.
- Notify Rules shows duplicate search text inline in the trigger editor so it can be corrected immediately.
- Notify Rules can export rules to a file and import validated rules into an empty list; imported rules are disabled and their melodies must be selected again.
- Notify Rules no longer stops the active signal when a different rule's notification is dismissed.
- Notify Rules records why matching rules or signals were skipped when diagnostics are enabled and protects journal updates from concurrent writes.
- Notify Rules documentation now explains when the repeat interval resets and how it applies to overlapping rules.
- Notify Rules warns and prevents saving a new duplicate search text, including matches with disabled rules.
- Notify Rules preserves unreadable rule data and reports the error; when several rules match one event, the first rule with a signal controls sound and vibration.
- Notify Rules now follows the system language, with English fallback and Ukrainian and Russian translations.
- Notify Rules now uses Material 3 Expressive components, including its day/night and dynamic color themes, for in-app controls and dialogs.
- Notify Rules shows its build version on the home screen in `yyyy.MM.dd.N` format; the build number increases across dates.
- Notify Rules uses consistent styling and selection feedback for rule dropdowns.
- Android notification-rules app is now named Notify Rules.
- Notification rules: a matching event now replaces the active sound and vibration together; users can stop both from the app even when Android blocks the app notification.
- Android agent: confirm server settings before choosing additional users during initial setup.
- Android agent: explain device user limits and preserve confirmed setup failures for safe retry.
- Android agent: allow selecting up to 31 additional users during initial setup.
- Android agent: choose the desired number of additional Android users during GrapheneOS bootstrap.
- Android agent: support manual URL and one-time-token enrollment on devices without QR provisioning, including
  GrapheneOS.
- Android agent: add Windows scripts for signed, versioned builds and GrapheneOS enrollment.
- Custom Android release script: check upstream main and use the latest stable tag as a version reference.

Upgrading
- Docker installs: PostgreSQL 18 replaces PostgreSQL 14, which is end of life. New installs start on 18. An existing
  install keeps running on 14 until you move its database once with `scripts/pg-upgrade-18.sh` (a few minutes
  offline; the 14 volume is kept for going back). It needs about 2.5 times the 14 volume's size free on Docker's disk,
  and checks that before it changes anything. A quick start downloads the script with a
  block (it needs minisign) that runs it only when it matches the signed release manifest. From source,
  `./setup.sh --update` stops until you have ([UPGRADING.md](docs/UPGRADING.md#postgresql-18)).
- Updates no longer choose a configuration for new devices or turn on creating new devices. Only a new install does.

New
- Switching Bluetooth or USB storage from Block to Not managed now lifts the block on agent 0.7.0. On older agents,
  choose Allow to lift it. Allow now reports deferred when something other than MDMesh still blocks Bluetooth or USB
  storage, and Block when Android didn't record the block (thanks @steveclarke for the design).
- A device's command history says who sent each command: a person, Support, or the server on its own. Users with the
  settings permission see the login, and the account it was sent as. Commands from before 0.7.0 say *sender not
  recorded*. Enrollment codes record who made them too. Factory resets from the legacy launcher stay in the audit log
  only.

Fixes
- Uploading a bundletool `.apks` that has `splits/` next to `standalones/` or `instant/` no longer installs those APKs
  as splits, which made the install fail. With splits present, the standalone and instant APKs are left out.
- Kiosk: a kiosk waiting for the setup wizard reports **Applied**, so it no longer counts as deferred on the Overview,
  and the device page says **Waiting for setup to finish**.
- Kiosk: a restart or agent update while setup is unfinished no longer locks the kiosk over the setup wizard.
- Return to configured kiosk is recognised in every browser and for bulk sends (#232). Return now sends the kiosk the
  configuration defines when the device picks the command up, and a bulk Return skips devices whose configuration has
  kiosk off.
- A bulk command that fails for one device (a database error, say) skips that device and still queues the rest, and
  the answer counts both. It used to stop with an error partway through.
- Console: on a device's page, **Lock** and the actions menu move under **Sync now** when longer labels don't fit on
  one row (a translation, or the browser's translate), and a label wider than the card wraps inside its button,
  instead of running out of the card.
- Console on phones: a tab row or a choice that scrolls sideways scrolls its selected tab or option into view, clear
  of the edge fades, when the page opens and when the window is resized, so a device page opened on its Location tab
  shows that tab instead of hiding it past the edge.
- Console: in the Devices table, long status words, reasons, device names and configuration names wrap inside their
  columns instead of widening the table, so the row actions stay in view; a status reason sits beside or under its
  status and is shown in full, on cards too.
- Agent: the console's Reboot shows Done once the device is back, not Delivered and later Expired, and a reboot
  refused during a phone call says so in plain words. Needs this release's agent (#301, thanks @alessfi).
- The console no longer offers a Roll back that was refused because its backup no longer applies: the updater checks
  the backup again at once. The /recovery page still offers it, and it is refused again there. An unattended update
  that waits for another updater to finish now tries again on time even when a Roll back ran and was refused in the
  meantime, instead of at the next check for updates (every 6 hours by default, `POLL_INTERVAL_HOURS`). While that
  retry is waiting, the next unattended update waits for it: up to one retry interval (a tenth of the check interval,
  at most 5 minutes).
- Configurations: a device that checks in while a configuration is being saved gets the configuration from before the
  save or after it. It could get a mix of both, for one check-in: a kiosk switched to another app could come out with
  no app pinned. A configuration queued for a device that is offline (by Retry apply, say) is sent as it is when the
  device comes back, not as it was when it was queued.
- Retry apply on a configuration the server can't build (a server plugin that fails on it, say) now says so and points
  to the server log, instead of failing with a server error. The API answers `buildFailed`.
- A Roll back on /recovery that worked now says so, there and in Settings → Updates: "Rolled back from 0.6.1 to MDMesh
  0.6.0". It used to show as a failed update, with the two versions swapped, and point to recovery. A Roll back that
  fails says the Roll back failed, not an update. Rolling back to 0.6.3 or earlier still shows the old wording after the
  reload, because the console comes back as that release's. /recovery shows the new wording once the supervisor runs
  this release: a one-click update doesn't restart it, so run `docker compose up -d` or `./setup.sh --update`.
- Devices: kiosk devices on the MDMesh agent show as Kiosk, not Phone, and **Type = Kiosk** lists them. The list read
  kiosk mode only from the legacy launcher's report; it now reads what the device's agent reports first.
- Console: an error the server answers with a common key (a server error, permission denied, not found, an
  incomplete command) is shown in words in the console's error messages, instead of the raw key, such as
  `error.internal.server`.
- Console: a command sent to several devices shows red when no device got it, and amber when some were skipped,
  instead of green "queued". A bulk Custom kiosk that stops part-way says how many devices already have it, and
  when the server's answer was lost, which devices may have it. Deploy to devices says why the devices that failed
  weren't sent the app.
- Users: a save that fails for any reason but a taken login no longer says **That login is already in use**. It reports
  a server error, and the server log has the cause.
- Configurations: a name over 100 characters is refused with that reason, on save and on Duplicate, instead of
  "Request failed with HTTP 500". The API's other refusals of a configuration save (no body, connectivityMode,
  managedAppPermissions, locationServicesAction) now carry the ERROR envelope that says why. Renaming a device you can
  no longer reach, or reading or saving its application settings, says permission denied, not a server error.
- **Install configuration apps** no longer reports every app queued when some failed. An app that can't be queued is
  skipped, the rest are still queued, and the device page says how many weren't. The API answers `{queued, failed}`.
- Agent: with Location reporting on **GPS (fresh fix)**, a device where GPS has no fix (indoors, say) now asks the
  network provider (Wi-Fi and cell positioning) next. It used to report its last known position, which could be days
  old. A check-in can take up to 5 seconds longer while it waits. Needs this release's agent (#335).
- A device whose agent can't apply app permission rules (agents before 0.5.0, or not the device owner) no longer says its
  configuration applies at its next check-in, and Retry apply no longer says **Already applied**. The device page
  says the rules need agent 0.5.0 or later as the device owner, without a Retry apply button, and Retry apply answers
  `appPermissionsUnsupported`. The Configurations page calls out-of-sync devices out of sync, not applying.
- A check-in without telemetry (the agent couldn't read it, or it was too large to store) keeps the device's last
  reported telemetry, and the Telemetry tab's *Reported* time says when that was. It used to blank the device page's
  details. A check-in without telemetry or IMEIs keeps the last reported IMEIs too, so IMEI search still finds the
  device.
- Building the server image from source (`./setup.sh` from a checkout, the dev stack) retries a file up to 8 times,
  waiting longer each time, when Maven Central answers "429 Too Many Requests", instead of giving up after 3. Native
  installs build with the distribution's Maven, which doesn't use these settings, so they behave as before.
- Commands: one the device's agent doesn't report it can run yet (Clear PIN lockout on an agent before 0.5.0, say) now
  says so when you send it, in an amber note, instead of a plain "queued". It still waits for the device, which may
  report it after an agent update. If it expires first, its history says which capability was missing; it used to
  expire with no reason. Sent to several devices, the note counts the devices it applies to.
- Commands: when a device checks in twice at once, a command one check-in delivers is no longer marked failed by the
  other (an app install with no checksum, or a Return to configured kiosk whose configuration has kiosk off). It
  stays delivered, and the device's result shows when it reports one. Before, the device's real result was ignored.

Under the hood
- A new optional setting, `AGENT_ADDRESSES`, lists up to 2 addresses besides `BASE_URL` that devices may use to
  reach this server. Unset, it is `BASE_URL`. It prepares moving devices to a new address without a factory reset;
  devices don't change yet.
- CI: the end-to-end tests fail when a password, enrollment code, device secret, QR key or sign-in token they
  used shows up in the server's or the database's logs.
- Agent: location, connectivity and app permission rules in a configuration are applied by one shared mechanism.
  An app permission the configuration dropped stops counting for the kiosk guard as soon as it is released, even
  when another rule in the same configuration failed.

## v0.6.3 — 2026-12-07

Upgrading
- Update the server, then roll out its agent from **Settings → Agent rollout**. The Security fix below needs it, and
  older agents keep working. This is a security release, so it doesn't wait for 0.7.0.
- Agent: apps that need background location or background body sensors need a Grant rule for it in their
  configuration ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v063)).
- Roll back's fix comes with the 0.6.3 supervisor, which starts at your next `docker compose up -d`. Check that 0.6.3
  works before you run it. Until then, Roll back undoes the update as in 0.6.2
  ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v063)).

Security
- Agent: apps get permissions such as camera, location or contacts only when someone allows them, as Android does by
  default ([GHSA-8gh6-78f3-xjg9](https://github.com/MDMesh-app/MDMesh/security/advisories/GHSA-8gh6-78f3-xjg9)). Apps
  MDMesh installs are still granted what they declare, except background location and background body sensors (add
  a Grant rule for those). Kiosks still answer permission requests themselves. Permissions apps already have stay
  granted, and people can turn them off in Android settings. Needs this release's agent. New enrollments need the
  updated server, so they get the new agent.

Fixes
- Roll back now restores only the backup of the last one-click update, and only while that update is still in place.
  Before, it could restore an older backup again (a second Roll back, after a failed update, or after ./setup.sh
  --update) and lose everything written since. The recovery page shows the version it goes back to and when the
  backup was taken. A Roll back it refuses shows as not started, with the reason, not as a failed update. When a
  rollback restored the database but the old server did not start or stayed unhealthy, the message says to start it,
  not to restore a backup. A failed update that changed nothing says so, instead of offering Roll back.
- A one-click update, Roll back and ./setup.sh no longer run at the same time: the second stops and says so, instead
  of losing the first one's .env changes. A full disk during an update or Roll back now ends as failed and says what
  to fix, not as rolled back with the new versions still in .env. Where .env names a setting twice, the updater reads
  the last one, as Docker Compose does.
- A `./setup.sh` or native installer re-run whose release check fails (GitHub unreachable, a rate limit, a failed
  download) no longer switches new enrollment QR codes to the debug agent, which no install serves. It keeps the agent
  an earlier run verified and says so. setup.sh needs an earlier run that verified one (an install made by the quick
  start has none yet). The native installer needs minisign and a release from 0.6.0 on, which keeps the agent's signed
  manifest. It also ignores `VITE_AGENT_*` set in the environment it runs in.

## v0.6.2 — 2026-12-01

Upgrading
- Update the server, then roll out its agent from **Settings → Agent rollout**: the kiosk fixes and the Agent lines
  below need it, and older agents keep working. This is a security release for kiosk devices, so it doesn't wait for
  0.7.0.
- A device whose kiosk covers a setup wizard that never finished shows the wizard again once its agent is updated:
  finish setup on it and the kiosk enters by itself
  ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v062)).

Security
- Kiosk: the MDMesh app no longer opens inside a kiosk; the kiosk stays in front. A kiosk configuration that lists the
  MDMesh app leaves it out, and a single-app kiosk set to it says so on the screen. Needs this release's agent (thanks
  @alessfi for the report).
- Agent: a failed app download names only its server, so a signed download link's token no longer shows in the
  console. Needs this release's agent.

Fixes
- Kiosk: a configuration's kiosk no longer covers a setup wizard that hasn't finished, which brought the wizard back
  at every boot. The kiosk waits for setup to finish, then starts by itself; if setup never reports finished, after
  30 to about 45 minutes or at the third restart. **Enter kiosk** and **Return to kiosk** still enter at once. The
  configuration panel keeps showing the kiosk as deferred, also once it runs, until the next configuration change or
  agent update; the device's **Kiosk** row shows whether it runs. Needs this release's agent (#295, thanks @alessfi).
- Enrollment: a new device applies its configuration before it downloads the configuration's apps, so its kiosk no
  longer waits for the downloads: it shows an app marked not installed until it arrives. A configuration with app
  permission rules shows that first apply as failed (app not installed), and the device under Needs attention, until
  the app installs, as it already does when an app is added to a configuration. No new agent needed.
- Agent: a configuration stopped midway (Android ending the check-in while it applied) is now applied to the end and
  saved, instead of being left half applied until the server sent it again (up to an hour later).
- Agent: a device whose stored configuration no longer reads reports it out of date, so the server sends it again,
  instead of reporting it applied.
- Agent: an app download that an HTTPS server redirects to plain HTTP fails with "refused redirect from HTTPS to
  <server>" instead of "HTTP 302".
- Agent: an app install logs its progress in logcat (how much it downloaded, how long that took, and how it ended),
  so a slow install can be told from a stuck one. Needs this release's agent (thanks @alessfi).
- Devices: a device whose check-in fails before the server picks its commands is no longer shown as Online (0.6.0
  covered a failure while storing its state only). A failure while sending the commands can still show it Online.
- Console: a device's configuration results name Screenshots, Factory reset and Safe Mode instead of showing their raw
  keys (`policies.screenshots` …).
- Native installs, `./setup.sh` and the update service try again a release download that GitHub's file servers refuse
  (HTTP 618), instead of leaving the install without the agent APK until later. The installers need curl 7.71 or newer
  for this, and with it retry any failed release download for up to a minute. Quick-start installs get the update
  service's retry after `docker compose pull && docker compose up -d`, since updates never replace it.

Under the hood
- Agent: the kiosk's background image decode no longer holds up the next one after it is replaced.
- Releases: an urgent patch can be tagged from a protected `maint/vX.Y` branch without `main`'s unreleased work
  ([RELEASING.md](https://github.com/MDMesh-app/MDMesh/blob/main/RELEASING.md#patch-releases)).

## v0.6.1 — 2026-12-01

Upgrading
- Device app settings: reading or saving a device's own app settings through the API now needs the role permission to
  edit device app settings, as the role editor says (thanks @jzelez, #221;
  [UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v061)).
- Native installs: the update downloads Tomcat from archive.apache.org; a host that can't reach it stops before it
  changes the install ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v061)).

Security
- Native installs: an update brings Tomcat to 9.0.124 (from 9.0.89), which fixes CVE-2026-77791 and other Tomcat
  issues. Docker installs have run 9.0.124 since v0.6.0.

Fixes
- Audit log: starting an agent rollout (with the agent and its canary devices), promoting it to the rest of the
  fleet, and cancelling it (Finish in the console) are now recorded, with who did it (#265).
- Legacy launcher QR codes (`LEGACY_DEVICE_API=1`): a device ID, group, customer name or `useId` with quotes or control
  characters no longer breaks the code.
- Library: an uploaded split APK bundle is named after the app label in its base APK, or its package name when it
  has no label, not the archive's filename, and shows the base APK's version name.
- The console now shows a device offline after 30 minutes without a check-in instead of 10. The agent checks in
  about every 10 minutes, later when Android's Doze holds it back, so healthy devices flickered offline (#185). The
  Deploy dialog, which called a device online for two hours, now uses the same rule and shows wiped devices as
  Wiped, and no longer lets you pick them. The Enroll page watches for new devices for 60 minutes instead of 30.
- Native installs and `./setup.sh`: a GitHub server error (HTTP 500, 502, 503 or 504), HTTP 429 or a timeout while
  looking up or downloading the release no longer leaves the install without the agent APK: the request is tried again
  for up to a minute, and if GitHub keeps failing the installer says so. A rate limit answered with HTTP 403, or a
  Retry-After longer than a minute, is not waited out. A stalled download now times out.

Under the hood
- Dependencies: PostgreSQL JDBC driver 42.7.15, swagger-jersey2-jaxrs 1.6.17 (server); vite 8.4.0, react-intl
  12.2.2, react-router 8.5.3 (console).

0.7.0 is a longer cycle, with patches in between.

## v0.6.0 — 2026-11-27

Upgrading
- From-source Docker installs: `./setup.sh --update` now backs up the database to `backups/` in the clone before it
  changes the install, this update included. It needs free space there of the database's size, and stops if it can't take the
  backup. Backups stay until you remove them
  ([OPERATIONS.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/OPERATIONS.md#backups-and-restore)).
- On its first start the server deletes the commands, state, events and locations of devices deleted before this
  release. No screen showed them ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060)).
- Quick start: `HEALTH_TIMEOUT` in `.env` sets how many seconds an updated server gets to answer before the update is
  rolled back (default 180, at least 30). Raise it before an update whose database work may take longer; to have it
  count for this update, get this release's supervisor first ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060)).
- Existing installs keep their mode. To move one behind your own proxy, see
  [UPGRADING, Changing the hosting mode](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#changing-the-hosting-mode).
- From source, with a `COMPOSE_FILE` or `COMPOSE_PROFILES` you edited by hand. `COMPOSE_FILE`: `./setup.sh` and
  `--update` now start only the files it lists, and no longer add `docker-compose.domain.yml` (ports 80 and 443). If
  that would close 80 or 443 on the edge, they stop before any container is touched: add `docker-compose.domain.yml` to
  the list in `.env` and run `./setup.sh` again before any update or rollback in the console. `COMPOSE_PROFILES`:
  `cloudflare` among several profiles now means the tunnel, which closes 80/443 unless the files `COMPOSE_FILE` lists
  publish them. The `.env` an installer wrote is not affected
  ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060)).
- On its first start the server removes the unused two-factor setting. An organization that had it on now signs in
  with the password alone, in the console and the API: have its users change their passwords. API tokens issued before
  the setting was turned on work again until they expire (24 hours after they were issued, by default); a password
  change ends them at once. A rollback puts the setting back with the old database ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060)).
- PostgreSQL and cloudflared now run exact images, pinned by digest: `postgres:14.25-trixie` (still PostgreSQL 14)
  and cloudflared 2026.11.2. From source, `./setup.sh --update` restarts the database for a few seconds. Quick-start
  installs keep the images they were set up with: update cloudflared with the step in UPGRADING at least once a year,
  as Cloudflare supports releases up to a year old ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060)).
- Forks that publish their own releases: record your release certificate's checksum in
  `release/agent-signature-checksum` before you tag, and have Arm64 runners for the image builds. Forks with their
  own server code: code that used the two-factor setting no longer compiles
  ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060-for-forks)).
- Forks with console extensions: an extension's own test that ends with an API call still unanswered now fails.
  End it with `await settled()`, new in `@mdmesh/console/testing`
  ([EXTENDING.md](https://github.com/MDMesh-app/MDMesh/blob/main/web/EXTENDING.md#testing)). `stubApi`'s answers now
  arrive a moment later: wait with `findBy…` or `settled()`, not `act(async () => {})`. The same goes for tests of
  your own in core ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060-for-forks-that-change-the-console)).

Heads-up
- The edge sends HSTS for a request that came in over HTTP only when a trusted peer says `X-Forwarded-Proto: https`
  (Cloudflare Tunnel, or a proxy in `TRUSTED_PROXIES`). A proxy of your own in front of port 80 without
  `TRUSTED_PROXIES` no longer gets HSTS added: list it in `TRUSTED_PROXIES`, or use the new proxy mode.
- The quick start refuses an install directory, or a file in it, that isn't yours (or root's) or that other users may
  write. For a directory of yours it shows the `chmod` to run; anything else, install into a directory of your own.
- The updater (Settings → Updates, and Roll back) and `./setup.sh --update` (also with `--allow-downgrade`) refuse
  a release before 0.6.0 while the install runs behind your own proxy, or while `TRUSTED_PROXIES` still says `host`:
  move the install back to its earlier hosting mode and set `TRUSTED_PROXIES=` first (either alone is still refused).
- Your own edge rules load only from files nobody but their owner can change (`site.d`'s owner's or root's,
  `chmod 644`, not a link); the edge leaves any other out at start, saying why in its log.
- New devices and rollouts get the agent of the release the server runs, never a newer one: update the server first,
  then roll out its agent from Settings → Agent rollout.

Security
- Kiosk mode: while a device is in kiosk mode, agent 0.6.0 answers app permission requests itself and protects the
  kiosk apps until kiosk mode ends. Affects agents up to 0.5.1 on Android 11 and newer
  ([GHSA-m47r-3wjg-qx79](https://github.com/MDMesh-app/MDMesh/security/advisories/GHSA-m47r-3wjg-qx79)). Update the
  agent on every kiosk device once the server is updated (Settings → Agent rollout). A device updated while in kiosk
  applies the change at once, with no server contact, and returns to its kiosk by itself within seconds; a one-app
  kiosk starts its app afresh. If a launcher-grid device may not be showing its kiosk after the update, exit kiosk and
  enter it again from the console ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060)).
- Devices in kiosk mode, those already in it when the agent updates included, change without leaving kiosk:
  - Apps get the permissions they ask for (camera, microphone, location and the rest) without Android asking the
    person at the device. App permission rules set to Deny still win. On Android 12 or later devices set up
    without letting the admin grant sensor permissions, the agent leaves requests for camera, microphone, location,
    physical activity and body sensors to Android, and denies the kiosk's apps the background ones (location and body
    sensors) they don't already have, unless an app permission rule covers them. This case is untested on hardware.
  - The kiosk apps can't be stopped, cleared or uninstalled from the device. `app.uninstall` of an app that is still
    in the kiosk is refused: take it out of the kiosk first.
  - Factory reset can't be started from the device's settings, even where the configuration says Allow; Allow
    takes effect when kiosk ends. A configuration applied in kiosk reports it as deferred, so the device shows "In sync
    (some settings deferred)". The result shown refreshes with the next configuration change, not when a device enters
    or leaves kiosk by itself. The console's Wipe still works.
  - Apps can't be installed from unknown sources on the device. Installs from the console still work.
  - When a configuration applied on the device couldn't fully set or lift this, the device page shows a "Kiosk
    protection" line (`kiosk.guard` on an older console).
- When kiosk mode ends, the device answers permission requests as it did before kiosk, the apps can be managed again,
  and Factory reset follows the configuration again. On a device that asked before kiosk, the permissions granted in
  kiosk stay granted and can be revoked in Android settings
  ([Kiosk mode](https://github.com/MDMesh-app/MDMesh/blob/main/docs/KIOSK.md#while-a-device-is-in-kiosk)).

New
- Install behind the nginx, Apache, Caddy or Traefik you already run: the quick start's third choice (or `--proxy`),
  with ready configurations for each. Thanks @lared3294, @detobel36.
- The quick start asks one plain question, how your phones will reach MDMesh; `--tunnel`, `--domain` and `--proxy` answer it.
- Your own edge rules: Caddy imports `site.d/*.caddy` from the install directory, and updates never touch it.
- A quick start that stopped part way (a failed pull, a slow first start) can be finished: run it again with
  `MDMESH_DIR=<its directory>`, and it carries on with the same `.env`.
- Arm64: the server, web and supervisor images are built for linux/arm64 too, so the quick start and one-click updates
  run on hosts such as Oracle Ampere (#205, thanks @sgofferj). Elsewhere, the quick start stops before pulling anything.
- Updates: a newer release this server can't install is shown as such, with the reason, what to do and any security
  fixes it leaves missing, instead of being offered as an update that then fails.
- Console extensions: menu items take `movesFocus` ([EXTENDING.md](https://github.com/MDMesh-app/MDMesh/blob/main/web/EXTENDING.md#listrowaction)).

Fixes
- With no rebranding set, password-recovery emails and the API's title say MDMesh, and `/rest/public/logo` answers
  404 instead of pointing to an upstream logo.
- Devices search finds IMEIs reported by current agents (either SIM slot, part of the number), and keeps the best
  matches when more devices match than one request returns.
- Enrollment keeps its agent through a restart with GitHub down: the updater keeps each release's signed manifest and
  agent. When it has none to give, the Enroll page says so instead of showing a QR code that can't work.
- Agent rollout: a rollout started before a server update still downloads its agent; a device already on a newer agent
  counts as updated; versions compare as numbers (0.10.0 is newer than 0.9.0); an agent newer than the server stops.
- Deleting a device or a customer deletes the device's commands, state, events and locations too. Before, a device
  added later with the same number showed them as its own.
- The API refuses to change the number of a device enrolled with the agent (`error.device.number.agent`), which would
  stop its check-ins.
- API: saving a configuration as `GET` answers it, or without `applications`, keeps its apps and main app instead of
  removing them ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v060)). A duplicate keeps "Enroll over mobile data".
- Bulk delete and bulk configuration or group changes apply to every selected device or to none, instead of failing
  part way while answering OK. Taking devices out of a group the user may not use is refused.
- Console: a clearer location path, with arrows and a key; Activity names the command and its result ("Lock: done");
  each action shows in one place; after a delete, focus moves to the next card or row.
- The quick start, or `./setup.sh` in a new clone, stops instead of taking over an install elsewhere on the machine,
  or starting over the data volumes of one whose containers are gone.
- The edge (Caddy) must stay up: the quick start and `./setup.sh` fail when it doesn't, and an update that breaks it
  rolls back. `caddy reload` keeps the trusted peers and, behind your own proxy, the HTTPS origin.
- Events: a device that was offline no longer loses all but 100 of the events it kept (the server update alone fixes
  it). A full agent buffer says how many events it dropped.
- Agent: check-ins wait 30 seconds for a busy server instead of 10. On Android 7 and 8, an HTTPS app download no
  longer follows a redirect to HTTP.
- Native: an update names the release the host runs, answering "no" keeps the previous log, and a clone ahead of the
  install says how to finish the update.
- Organizations with the upstream two-factor setting on can sign in again (Upgrading, above). The API no longer
  returns `twoFactor`, and ignores it in requests.
- Agent: a device that lost its stored configuration says so and is sent it again, instead of showing in sync for good.
- Check-ins and enrollment ignore a reported value the server can't store instead of failing, and a device whose
  state the database refuses still gets its commands.

Under the hood
- Licences: the server, console and agent carry LICENSE, NOTICE (with the written offer for GPL source) and their
  third-party licences; CI refuses a licence outside the allowed list and checks that changed upstream files say so
  ([policy](https://github.com/MDMesh-app/MDMesh/blob/main/docs/licenses/policy.md)).
- Console: groundwork for translations; no other language ships yet ([web/README.md](https://github.com/MDMesh-app/MDMesh/blob/main/web/README.md#translatable-text)).
- Agent protocol 1.12 (additive) ([VERSIONING](https://github.com/MDMesh-app/MDMesh/blob/main/proto/VERSIONING.md)).

## v0.5.1 — 2026-11-20

Upgrading
- Update every server: this is a security release, so it can't wait for 0.6.0. The updater (supervisor) is
  unchanged. Quick-start installs: apply the update from Settings → Updates. From source: `./setup.sh --update`.
  Native installs: `sudo ./setup.sh --update --native`. The agent fixes below need agent 0.5.1, which devices get
  from the server as usual.
- Account changes take your own password: scripts and API clients that create or delete users or customers, or change
  another account's password or email, must now send `oldPassword`. Everyone signs in to the console again once, and
  new accounts start with no access. Old audit records are masked in the background after the update: allow free disk
  space of about the size of `plugin_audit_log`, and with several servers on one database, stop them all first
  ([UPGRADING, v0.5.1](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v051)).
- Quick start: `MDMESH_VERSION` now takes 0.5.0 or later; for 0.4.0 it stops and names that release's own
  `quickstart.sh`, as it already did for earlier releases.

Heads-up
- With `LEGACY_DEVICE_API=1`, Headwind launcher devices need a configuration that no MDMesh agent device uses and no
  agent enrollment code enrolls into: the launcher's routes no longer serve such a configuration or create devices in
  it, and answer requests for an agent device with the launcher's device-not-found error
  ([UPGRADING, v0.5.1](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v051)).

Security
- Account access: admins limited to some device groups or configurations can't give or reach access beyond their own,
  and account changes take the current password. Secrets are masked in audit records, old ones included, and sign-in
  requests have size limits.
- Legacy device API (`LEGACY_DEVICE_API=1`): its routes no longer serve an agent device's configuration, and check
  their requests more strictly. Changing a device's groups stays within the user's own customer.
- CVE-2026-114938 (OpenJDK Base64, x86_64 with AVX-512): the server runs with `-XX:-UseBASE64Intrinsics` on Docker
  and native installs. The Docker image moves to Temurin 17.0.21.1, and the native installer's own JDK to 17.0.21.1;
  `--update` upgrades a distribution JDK 17 when a fixed one is available. To protect a server before you update:
  [UPGRADING, v0.5.1](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v051).
- Thanks to @lared3294 for the report.

Fixes
- Commands: the server refuses a command, Install configuration apps and Retry apply for a device marked Wiped
  (`error.agent.command.wiped`), and a bulk command skips it. Only the console's greyed-out buttons stopped them before.
- Bulk commands refuse `app.uninstall` and `app.setHidden` as they refuse wipe and passcode reset: one device at a time,
  from its page.
- Agent: app installs and agent updates no longer fail with `apk fetch failed: timeout` on slow Wi-Fi. A download now
  waits up to a minute for data, not 10 seconds, and has no limit on its total time (#174).
- Native: `sudo ./setup.sh --update --native` over an install asks nothing: it keeps the data, base URL and port, and
  says `native update, <from> → <to>`. The update from 0.5.0 still asks once (add `-y` to skip).
- `./setup.sh --update` no longer refuses a clone on a release branch (`release/vX.Y.Z`) as "ahead" of that release
  once it is squash-merged: a clone on an older release moves on; only one newer than the release needs `--allow-downgrade`.
- Agent: a settings file damaged by the device's storage (after a power loss) no longer makes every kiosk and
  configuration command fail with "Unable to parse preferences proto." or crash the kiosk screen. The agent keeps a
  copy of each file and restores it, or the configured kiosk, and the device page shows a `storageRecovered` event
  (#220).
- Agent: Factory reset from the console lifts the configuration's Factory reset: Block for the wipe, and puts it back
  if the wipe can't start or the device hasn't reset within 10 minutes. Some vendor recoveries honour the block and
  stopped mid-wipe (HyperOS, #222). Until the device resets, for at most 10 minutes, commands other than configuration
  changes and another wipe are reported expired, not run.
- Agent: Lock on a device with no screen lock set still turns the screen off, and its result now says the device isn't
  protected.
- Agent: after a boot or an agent update, the agent re-applies the newest configuration the server sent, not the last
  one it applied in full. Before, a configuration with one failed setting could have its other settings undone by a
  reboot. Until such a configuration applies in full, the device reports it as not in sync, so the server re-sends it.
- Console: a configuration the device reports out of date now shows as "Out of date on the device", with the cause
  when the device reported one (storage recovered, a factory reset that didn't start, a failed re-apply). It showed
  "Reset by device (Wi-Fi turned back on)", which named only one of the causes.
- With `LEGACY_DEVICE_API=1`, the launcher's sync works for a configuration without a kiosk exit PIN.

Under the hood
- Dependencies: Jackson 2.23.0 (server); vite 8.3.8, @vitejs/plugin-react 6.3.0 (console).

## v0.5.0 — 2026-11-17

Upgrading
- Quick start: before you apply 0.5.0 (**Update server and console** in Settings → Updates, or an automatic update),
  run `docker compose pull supervisor && docker compose up -d supervisor` in the install directory, when no update or
  rollback is running (Settings → Updates, or `/recovery`). The 0.5.0 supervisor then applies this update, pinned by
  digest, and can roll it back. A supervisor from before 0.5.0 can't restore over 0.5.0's new tables: its rollback,
  automatic or from Roll back, stops with the database unchanged and the server stopped. Old supervisor already
  applied 0.5.0 and you want 0.4.0 back? Run the same command, then Roll back on `/recovery` ([UPGRADING,
  v0.5.0](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v050)).
- Quick start, if the old supervisor already applied 0.5.0 and you keep 0.5.0: run
  `docker compose pull && docker compose up -d` once. Server updates never replace the supervisor, so one from before
  0.5.0 keeps applying every later update by tag, unpinned. From source, or with `SUPERVISOR_VERSION` set by hand, see
  [UPGRADING, v0.5.0](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v050).
- On its first start, 0.5.0's server adds to the database:
  - columns: `devices.wipedAt` and `devices.agentEnrollAttemptHash`; `configurations.camera`,
    `configurations.locationServices`, `configurations.backgroundImageFileId`, `configurations.backgroundImageSha256`,
    `configurations.backgroundImageFit`, `configurations.backgroundImageFocalX` and
    `configurations.backgroundImageFocalY`; `device_state.kioskGeneration` and `device_state.kioskReturnGeneration`;
    `applicationVersions.requestedPermissions`;
  - indexes: on `devices.agentEnrollAttemptHash`, on each customer's devices by enrollment time, and on
    `configurations.backgroundImageFileId`;
  - tables: `configurationAppPermissions`, and `agentEnrollmentKey`, whose one row the server fills with a random key
    on first use.

  Devices wiped before the update aren't marked Wiped.
- On the same start, the server adds three columns to enrollment tokens (`maxUses`, `useCount`, `revokedAt`) and
  stores the tokens hashed. Existing codes stay single-use and keep working, except on PostgreSQL older than 11, where
  they stop: make a new code on the Enroll page. A 0.4.0 server started on the upgraded database, without restoring
  the backup, refuses every code made before then; a rollback that restores the pre-update backup keeps the codes
  working ([UPGRADING, v0.5.0](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v050)).
- Passwords are now stored as bcrypt. Existing ones keep working and are converted at each user's next sign-in; the
  server widens `users.password` to 100 characters for them. A rollback restores the pre-update backup, so passwords
  work on 0.4.0 as they did before the update (a password changed since then is back to the old one). A 0.4.0 server
  started on the 0.5.0 database without restoring the backup can't check a converted password, an admin's included,
  so restore the backup instead ([UPGRADING, v0.5.0](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v050)).
- From source and native: 0.4.x has no `--update`, so move the clone to 0.5.0 once with
  `git fetch --tags && git checkout v0.5.0 && ./setup.sh --update` (native:
  `git fetch --tags && git checkout v0.5.0 && sudo ./setup.sh --update --native`). From then on, update with
  `./setup.sh --update` (native: `sudo ./setup.sh --update --native`).
- There is a new agent, 0.5.0: roll it out from Settings → Agent rollout. Much of this release needs it; devices
  on older agents keep working ([UPGRADING, v0.5.0](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v050)).
- When a device first checks in with agent 0.5.0, it gets one config.apply: its configuration now includes app
  permission rules (`appPermissions`, `[]` when there are none), so its revision changes once. This is harmless:
  without rules, nothing changes on the device.
- Native: the installer now stops, before it changes anything, on a command-line option it doesn't take, and on a
  `REPLACE_DATA` other than `yes` or `no` or an `ASSUME_YES` other than `1` or `0` (empty means not set). Before 0.5.0
  it ignored the option, read another `REPLACE_DATA` as Keep and another `ASSUME_YES` as ask. Check scripts that run
  it unattended.
- Native: restoring a backup with the documented command needs PostgreSQL 15 or newer, and the installer now warns
  on an older one. Native has no one-click rollback, so move to PostgreSQL 15 first if you may need to go back
  ([OPERATIONS](https://github.com/MDMesh-app/MDMesh/blob/main/docs/OPERATIONS.md#backups-and-restore)).

Heads-up
- Console extensions: `Select` is now a listbox button, not a native `<select>`. It takes a single select's props
  (`<option>`/`<optgroup>` children, `value` or `defaultValue`, `name`, `required`, `form`, `autoComplete`,
  `disabled`; handlers, `style`, `tabIndex`, `autoFocus`, `data-*` and `aria-*` go to the button). `onChange(e)` gets
  an object with `target.value`, `target.name`, `preventDefault()` and `stopPropagation()`, not a native event. Its
  `ref` is a `SelectHandle` (`value`, `name`, `disabled`, `required`, `focus()`, `blur()`); in 0.6.0 `ref` becomes the
  button, which the new `triggerRef` gives now. Until 0.6.0, `native` (or `multiple`, which implies it) draws the old
  native select, with a native change event and the element as `ref` ([EXTENDING](https://github.com/MDMesh-app/MDMesh/blob/main/web/EXTENDING.md)).
- Console extensions: the Overview's `main` and `aside` cards now stack in two independent columns (all `main` cards
  in the wide one, all `aside` cards in the narrow one), so an `aside` no longer joins the row of the `main` card
  before it. On the first-run Overview, extensions' `stat` tiles still show.
- Console extensions: deprecated, and removed in 0.6.0: `Select` `native` and `multiple`, `Button` sizes
  `xs`/`xl`/`hero`/`auth` (drawn as `sm`/`lg`), `Card` paddings other than `default`/`rows`/`list`/`none` (drawn as
  `default`), and the board tokens (`--fs-*`, `--radius-sm`/`md`/`lg`, `--space-0`/`1h`/`2h`/`3h`/`5`, `--shadow-*`,
  `--page-pad`, `--main-max`), whose values now come from the new scale; and, ignored from now on, `Button` `strong`,
  `IconButton` `tone`, `Card` `radius`, `CardHeader` `size`, `PageHeader` `subtitleMaxCh` and `actionsGap`, and
  `Checkbox` `size`. `Card` `gap` now rounds to 8, 12, 16 or 24 and is no longer set as an inline `style`.
- The agent is now called **MDMesh** on the device (was MDM Agent): in the app drawer, Settings → Apps, the
  device admin list and the device's Apps tab in the console. Its icon is new too: a white square on dark (was a white
  shield on blue). It's the same app, so it updates in place. Needs agent 0.5.0.
- Kiosk: the launcher keeps its text readable. If a configuration's kiosk text color has less than 4.5:1 contrast
  with its background (the minimum for readable text), the device uses a readable color instead, so some brand
  pairs show dark text (white on a bright red, for example). The background is always drawn solid (transparency is
  ignored). Needs agent 0.5.0.
- Agent 0.5.0: when the server has been unreachable for a while, a device's live connection can take up to 5 minutes
  to come back (it was up to 1 minute), so Sync now may say the device isn't connected a little longer. The connection
  comes back right away when the device's network returns or its next check-in gets through, and devices retry at
  random times so they don't all reconnect at once after a server restart. Check-ins are not affected.
- Kiosk exit PINs are now 6 to 12 digits. A configuration whose PIN doesn't follow that keeps working on its devices,
  and still saves while its PIN stays as it is; the console marks it **Old PIN**. A new or changed PIN, and a custom
  kiosk's PIN, must follow the rule. Devices on agent 0.5.0 ask for a PIN of digits on a number pad (an old PIN keeps
  the full keyboard). API: a `kiosk.enter` whose `password` isn't 6 to 12 digits is refused; send
  `"configuredPin": true` to use each device's configuration PIN, as the console's Return to configured kiosk does.
- Kiosk: wrong exit PINs now lock the exit in rounds. The 5th wrong PIN locks it for 1 minute; each 3 more lock it
  for 5 minutes, then 15 minutes, then 1 hour; after that every wrong PIN locks it for another hour (it was: from the
  3rd wrong PIN, every one, up to 1 hour). A new exit PIN or **Clear PIN lockout** ends a lockout. A lockout under
  way when the device updates is kept. Needs agent 0.5.0.

Security
- Updates applied by a 0.5.0 supervisor, and the quick start, run the server, web and supervisor images by the digest
  the signed release names, so an image replaced in the registry is never run.
- The quick start checks every file it downloads from the release against the signed manifest, and stops instead of
  falling back to `main` or `:latest` when the release can't be found or doesn't verify. It needs OpenSSL 3.0+, or an
  older OpenSSL and `minisign`.
- The installers create .env and the other files that hold secrets as readable only by their owner from the start,
  and a setup.sh re-run makes an existing .env owner-only again.
- setup.sh re-runs read `.env` without running it as a script, so `bash -x ./setup.sh` no longer prints its
  passwords and secrets. Values are read as before, quotes and escapes included; a line whose value the shell would
  compute (a `$` or backquote) stops setup.sh, naming the line.
- Passwords are stored as bcrypt. Each is converted at its user's next sign-in. Sign-in is unchanged for the console
  and API clients; a new password sent through the API must be the MD5 hex the console sends, as account creation
  already required.

New
- Docs: new guides to [Kiosk mode](https://github.com/MDMesh-app/MDMesh/blob/main/docs/KIOSK.md) and
  [Configurations](https://github.com/MDMesh-app/MDMesh/blob/main/docs/CONFIGURATIONS.md).
- Kiosk: **Clear PIN lockout** on the device page lets staff try the exit PIN again right away after too many wrong
  PINs. It needs permission to edit devices and is in the audit log; sent to an offline device, it runs at its next
  check-in. Needs agent 0.5.0.
- The console has a new look: calmer, with comfortable spacing, one type and spacing scale, one table, one set of
  controls, and menus, dialogs, tabs and pages that move instead of snapping. Lists show 48px rows with their actions
  on hover; Devices has one toolbar with a Filter menu; configurations show as cards; the Overview is laid out in two
  columns and the device's Telemetry tab on one grid; pages load with placeholders at their real size instead of
  "Loading…" and never show 0 for a number they don't know yet. Button and menu labels no longer end in "…". An
  unknown address says "Page not found" instead of opening the Overview. The browser tab has an MDMesh icon.
- Devices: once a device is selected, a click on a row or card selects or clears that device (its name still opens
  it), and Shift-click, or Shift+Space on a checkbox, selects every device between it and the one you picked last,
  or clears them if that one is cleared.
- Settings shows a ready update's release notes by version: a one-line summary, the items grouped, and a "Security
  fixes" label on a release that has a Security section.
- When the update on offer skips a release that fixed security issues, the console says so in amber: the sidebar and
  Overview cards say the update "includes security fixes from 0.5.1 that this server is missing", and Settings →
  Updates names the releases, with a link to their notes. Each release's signed manifest lists the releases with a
  Security section (`securityReleases`); the warning needs the 0.5.0 supervisor.
- Destructive confirmations name what they do ("Factory reset", "Delete configuration"), and one action has one
  name everywhere ("Lock", "Ring", "Sync now", "Needs attention").
- From source and native: `./setup.sh --update` moves the clone to the newest release, checked against its signed
  manifest like the quick start, then runs that release's setup.sh. It stops on a manifest that doesn't verify or
  names no commit, and on local changes; a tag without a published release is skipped. New installs (DEPLOY) clone
  and run `./setup.sh --update` too. It needs `git`, `curl` and `openssl` 3.0+ (or an older `openssl` and `minisign`),
  and says which are missing first; as root with `--native` it installs them, waiting up to 5 minutes if another apt
  run holds apt's lock.
- Installers check answers typed at a question with the same rules as answers given in advance, and ask again when
  one fails them.
- The console's update steps for source and native installs show `./setup.sh --update`.
- Installers: every question can be answered in advance, with `MDMESH_*` variables or an answers file, and
  `MDMESH_NONINTERACTIVE=1` runs with no questions at all. `MDMESH_DRY_RUN=1` checks the answers and shows what a run
  would do. An answers file must be owned by you or root and give no access to group or others (for example
  `chmod 600`). See [DEPLOY](https://github.com/MDMesh-app/MDMesh/blob/main/DEPLOY.md#answering-the-questions-in-advance).
- Enroll: devices that enroll while the page is open show under the code, with a link, first as "Enrolled, getting
  its configuration…", then Online, or "Enrolled, hasn't checked in yet" when they haven't checked in after 10
  minutes, so you see the device you just set up arrive without going to Devices. After 30 minutes the page stops
  looking; Look again starts it again. Needs server 0.5.0, not a new agent.
- Configurations can allow or block the camera. Block covers every app, kiosk apps too. Switching from Block to Not
  managed gives the camera back on agent 0.5.0; on older agents, choose Allow to lift a block (thanks @letternumber).
- Kiosk: staff can tap Return to kiosk in the MDMesh app after leaving with the exit PIN, even offline. It shows
  only when the device's configuration enables kiosk, asks first (and warns when that kiosk has no exit on the
  device), and tells the server at once when online. Once staff use it, the console stops offering Return to configured
  kiosk for that device until a later kiosk exit, custom kiosk or configuration apply. Needs agent 0.5.0; no server
  update needed (thanks @tisign).
- Enroll: one code can set up a batch. Choose Devices (one, or up to 10, 25 or 100) and Valid for (24 hours to 30
  days); a code for several devices works for anyone who has it until it expires or its devices are used up. The
  default is still one device for 24 hours, the code to send to one person. **Stop all codes** ends every code that
  still works, and when you make a new code, the page says so if the batch code it replaces still works. Codes are
  stored hashed, making and stopping them is in the audit log, and the server log names the code each device enrolled
  with. The API takes `maxUses` and `validHours` on `POST /rest/private/agent/v1/token`, and
  `POST /rest/private/agent/v1/token/revoke-all` (thanks @alessfi).
- Configuration → Network can manage Android Location services, separately from MDMesh's Location reporting, on
  Android 11+ Device Owner devices. Needs agent 0.5.0 (thanks @letternumber).
- Kiosk: a configuration can show a background image behind the kiosk launcher. Choose it in the Kiosk section: a PNG,
  JPEG or WebP image, at most 10 MB and 16 megapixels. Devices download it only over HTTPS (with an `http://` server
  address they keep the background color), check it by its SHA-256, and keep the color if it can't be shown. The
  editor shows the current image (size, upload date, short SHA-256) with Replace and Remove, and previews the launcher
  over it on a phone and a tablet, turned either way, with the text contrast it reaches. The launcher dims the image
  only lightly (at most 30%, as much as the Exit button needs to stand out at 3:1) and puts a plate of the background
  color behind each text that needs one to read at 4.5:1, solid over busy texture. The preview grid has the
  configuration's apps in the device's order, named as in the configuration (a device leaves out apps that aren't
  installed and shows each app's own label). Labels break between words as on the device, End of list shows the grid
  scrolled to its end, clear of Exit, and a single-app kiosk shows its pinned app over the image. Choose Fill (cropped
  around a focal point you set by clicking, dragging or with the arrow keys) or Fit (the whole image, letterboxed in
  the background color). Agents before 0.5.0 ignore the image and keep the background color. Choose from uploaded
  images lets you reuse one without uploading it again, or delete one nothing uses. Large photos are scaled to at most
  3840 px before upload, and their location, camera details and other metadata are removed before devices get them.
  The device page names the image its configuration sets. The download starts as soon as the kiosk is applied, so the
  image is usually ready when the launcher shows. Needs agent 0.5.0 (thanks @letternumber).
- Configurations can Grant or Deny an app's runtime permissions (camera, location, microphone, contacts, SMS and
  more), under each installed app in the editor; Default removes MDMesh's override. The choices come from the APK
  uploaded to the server. Needs agent 0.5.0 on a Device Owner device: a device on an older agent applies the rest of
  the configuration and shows as out of sync while the configuration has a rule (thanks @letternumber).
- Settings → Users & roles: create, edit and delete console accounts, choose the devices and configurations each
  can reach, and edit roles and their permissions (thanks @lared3294).
- A wiped device shows as **Wiped** instead of Online and then Offline, and is left out of the counts, Needs attention
  and rollouts; the Devices list's Wiped filter shows it (thanks @Przemek-Magic).
- Sync now and console commands say when the device isn't connected and will get the command at its next check-in.
- Agent: its dialogs (Return to kiosk, Exit kiosk, Exit locked) follow the device's light or dark setting and use
  the console's look, the same on every phone. An open dialog comes back after the device is rotated, unless
  kiosk was turned off meanwhile. Needs agent 0.5.0.
- Agent: Exit kiosk is easier to use. A wrong PIN shows in the dialog, which stays open and says how many tries are
  left before the exit locks; the PIN can be shown while typing, but not copied or shared. The prompt closes and
  clears what was typed when the screen goes off or another app opens, or after a minute without typing. After too
  many wrong PINs, Exit locked counts down to when the exit can be tried again, and closes then (or after a minute).
  Needs agent 0.5.0.
- Agent: its notifications have sharp MDMesh status bar icons, and its app icon follows themed icons on Android 13
  and later. Needs agent 0.5.0.
- Agent: the MDMesh status screen follows the device's light or dark setting and uses the console's look: a device
  card, a Kiosk card with Return to kiosk, and a callout that stays on screen when a return fails (it was a
  short-lived message). Needs agent 0.5.0.
- Kiosk: the launcher grid has pressed highlights, two-line app names (three with a larger font) and as many
  columns as fit, also after rotating; its empty, loading, "App closed" and idle screens and the Exit kiosk button
  use the kiosk's own colors and stay readable on any background. Needs agent 0.5.0.
- Agent: the status screen, dialogs and kiosk launcher are easier to read and use: darker secondary and status text,
  no text under 13sp, a visible focus ring for keyboards and D-pads, full-size copy buttons, and TalkBack reads
  headings, each fact with its label, and a failed return or stuck enrollment as it appears. Needs agent 0.5.0.
- Each release now publishes `quickstart.sh`, with its SHA-256 in the signed manifest. The README's install command
  runs the latest release's copy instead of `main`'s; DEPLOY.md has one that checks it against the signed release
  first and installs exactly the release it checked
  ([DEPLOY.md](https://github.com/MDMesh-app/MDMesh/blob/main/DEPLOY.md#option-a--quick-start-no-clone-published-images)).

Fixes
- Retry apply on the device page sends the configuration again right away. It used to only make the device check in,
  and after a failed apply the server waited an hour before sending it again. The automatic retry still waits the hour.
  API: `POST /rest/private/agent/v1/devices/{deviceId}/retryConfig`.
- Rollback and restore: the database is emptied before the backup is loaded, in the same transaction. The dump's own
  DROPs failed when the update had added a table that refers to an older one, so the rollback stopped (nothing
  changed). The by-hand restores in the docs, and the command the native installer prints next to each dump, do the
  same.
- Files: uploading a file again with the same name and the same content returns the file already there instead of an
  error.
- Apps: an .xapk or other split-APK bundle whose APKs are stored uncompressed now uploads instead of failing to
  unpack, and a damaged APK inside a bundle is refused (thanks @detobel36).
- Apps: a bundle whose APKs unpack to more than 4 GB in total is refused before anything is written, and a refused
  bundle upload says why in plain words.
- Enroll: the page warns before you hand out a QR code devices can't use: the console is open at localhost, over
  `http://`, at a local address, or at another address than the server's `BASE_URL` (devices keep the address in the
  code until a factory reset). Wi-Fi a device can't join from a QR code (a secured network entered without its
  password, a WPA password that isn't 8 to 63 characters, a WEP key of the wrong length, enterprise EAP) is left out of
  the code with the reason, instead of stopping setup at the Wi-Fi step.
- Agent: on Android 12 and later, a device enrolled by QR reports the same hardware id from its first contact, so
  re-enrolling it after a factory reset is flagged as the same device. Needs agent 0.5.0.
- Agent: while a device can't enroll, its screen says why and what to do (code used up or expired, server not
  found, certificate not trusted, device date wrong, Wi-Fi asking for a sign-in, `http://` address) instead of an
  error key or exception text. Needs agent 0.5.0.
- Agent: a server address in the QR with spaces, a trailing slash, no `https://` or a path now works, and one that
  isn't an address is reported on the device instead of the agent quietly trying a placeholder host. Needs agent
  0.5.0.
- Enroll: the server log says why it refused a device's enrollment (unknown, expired, used up or stopped code), so
  "my code doesn't work" can be answered from the log.
- Enroll: when the network drops just as a device enrolls, or the agent gives up waiting and tries again while the
  server is still enrolling it, it no longer stays on "Enrolling…" with a code that reads as already used, or takes a
  second device's place on a batch code. Its retry gets the device it already created, with the same credential, so a
  late duplicate of the request can't lock it out; once its code is stopped, no enrollment resumes. If the server
  refuses a new device's credentials before its first check-in, the agent gets them back by resuming its enrollment
  (never by making another device); if that isn't possible, the agent's screen says the device has to be enrolled
  again, until a check-in succeeds. Needs agent 0.5.0 and server 0.5.0; older agents enroll as before.
- Enroll: each enrollment is now one database transaction. A server error, restart or lost database connection part-way
  through no longer leaves a device in the list that can never check in, or uses up the enrollment code: nothing is
  kept and the agent tries again.
- Enroll: on an install with several customers, enrolling with a code now respects the customer's device limit, as
  other ways of adding devices already did, and devices added at the same moment through the console, enrollment or
  on-demand creation can no longer together pass it. A device over the limit isn't added and says the organisation has
  reached its device limit; it enrolls by itself once there is room (agent 0.5.0; older agents just keep trying).
- Audit log: on Docker installs, entries show the client's address instead of the edge container's (thanks
  @Przemek-Magic).
- Agent: on Android 15 the status screen and the kiosk no longer draw under the status and navigation bars, where
  the kiosk's Exit kiosk button could be hard to reach. Needs agent 0.5.0.
- Kiosk: after someone leaves kiosk on the device with the exit PIN, the agent checks in right away, so the console
  shows kiosk off without waiting for the next heartbeat. Needs agent 0.5.0 (thanks @letternumber).
- Agent rollout: when every device is in the canary, the rollout finishes once they've updated instead of staying
  open, and Settings stops offering the same agent again. Such a rollout shows Finish rollout instead of Promote: use
  it if a device can't update (thanks @letternumber).
- Agent: commands like an app scan, app icons or an install no longer run on the thread the kiosk home screen uses, so
  the kiosk stays responsive while they run. Needs agent 0.5.0.
- Agent: after the screen turns off and on, or the network drops, the agent keeps one connection to the server
  instead of sometimes opening a second one or leaving one open. Needs agent 0.5.0.
- Agent: the 10-minute heartbeat keeps its pace when the device's clock is corrected, for example right after setup.
  Needs agent 0.5.0.
- Agent: device events (boot, app installed, and so on) are no longer lost when two arrive at once or when the agent
  is stopped during a check-in. Needs agent 0.5.0.
- Agent: a 10-minute heartbeat that arrives while an install or another check-in is still running no longer keeps
  Android waiting, which could get the agent stopped. The device stays awake for up to about 10 minutes while the
  install finishes, so its result usually reaches the console right away. Needs agent 0.5.0.
- Agent: a device deleted in the console no longer reconnects to the server about once a minute forever; it waits
  longer each time, up to 5 minutes. Needs agent 0.5.0.
- Agent: if Android stops the agent's service, it comes back within 10 minutes (with its notification). Needs agent
  0.5.0.
- Agent: APK downloads left behind by an interrupted install are removed when the agent next starts or installs an
  app, and otherwise by the agent's regular heartbeat once they are an hour old. Needs agent 0.5.0.
- Agent: the device timeline no longer shows a network change each time the agent's service starts. Needs agent 0.5.0.
- Console accessibility: inputs, icon buttons, toggles, status dots and bars reach 3:1 contrast in both themes, help
  and status text is darker, the selected tab, section and page are outlined, and disabled settings stay readable.
- Console: a toast waits while you point at it or tab into it, can be dismissed (Escape too), and a failure stays 30
  seconds. A repeated message shows once with a count. Three show at once (two on a phone 360px wide or less) and the
  rest wait behind "N more": a failure gets its full 30 seconds once it shows, while a success or warning still goes
  after its 5 seconds, even unseen. Toasts sit above the Save bar.
- Enroll, for screen readers: each device that enrolls or changes state is announced once (several at once are
  counted), and so is the page stopping looking, each time. The Wi-Fi notes are read as they change, including when
  Security goes from Open to WPA.
- Console: the device's Location tab lists its locations under the map, for keyboards and screen readers, and a
  table that scrolls sideways can be reached with Tab.
- Console on phones: device names and reasons wrap instead of being cut off, main buttons and menu items are 44px
  tall, and the top bar no longer covers the field you tab to.
- Console: the sign-in pages and a device that can't be found name the browser tab.
- Kiosk: a single-app kiosk reopens its app once when it is closed, instead of starting it twice, and rotating the
  device or changing the font or display size no longer restarts the kiosk screen. Needs agent 0.5.0.
- Kiosk: when the exit PIN is right but the device can't leave kiosk just then (for example when its
  storage is full), the launcher says so instead of doing nothing. Needs agent 0.5.0.
- Configurations: the built-in Background (Agent) Mode template no longer describes itself as Headwind MDM. On an
  existing server the database updates its description on start, unless you have changed it.

Under the hood
- Console: menus, dialogs, selects, popovers and tooltips are built on Radix Primitives. Every color, size, space,
  radius, shadow and timing comes from `web/src/tokens.css`, and `npm run lint:css` (stylelint, in CI) rejects any
  other value. New for extensions: `Grid`/`GridCell`, `Skeleton`, `ErrorState`, `Tooltip`, `Popover` and `useStickyValue`,
  and the role tokens (`--text-ui`, `--control-md`, `--radius-control`, `--space-*` and the rest).
- The release manifest records the tagged commit, which `setup.sh --update` checks the tag against. CI tests
  `--update` against signed fixture releases.
- `install/options.json` lists the installers' questions and answers, for the website's install guide. CI checks it
  against the scripts with dry runs.
- The kiosk background image's address is built from the server's current address each time a configuration is sent
  (config.apply) and each time Enter kiosk is queued (`kiosk.enter`, one device or many), so after moving the server to
  HTTPS or another domain you don't have to choose the image again. The adaptive scrim is documented in
  `docs/kiosk-background-scrim.md`, with test vectors (`proto/vectors/kiosk-scrim.json`) the console and the agent
  both pass. `GET /rest/private/configurations/backgroundImage/{fileId}` describes an image as devices will get it.
- NOTICE now says which parts of the agent are ported from Headwind MDM, and those files carry its license header.
- Console: a new color token for extensions, `--control-border`, the 3:1 edge for icon buttons and selected
  items. `npm test` checks every token pair's contrast, which component edges must be 3:1, and runs axe on each page;
  `scripts/shots/a11y.mjs` runs axe, a keyboard walk and reflow checks on the built console in both themes at 1280,
  640 and 320px, and CI runs its quick pass.
- Agent: the APK carries English resources only (about 90 KB smaller), and its screen text lives in string
  resources.
- Agent protocol 1.6 and 1.7 (additive): config.apply `policies.locationServices`, and the `appPermissions` section
  with the `app.runtimePermissions` capability.
- Agent protocol 1.9 (additive): the enroll request's optional `enrollAttempt` and `resumeOnly`, the enroll response's
  `resumeSupported`, `error.agent.enrollment.notResumable`, and the retryable enroll errors
  `error.agent.enrollment.failed`, `error.agent.enrollment.inProgress` and `error.agent.enrollment.deviceLimit`. New
  console API: `GET /rest/private/agent/v1/devices/enrolled`.
- Agent protocol 1.10 (additive): `theme.backgroundImage` may carry `fit` and `focalX`/`focalY`, sent only when not
  the default. `GET /rest/private/configurations/backgroundImages` lists a customer's kiosk images and
  `POST /rest/private/configurations/backgroundImages/{fileId}/delete` deletes an unused one.
- Agent protocol 1.11 (additive): the `kiosk.clearPinLockout` command and the `kioskClearPinLockout` device
  capability. The server holds the command from agents that don't advertise it.
- Dependencies: Room 2.8.5, WorkManager 2.12.0, Retrofit 3.0.0, AppCompat 1.8.0, desugar_jdk_libs 2.1.5 (agent);
  Jackson 2.22.4, Guava 33.8.0, commons-codec 1.23.0, ActiveMQ 5.19.12, classgraph 4.8.200 (server); vite 8.3.6,
  @vitejs/plugin-react 6.2.1, vitest 5.1.0, jsdom 31.0.0 (console); Caddy 2.11.9; docker/login-action 4.8.0,
  setup-java 6.2.0, softprops/action-gh-release 3.0.4.

## v0.4.0 — 2026-11-03

The console is new and replaces the old one. Every page was rebuilt, and each page loads only when it's opened.
- **Overview** (now at `/`): counts that open the Devices list filtered, a Needs attention list with one action per
  device (Sync now, Update agent or Open device), and sync per configuration. It refreshes while its tab is open.
- **Devices**: an Attention filter with each device's reason, sorting, pages, and Sync now and a menu on each row.
- **Device page**: details in a column beside the tabs, a new Apps tab, and Retry apply when its configuration isn't
  applied.
- **Configuration editor**: its own address (`/configurations/12`), a count of changes per section, Discard and Save
  and apply in a bar, and a prompt before you leave with unsaved changes.
- **Apps**: the Library is a table, with a source filter and the configurations each app is used in.
- **Settings** has Change password and a Match system theme; Density is gone for now. **Enroll** has a full-screen QR.
- On phones the Devices list turns into cards, section lists scroll sideways and the save bar sits at the bottom.
- Server updates show in a card in the sidebar. The fonts ship with the console: nothing loads from Google Fonts.

Upgrading
- Update the server: Settings → Updates (quick start), `git pull && ./setup.sh` (from source), or
  `git pull && sudo ./setup.sh --native` (native). The database updates itself on start (three new columns and an
  index), and there is nothing new to set. No device re-applies its configuration, and the update queues no app
  installs.
- There is a new agent, 0.4.0: roll it out from Settings → Agent rollout. Alerts on QR-enrolled devices and the
  connectivity mode need it. Rolling back to 0.3.9 is safe:
  [UPGRADING, v0.4.0](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v040).

Heads-up
- Apps added to a configuration now install on its devices at their next check-in, without Install config apps.
  Apps it already had are not sent again (thanks @letternumber).
- The console now hides the pages and buttons a user's role can't use, which the server already refused. A link to
  a hidden page says "You don't have access to this page". What each permission shows:
  [UPGRADING, v0.4.0](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v040).
- A role change reaches an open console when its tab is shown again or the page is reloaded, with no new sign-in.
- Old bookmarks still work: `/dashboard` opens the Overview at `/`, and `/configs` opens `/configurations`.
- Forks: the console's page files moved, so a patch to a v0.3 page won't apply, and the console build stops on a
  v0.3 file left in the tree. Each file's new place, its slot and what to check after the merge:
  [UPGRADING, v0.4.0 for forks](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#v040-for-forks).

Security
- Sign-in starts a fresh session, and so does changing your own password.
- Audit log: requests from API clients are recorded with their user, and a request is recorded however its path is
  spelled.

New
- Connectivity per configuration (Configuration → Network): Always-on keeps the agent's live connection up, so
  commands reach a locked phone without waiting for its next check-in. "—" leaves each device's own mode. Needs agent
  0.4.0 (thanks @Przemek-Magic).
- Device page, Apps tab: the apps with a launcher icon from the device's latest scan, with search, a system-apps
  filter, Export CSV and Scan now (thanks @Przemek-Magic).
- The Location tab has a time range: the last hour, 24 hours or 7 days, or All (the default). A range shows its
  newest 500 fixes at most and says when it hits that cap; All shows the newest 500, as before (thanks @Oxym0r3).
- Audit log: device commands, such as wipe, lock, PIN reset, kiosk and alert, and Install config apps, are recorded
  with who sent them, from where and to which devices. Their settings are not, since they can hold a password
  (thanks @Przemek-Magic).
- **Console extensions for forks**: pages, device tabs, configuration and Settings sections, Overview cards, and list
  columns and actions, added in `web/src/extensions/<id>/` without editing core files. The guide is
  [EXTENDING](https://github.com/MDMesh-app/MDMesh/blob/main/web/EXTENDING.md).
  A breaking change to their API (`@mdmesh/console`) gets one release of deprecation first.
- **Server plugins for forks** go in `plugins/fork/<id>/`. For the customers it is on for, a plugin can check its data
  in a configuration's new `extensions` object on save, and add `x.<plugin>.<key>` policy keys to what devices apply.
  The device page names such a key in words (`x.netaccess.blockTethering` is "netaccess: block tethering").
- What's new: after an update, the console shows the new version's notes once in each browser, but not on a
  browser's first visit. Settings → Server opens them again, beside the version.
- A device's open tab is in its address (`/devices/WH-12?tab=telemetry`), so a link opens that tab and Back returns
  to the previous one. The arrow keys change tab in place, so Back then leaves the page.

Fixes
- Alerts show on devices enrolled by QR code, with the "MDMesh active" notification, and an alert is reported failed
  when notifications are off on the device. Needs agent 0.4.0 (thanks @Przemek-Magic).
- Device page: Enrolled shows when the device enrolled with the MDMesh agent. Devices enrolled before this update
  keep it empty (thanks @Przemek-Magic).
- Storage and Local IP show on the device page. The old console read keys the agent never sends, so both were "—".
- Saving a configuration keeps its apps' Headwind launcher layout (screen order, key code, bottom row, long tap).
- Enroll shows a configuration's EAP Wi-Fi security as EAP, not as WPA / WPA2.

Under the hood
- The console has unit tests (vitest), and CI runs them on every console change.
- The server no longer packs the removed AngularJS console's plugin files.
- The console no longer keeps the sign-in token (`authToken`) or a password-reset token in browser storage. When it
  loads, it removes the copies an older version left there.
- Setting a password with a reset token (`POST /rest/public/passwordReset/reset`) answers OK with no data. It returned
  the account, with the new password's stored hash in `newPassword`.
- A server plugin whose `plugins` row is `disabled` (set by hand; MDMesh never sets it) is now off for every customer:
  its private REST answers 404 and its checks and policy keys don't run. Restart the server after changing it.
- Dependencies: react-router 8.5.1, vite 8.3.5, docker/login-action 4.7.0.

## v0.3.9 — 2026-10-27

Upgrading
- Update every server: this is a security release. Devices need no new agent, and the updater (supervisor) is
  unchanged. Quick-start installs: apply the update from Settings → Updates. From source: `git pull && ./setup.sh`.
  Native installs: `git pull && sudo ./setup.sh --native`.

Heads-up
- Sign-in is limited. After 10 failed sign-ins from one address in 15 minutes (or 50 in 6 hours), that address is
  refused for a while; after 20 failed sign-ins for one account in 15 minutes, new browsers on new addresses are
  refused for it for a while. A browser or API client that signed in to the account before (the MDMESH_SIGNIN
  cookie), and an address that signed in to it in the last 30 days, keep signing in. The console says "Too many
  failed sign-ins"; the API answers 429 with Retry-After: 900. Checking the current password for a password or
  e-mail change counts too. A server restart clears every limit (docs/OPERATIONS.md).
- A token sign-in (/rest/public/jwt/login) also sets the MDMESH_SIGNIN cookie: API clients that keep it are spared
  someone else's failed sign-ins.
- Native installs behind a proxy on another host must list it in proxy.addresses, and Docker installs behind a CDN
  or another proxy in front of Caddy must add it to TRUSTED_PROXIES in .env: otherwise every client shares one
  sign-in limit (docs/UPGRADING.md).
- On an install whose BASE_URL is https, the console session cookie is Secure, and the console can no longer be
  signed in to over plain http (for example through Tomcat's own port on a native install). Use the https address.
- The edge, and on native installs the server, send browser security headers: the console can't be put in a frame,
  and https installs get Strict-Transport-Security for six months.
- A request path with a `;` or an encoded `/`, `\`, `;` or `.` is refused with 400. No MDMesh client sends one. A
  hosted file whose name has a `;` can't be downloaded: upload it again (uploads now replace `;`).

Security
- Requests to the console's and plugins' private routes always need a signed-in user, however the path is spelled.
- Failed sign-ins no longer hold a server thread, and password guessing is limited per address and per account.
- The session cookie is Secure on https installs. The edge and the server send no-framing, nosniff, Referrer-Policy and
  (on https) HSTS headers.
- The mail library is Jakarta Mail 1.6.8 (CVE-2025-7962).
- Thanks to Przemek-Magic for the report.

## v0.3.8 — 2026-10-26

Upgrading
- Update every server: this is a security release. The security fixes need no new agent; the location fix below
  needs agent 0.3.8.
- Update the updater too, since updates never touch it. Quick-start installs: apply the update from Settings →
  Updates, then `docker compose pull && docker compose up -d` (if `.env` pins `SUPERVISOR_VERSION`, set it to 0.3.8
  first). From source: `git pull && ./setup.sh`, which also moves the pinned `SUPERVISOR_VERSION`. Native installs:
  re-run the installer, which updates both. Either order works.
- Single-customer installs: check for customers you didn't create, and remove them (docs/UPGRADING.md, v0.3.8).
  The server lists them at startup.

Heads-up
- Updates are for the admin who runs the install: a super-admin, or the org admin (the built-in Administrator role) of
  a single-customer install (every install made with quick start, setup.sh or the native installer is one). Once an
  install has a second customer, only a super-admin can apply, roll back, check for or schedule updates. The recovery
  token still rolls back.
- Setting a password ends that account's other console sessions and its API tokens. The session that changed its own
  password stays signed in. API clients sign in again.
- Password reset links work once, for 24 hours. Links sent before the update no longer work: ask for a new one.
- Impersonating a user or a customer's admin is a POST; a GET answers 405. The console doesn't use these routes.

Security
- The self-signup API is removed. MDMesh never offered self-signup; its routes now answer 404. At startup, a
  single-customer install logs any other customer it has, with how to remove it.
- The updater asks the server whether the session may manage the deployment before it applies, rolls back or changes
  automatic updates. On an install with more than one customer, only a super-admin may. In front of an older server,
  only a super-admin or the org admin of customer 1 may.
- Every customer account route needs a super-admin.
- Setting a password, by reset link, at first sign-in, by the user or by an admin, ends the account's other sessions
  and API tokens. Reset links expire after 24 hours and work once. An account gets at most 3 recovery mails an hour.
- The console session cookie is SameSite=Lax: another site's forms and scripts can't POST, PUT or DELETE with it.
  Purging message history in the messaging and push plugins, and impersonating, are POSTs.
- A new customer admin's first password, the signature a refused download should have had, and a deleted customer's
  file paths are no longer logged.
- Thanks to a security researcher (#120) for the report.

Fixes
- Location: devices enrolled by QR code report their location. The agent grants itself the background location access
  it was missing, and "GPS (fresh fix)" configurations get a fresh fix instead of always timing out. Needs agent
  0.3.8; no server update needed (thanks @lared3294).

## v0.3.7 — 2026-10-22

Upgrading
- Update the server, then roll out agent 0.3.7 from Settings → Agent rollout, to one device first.
- Until devices have agent 0.3.7, set Safe Mode to Block on configurations whose devices you put into kiosk with Enter
  kiosk.

Security
- Kiosk: Safe Mode is blocked whenever a device is in kiosk, including kiosks started with Enter kiosk on the device
  page, unless the configuration's Safe Mode setting is Allow. The block is lifted once nothing asks for it: when such
  a kiosk ends, or when kiosk is turned off on the configuration, unless the setting is Block. Needs agent 0.3.7.

Fixes
- Kiosk: an exit PIN that can't be checked right now says so ("Exit unavailable right now") instead of closing.
- The console's kiosk help says which behaviour needs agent 0.3.6 or later.

## v0.3.6 — 2026-10-21

Upgrading
- Update the server first, then roll out agent 0.3.6 from Settings → Agent rollout, to one device first. This is a
  security release for kiosk devices: update every server.
- Kiosk configurations without an exit PIN have no exit on the device with agent 0.3.6. Set an exit PIN first if you
  need one.
- Kiosk devices re-apply their configuration once after the server update, because Safe Mode is now blocked on them
  unless allowed.

Heads-up
- Kiosk: a kiosk without an exit PIN has no exit on the device; end it from the console. Set an exit PIN on the
  configuration to keep the on-device exit. Needs agent 0.3.6.
- Legacy device API (`LEGACY_DEVICE_API=1`): removing a Headwind content app from a configuration on the Apps page no
  longer turns kiosk mode off by itself. Turn kiosk off on the configuration page if you want it off.

Security
- Kiosk: too many wrong exit PINs lock the exit for a while, and administrators get an email (needs SMTP). Needs
  agent 0.3.6.
- Kiosk: Safe Mode is blocked on kiosk devices unless the configuration's Safe Mode setting says Allow.

Fixes
- Kiosk: a kiosk app that keeps stopping no longer ends kiosk. The device stays in kiosk on an "App closed" screen with
  an "Open again" button, until kiosk is ended with the exit PIN or from the console. Needs agent 0.3.6.
- Kiosk: a kiosk change that fails on a device already in kiosk leaves the device in the kiosk it had. Needs agent
  0.3.6.
- Kiosk: Recents and Notifications stay off while Home is off, as Android requires. Before, kiosk didn't start with
  that combination.
- Saving app assignments on the Apps page no longer changes other configurations' settings, and devices pick up the
  change right away.
- A device whose agent stopped while applying its configuration (Android ended the app, the phone restarted, the
  agent updated) gets the configuration again on its next check-in. Before, newer changes could wait up to 6 hours.

## v0.3.5 — 2026-10-21

Upgrading
- Update the server: Settings → Updates (quick-start installs), or re-run the installer on native installs. Then
  roll out the new agent from Settings → Agent rollout, to one device first. Devices enrolled by QR code on 0.3.4 or
  earlier apply their restrictions once they have the new agent (or after a restart).

Security
- Location popups in the device map render as plain text.
- A device's recorded public address comes from the edge, not from headers the device sends. Native installs: set
  your proxy's headers and limit Tomcat's port to the proxy, as docs/OPERATIONS.md "Device public address" describes.

Fixes
- Agent: restrictions that need Device Owner (camera, screenshots, factory reset, Bluetooth, USB storage, Safe Mode,
  Wi-Fi) apply on devices enrolled by QR code. Before, they showed as "unsupported" until the phone restarted.
- Re-running the native installer to upgrade keeps `BASE_URL`, `GITHUB_TOKEN` and a `GITHUB_REPO` you set from the
  existing install, so `sudo ./setup.sh --native -y` is enough. A repo that came from the clone's origin keeps
  following the origin. A value you pass still wins, and `GITHUB_TOKEN=` clears the token.
- The native installer says when GitHub refuses the token, and downloads the release without it. Rate limits are
  reported as rate limits.
- Saving a configuration keeps its configuration files and app settings.
- Configuration copies keep their apps, and saving one never overwrites the original.
- Device pages always open the device you clicked, even when a device's number matches another device's internal id.
  Device action dialogs, Enter kiosk included, name the device.
- Enroll: "New code" keeps the chosen configuration.
- The "Password updated" notice shows on the sign-in page.
- The enrollment QR code is drawn at its real size, so it isn't blurred and scans reliably (thanks @vanek-Impacts).

Under the hood: dependency updates (React Router 8, Caddy 2.11.7, pgjdbc 42.7.14, Vite, Guava), and CI runs the
agent's protocol tests on every change.

## v0.3.4 — 2026-10-14

A follow-up security release with console and agent fixes. Please update every server.

Upgrading
- Update the server first (Settings → Updates, or re-run the installer on native installs), then roll out
  agent 0.3.4 from Rollouts, to one device first. Server first matters: a new agent talking to an older
  server still has its location stored on "Do not track".
- After the update, devices on "Do not track" configurations re-apply their configuration once. Kiosks on
  agent 0.3.0–0.3.2 relaunch once, and a device someone took out of kiosk by hand goes back into kiosk if
  its configuration still has kiosk on.

Heads-up
- "Do not track" now really collects no location. It is the default for the configurations the installer
  creates and for new ones, so those devices stop reporting location. To keep it, set Location reporting to
  "Last known (passive)" (was "Network") or "GPS". Location already stored is kept.
- SECURE_ENROLLMENT=1 also blocks the agent's APK downloads; the server now warns about it at startup.
  Leave it at 0 for MDMesh agents.

Security
- Kiosk exit PIN: new installs get a random PIN, shown (and editable) in the configuration editor. A
  configuration still on the old default 12345678 gets a warning in the console. Set your own PIN there.
- The Headwind launcher's QR routes now answer 404 unless LEGACY_DEVICE_API=1 (the console draws the
  agent's QR itself). The installer-created configurations get new QR keys.
- The read-only Observer role can no longer send push messages or edit device descriptions.

New (agent 0.3.4)
- Wi-Fi radio on/off per configuration.
  - Off is skipped while Wi-Fi is the device's only network, shown as deferred, and tried again at the
    next configuration change, reboot or agent update. Phones that drop mobile data while on Wi-Fi can't
    apply it.
  - If a device can't reach the server for about 30 minutes after Wi-Fi went off (SIM removed, airplane
    mode, server only reachable over Wi-Fi, a server outage), it turns Wi-Fi back on and keeps it on until
    the configuration changes. The console shows "Reset by device".
  - The old Wi-Fi setting, now "Wi-Fi settings", still only locks the settings screen.
- Lock volume buttons in kiosk. Android mutes the device while it's locked, so Ring device is silent.
  "Lock hardware buttons" is the power menu only.

Fixes
- The configuration editor shows only settings the agent applies, with clearer Not managed / Allow / Block
  choices and kiosk-only labels. Old Headwind launcher settings moved to their own section.
- The dashboard only says "in sync" after a complete check, and flags devices whose configuration isn't
  applied.
- "Deferred" results show as a warning instead of a failure.
- The hosted-APK check uses the server's address, and the device page shows just the agent version.
- App SHA-256 must be 64 hex characters.

Under the hood: agent protocol 1.4 (additive), unused Headwind dependencies removed.

## v0.3.3 — 2026-10-13

This is a security release. A full review of the server found a number of permission and input-handling
issues, several of them serious, mostly in code inherited from Headwind. All are fixed here. Please update
every server as soon as you can.

Upgrading
- Update the server first: Settings → Updates (quick-start installs), or re-run the installer on native
  installs. Then roll out the new agent from Rollouts, to one device first. Older agents keep working
  until they update.

Security
- App installs are now always checked against a SHA-256. Uploaded APKs and F-Droid apps are covered
  automatically. For an app added by an external link, add its SHA-256 in the Library (new "SHA-256…"
  button) or upload the APK; until then its installs stop with a message saying so.
- The old Headwind launcher endpoints are now off by default (LEGACY_DEVICE_API=0). The MDMesh agent
  doesn't use them. Unused legacy routes (self-update, config-file and video uploads, stats, AppList
  upload) are removed.
- Organizations with two-factor sign-in turned on no longer get API (JWT) tokens.
- Users limited to some device groups only see and act on those devices. Creating, promoting and
  cancelling rollouts needs access to all devices.
- Changing your email address asks for your current password. Org admins can't create, edit or
  impersonate superadmin accounts.
- Icon uploads need the Settings permission (max 1 MB, 1024 px).

New
- Disable Safe Mode (Configuration → Restrictions), so Safe Mode can't be used to get out of kiosk.
  Needs the new agent.
- The native installer brings its own Node 24 and JDK 17 when the distro's are too old, so Debian 12/13
  and Ubuntu 24.04 work out of the box.
- Password-recovery email on native installs, and SMTP_SSL / SMTP_STARTTLS on Docker.

Fixes
- Agent updates that got stuck are sent again, and the agent no longer freezes waiting on an install.
- The agent connects as soon as it's enrolled, so commands don't wait for the first check-in.
- Moving a device to another configuration (e.g. kiosk) applies right away.
- Command results survive an agent restart, and large backlogs are sent in batches.
- Setting statuses refresh after an agent update, without a kiosk flicker.
- The old Headwind demo apps are no longer sent to devices.

Under the hood: agent protocol 1.3 (additive), Node 24 across the build, a stricter release pipeline.

Thanks @TalesRayn and @m87938510-ctrl for the detailed bug reports, and @kmehmonov for the Safe Mode request.

## v0.3.2 — 2026-10-08

Upgrading
- Update the server from Settings → Updates (quick-start installs) or with the command it shows.
  Then roll out the new agent from Rollouts. Agents on v0.3.1 keep working until they update.

Heads-up
- Kiosk: apps set to hide their icon are no longer allowed in the kiosk launcher. Tick
  "Show in kiosk" on any app you still want there.
- The old Headwind launcher entry is removed from the app library and from configurations
  that used it as the main app.

New
- Block factory reset (Configuration → Restrictions). Needs the new agent.
- "Show in kiosk" per app, separate from installing it.
- Remove apps from the Library. Devices keep the installed app.

Fixes
- Agents install APKs hosted on other servers, and pick up queued commands as soon as they reconnect.
- Manual and bulk "Enter kiosk" keep the configuration's launcher colours.
- One-click update and rollback work on Docker installs. Native install and upgrade fixes.
- An expired session takes you to sign-in, then back to the page you were on.
- Dialogs stay on screen on long pages.
- The device page shows the last known location.
- Configurations show app versions, and sync status refreshes after saving.
- Library: only installable apps are listed, no duplicate entries, uploaded versions are kept, and
  shared APK files are no longer deleted with another entry.

Under the hood: React 19, dependency updates, quieter logs.

Thanks @letternumber, @Keidevk and @benailjamim for the contributions.

## v0.3.1 — 2026-09-25

v0.3.1 — security fixes, Docker supervisor fix (#27), Cloudflare-mode fix

Security
- Agent admin and rollout APIs now enforce the `edit_devices` permission for every change: queueing commands (incl.
  wipe / passcode reset), bulk commands, sync, app sync, minting enrollment tokens, and creating, promoting or cancelling
  rollouts. Users without it (the seeded Observer role, or custom roles) now get "permission denied"; read-only views are
  unchanged. The built-in Administrator and User roles already have it.
- New auth tokens, password-reset tokens and generated passwords now come from SecureRandom (previously java.util.Random),
  and a build-time guard fails on any weak random generator. Reset links and server-generated org-admin passwords issued
  BEFORE this release came from the old generator: re-issue reset links and have those users change their password
  (changing a password also rotates that user's stored session token).
  The default JWT signing key (used only by API clients of /rest/public/jwt/login) is still generated at each server
  start, now from SecureRandom.
- Device command history no longer returns command payloads (configuration and kiosk commands embedded the configuration
  admin password hash); the API returns the target package as `subject` for app.install/app.uninstall. The queue endpoint
  (POST …/devices/{id}/commands) answers with the same slim view instead of echoing the payload. Integrations that read
  `payload` or `deviceNumber` from these endpoints must adapt.

Fixes
- Docker (#27): the updater/recovery supervisor crash-looped on every Docker install since v0.1.0
  ("Cannot find module '/project/server.js'"). Settings → Updates, the recovery page and the Docker /files/agent.apk
  download (the APK URL in enrollment QR codes) now work. On from-source Docker installs the recovery page shows status and
  the manual update steps (no one-click Roll back). Thanks @detobel36 for the diagnosis.
  Quick-start: `docker compose pull && docker compose up -d` (if .env pins SUPERVISOR_VERSION, set it to 0.3.1 first).
  From source: `git pull && ./setup.sh` (not just `docker compose up --build`).
  The supervisor now runs for the first time on existing Docker installs: take a DB backup before your first one-click update.
- Existing quick-start installs (CURRENT_VERSION=0.0.0) show "Update available: 0.3.1" after pulling; applying it once pins
  the versions (it takes a DB backup and restarts the server briefly). New quick-start installs pin the release they install
  (the supervisor stays on :latest so pulls deliver its fixes).
- From-source Docker installs no longer offer one-click Update (it could only fail and roll back); update with
  `git pull && ./setup.sh`, which now also records the running version from the checkout's tag on every run, so the console
  no longer shows a permanent false "Update available". Pull and native installs are unchanged.
- Cloudflare mode: the web container's Caddy config now starts with an empty ACME_EMAIL. Own-domain mode unchanged.

CI / release
- The supervisor image is smoke-tested (booted the way compose runs it) in the fast gate and before any release push, and the
  release publishes exactly the image that passed. `:latest` image tags move only after the release is published (same digest
  as `:VERSION`). The Caddyfile is validated in every hosting mode and all compose files are checked in CI.

## v0.3.0 — 2026-09-22

v0.3.0: desired-state configuration — saving a configuration now converges its devices

Configurations are now enforced on devices, not just stored.

- Server: on every check-in the server derives a desired-state document from the device's configuration, hashes it, and sends one `config.apply` command when the device has drifted (delivered in the same check-in). Saving a configuration wakes its devices. New admin endpoints: `GET /rest/private/agent/v1/devices/{id}/configStatus` and `GET /rest/private/agent/v1/configurations/syncSummary`.
- Agent: applies Wi-Fi, Bluetooth, USB storage, screenshots, kiosk (same path as `kiosk.enter`) and location capture mode; reports per-key outcomes (applied / unsupported / failed); persists the revision only when nothing failed; re-applies after boot or self-update. Advertises the new `configApply` capability.
- Console: an "Enforced" chip marks the 18 fields the agent applies; the rest are collapsed under "Legacy Headwind fields". Configuration list shows "N/M in sync"; device pages get a "Configuration status" card; kiosk-affecting edits ask for confirmation with the affected device count. The main-app picker now stores the correct application-version id.
- Protocol: additive (1.1). Old agents are never sent `config.apply` and show "Agent too old" until updated.

Behaviour change on upgrade: the first check-in of every updated device applies its configuration's managed policies, and devices whose configuration has kiosk ON enter kiosk. Kiosk is never lifted by the upgrade itself; turning kiosk OFF in a configuration only lifts it on devices that entered through that configuration. Location capture mode follows the configuration (GPS = active, otherwise passive). See DEPLOY.md "Upgrading to v0.3.0".

Database: two nullable columns on device_state (Liquibase, automatic). Docker installs: pull the new images as usual.

## Older releases

v0.1.0 to v0.2.9: see their notes on the [GitHub releases page](https://github.com/MDMesh-app/MDMesh/releases).
