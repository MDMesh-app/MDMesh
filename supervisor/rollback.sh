#!/usr/bin/env bash
# rollback.sh [--check] — undo the last one-click update with its backup (/backups/latest: the .env version snapshot +
# DB dump that apply.sh wrote), once, and only while .env still names that update: stop `server`, restore the DB,
# recreate `server` + `caddy` on the old versions, health-check.
# The break-glass recovery action. Emits PHASE/ERR/OK lines for server.js, mirroring apply.sh, and exits non-zero on
# any failure. Never touches `supervisor` or `postgres` containers. Data written since the update is discarded.
# --check changes nothing and takes no lock: it prints "OK <to> <from> <backup time, epoch s>" or "NO <why not>".
set -uo pipefail
# Everything these scripts create is private: the DB dump holds password hashes, and the .env snapshot, the pointer
# and restore.log sit beside it. (The host .env is only rewritten in place: sed -i and >> keep its mode and owner.)
umask 077

PROJECT_DIR="${COMPOSE_PROJECT_DIR:-/project}"
ENV_FILE="$PROJECT_DIR/.env"
BACKUP_DIR="${BACKUP_DIR:-/backups}"
DB_USER="${DB_USER:-mdmesh}"
DB_NAME="${DB_NAME:-mdmesh}"
HEALTH_URL="${HEALTH_URL:-http://server:8080/rest/public/name}"

# phase, errln, dc, update_lock, set_env (the one .env writer), health_timeout, restore_db
# shellcheck source=supervisor/updater.sh
. "${BASH_SOURCE[0]%/*}/updater.sh"

CHECK=; [ "${1:-}" != --check ] || CHECK=1
cd "$PROJECT_DIR" || { errln "cannot cd $PROJECT_DIR"; phase failed; exit 1; }
# 75: another updater holds it, a refusal (nothing ran, so no phase; lib.js refusal). --check takes no lock.
[ -n "$CHECK" ] || update_lock "$PROJECT_DIR" || { _lk=$?; [ "$_lk" = 75 ] || phase failed; exit "$_lk"; }
# mode_problem, and _mode_env (a .env value as compose reads it: the last line)
# shellcheck source=supervisor/mode-guard.sh
. "${BASH_SOURCE[0]%/*}/mode-guard.sh"
HEALTH_TIMEOUT="$(health_timeout)"

# The server answers, and the edge stays up (supervisor/health.sh).
# shellcheck source=supervisor/health.sh
. "${BASH_SOURCE[0]%/*}/health.sh"

# --- Which backup: the one /backups/latest names, and only while .env still names the update it undoes (UPDATED_TO,
# the server pin apply.sh wrote with it). latest goes once its dump is restored, here or by apply.sh's own rollback, so
# a dump is never restored twice, and never after ./setup.sh changed the version (it writes a plain tag). Anything
# else is refused before anything stops: exit 75 with the reason and no phase, as for the lock (lib.js refusal). ---
refuse() { if [ -n "$CHECK" ]; then echo "NO $1"; exit 1; fi; errln "$1"; exit 75; }
BY_HAND="To restore a backup by hand, see Restoring by hand in docs/UPGRADING.md."
STAMP="$(cat "$BACKUP_DIR/latest" 2>/dev/null)"
ENV_SNAP="$BACKUP_DIR/$STAMP.env"
SQL_SNAP="$BACKUP_DIR/$STAMP.sql"
# No Restoring by hand pointer here: once a rollback restored the database, its rule picks the update before's backup.
[ -n "$STAMP" ] ||
  refuse "there is no update to roll back: none ran, or the last one was already rolled back and its database restored. If the old server is down or unhealthy after that, restore no backup: run 'docker compose up -d server caddy' in the install directory; 'docker compose logs server' shows why."
if [ ! -f "$ENV_SNAP" ] || [ ! -s "$SQL_SNAP" ]; then
  refuse "backup $STAMP is incomplete (its .env snapshot or database dump is missing or empty), so nothing was changed. $BY_HAND"
