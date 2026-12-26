# Updating

<sub>[← README](../README.md) · **Updating** · [Backups and recovery](RECOVERY.md) · [How updates work](UPDATE_DETAILS.md) · [Version notes](UPGRADING.md)</sub>

How to move the server and the console to a new release.

This page follows `main`, which can be ahead of the latest release. For the release you update to, read it at
[its tag](https://github.com/MDMesh-app/MDMesh/tags).

1. Read the [version notes](UPGRADING.md#version-notes) for each release you are moving past.
2. Update the way your install does it:

| Install | Update with | One-click rollback |
|---------|-------------|--------------------|
| Quick start | **Update** in the console, or automatic updates | Yes, from `/recovery` |
| From source | `./setup.sh --update` (from 0.4.x, first [move to 0.5.0 once](UPGRADING_OLDER.md#v050)) | Only with a registry `IMAGE_OWNER` ([when setup.sh refuses to build](UPDATE_DETAILS.md#when-setupsh-refuses-to-build)) |
| Native | `sudo ./setup.sh --update --native` (from 0.4.x, first [move to 0.5.0 once](UPGRADING_OLDER.md#v050)) | No |

If an update failed, or you want to go back, see [Backups and recovery](RECOVERY.md).

If no update shows up, see the `[verify]` line in `docker compose logs supervisor` (native:
`journalctl -u mdmesh-supervisor`).

Updating the server doesn't update agents: see [Update the agent](UPDATE_AGENT.md). Devices or configurations from
the legacy launcher: [Moving from the legacy launcher](LEGACY_LAUNCHER.md) lists the settings to set again.

## Quick-start installs

The install's admin (a super-admin, or the org admin of a single-customer install) selects **Review update** on the
console's server-update card, then **Update server and console**. A failed update rolls back by itself.

### Automatic updates

**Automatic updates** (Settings, or `AUTO_UPDATE=1`) apply each release without a prompt.

Once `/backups/auto.json` exists (the Settings switch, or any failed or rolled-back update, creates it), it wins over
`AUTO_UPDATE`; change it in Settings. A release that failed, or that you rolled back from, is never applied
automatically again (`autoSkipped` in `/update/status`, signed in or with the recovery token). **Update** still applies
it by hand.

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

### On 0.4.x, get the 0.5.0 supervisor first

The supervisor you run decides whether updates are pinned, and how a rollback restores the database: one from before
0.5.0 applies the 0.5.0 update by tag and can't roll it back.

So on 0.4.x, get the 0.5.0 supervisor *before* you update ([v0.5.0](UPGRADING_OLDER.md#v050)); every update from then on
is pinned. If you set `SUPERVISOR_VERSION` yourself, see [v0.5.0](UPGRADING_OLDER.md#v050).

## From-source Docker installs

```bash
./setup.sh --update
```

`--update` moves the clone to the newest signed release tag and runs its setup.sh. The clone stays on a release tag, so
don't `git pull`.

`--update` needs `git`, `curl` and `openssl` 3.0+ (or an older `openssl` and `minisign`), and says which are missing
before it does anything (Debian/Ubuntu: `sudo apt-get install git curl openssl`); as root with `--native` it installs
them itself.

[What `--update` does](UPDATE_DETAILS.md#what---update-does) has each check it makes, and what stops it.

Don't use `docker compose up -d --build` alone: only setup.sh updates `CURRENT_VERSION` and the image tags from the
checkout's release tag. Without a release tag, it keeps the old values and warns.

### From 0.4.x, or a clone ahead of the release

`--update` was added in 0.5.0: a clone from 0.4.x moves to 0.5.0 once with
`git fetch --tags && git checkout v0.5.0 && ./setup.sh --update` ([v0.5.0](UPGRADING_OLDER.md#v050)), whether it is on
`main` or on a release tag. Git refuses the checkout if it would overwrite local changes, and `--update` stops on any it
would carry along.

A clone that is on `main` and already has `--update` can be ahead of the newest release: over an install, `--update`
then stops rather than run older code. Wait for the next release and run it then, or pass `--allow-downgrade` to go to
the release now. A clone still on a release branch (`release/vX.Y.Z`, squash-merged into the release) is not ahead:
`--update` moves it on.

## Native installs

```bash
sudo ./setup.sh --update --native
```

From 0.4.x, move the clone to 0.5.0 once with
`sudo git fetch --tags && sudo git checkout v0.5.0 && sudo ./setup.sh --update --native`
([v0.5.0](UPGRADING_OLDER.md#v050)): 0.4.x has no `--update`.

Over an install, `--update` asks nothing, and keeps the data, the base URL and the port
([what an update shows and keeps](UPDATE_DETAILS.md#what-an-update-shows-and-keeps), with the one exception, from
0.5.0). It stops the server and backs up the database first
([the backup](UPDATE_DETAILS.md#the-backup-before-an-update-1)).

**Next:** [Backups and recovery](RECOVERY.md)