fi
UPDATED_TO="$(ENV_FILE=$ENV_SNAP _mode_env UPDATED_TO)"
[ -n "$UPDATED_TO" ] ||
  refuse "backup $STAMP was taken before 0.6.3 and does not record which update it undoes, so Roll back does not use it and nothing was changed. $BY_HAND"
NOW="$(_mode_env SERVER_VERSION)"
case "$NOW" in *@sha256:*) _hint="" ;; *) _hint=" (./setup.sh changed the version since)" ;; esac
[ "$NOW" = "$UPDATED_TO" ] ||
  refuse "backup $STAMP undoes the update to ${UPDATED_TO%@*}, but .env now names ${NOW%@*}${_hint}, so restoring it would lose what was written since; nothing was changed. $BY_HAND"

# The previous image versions, from the snapshot. Written to .env only after the database restore succeeded.
OLD_SERVER="$(ENV_FILE=$ENV_SNAP _mode_env SERVER_VERSION)"
OLD_WEB="$(ENV_FILE=$ENV_SNAP _mode_env WEB_VERSION)"
OLD_CURRENT="$(ENV_FILE=$ENV_SNAP _mode_env CURRENT_VERSION)"
# The install's hosting mode allows the version it would go back to (supervisor/mode-guard.sh): checked before the
# database is touched.
_why="$(mode_problem "$OLD_CURRENT")"
[ -n "$_why" ] || _why="$(mode_problem "$OLD_WEB")"
[ -z "$_why" ] || refuse "$_why"
shared_profile_rollback_supported "$OLD_SERVER" ||
  refuse "Cannot roll back this Shared installation: the backup's local server image must support the service-provider seal."
if [ -n "$CHECK" ]; then echo "OK $OLD_CURRENT ${UPDATED_TO%@*} $(stat -c %Y "$SQL_SNAP")"; exit 0; fi

phase rollback
echo "rolling back ${UPDATED_TO%@*} to $OLD_CURRENT with backup $STAMP, at $(date -u +%Y-%m-%dT%H:%M:%SZ)"
# Restore the database dump with the server stopped; .env keeps naming the running version until that succeeded.
# (A backup with no dump never gets here: it is refused above, before anything stopped, and nothing was changed.)
restore_db "$SQL_SNAP" "$BACKUP_DIR/$STAMP.restore.log" || { phase failed; exit 1; }

# The versions in one write. If it fails, .env still names the version rolled back from, whose images must not start
# on the restored database: the server stays stopped, and Roll back restores the same backup again.
if ! set_env SERVER_VERSION "$OLD_SERVER" WEB_VERSION "$OLD_WEB" CURRENT_VERSION "$OLD_CURRENT"; then
  errln "the database is restored, but .env could not be written, so it still names the version rolled back from and the server stays stopped. If the disk is full: free space outside /backups (the backup there is needed), then Roll back again from /recovery."
  phase failed
  exit 1
fi
# The dump is used (it is kept): Roll back won't restore it again. Unchecked: should it stay, .env no longer names
# UPDATED_TO, so the check above refuses it all the same.
rm -f "$BACKUP_DIR/latest"

pull_policy=()
if requires_shared_profile_support; then pull_policy=(--pull never); fi
if ! SERVER_VERSION="$OLD_SERVER" WEB_VERSION="$OLD_WEB" dc up -d --no-deps "${pull_policy[@]}" server caddy; then
  errln "could not start the old server (see the log above); .env names the old versions and the database is restored: run 'docker compose up -d server caddy' in the install directory."
  phase failed
  exit 1
fi

if healthy; then phase rolled_back; echo "OK ${OLD_CURRENT:-}"; exit 0; fi
errln "still unhealthy after the rollback (${HEALTH_TIMEOUT}s); .env names the old versions and the database is restored, so restore no backup: see why with 'docker compose logs server' in the install directory, then run 'docker compose restart server'."
phase failed
exit 1
