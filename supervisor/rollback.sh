#!/usr/bin/env bash
# rollback.sh — restore the most recent pre-update backup (the .env version snapshot + DB dump that
# apply.sh wrote): stop `server`, restore the DB, recreate `server` + `caddy` on the old versions, health-check.
# The break-glass recovery action. Emits PHASE/ERR/OK lines for server.js, mirroring apply.sh, and exits non-zero on
# any failure. Never touches `supervisor` or `postgres` containers. Data written since the update is discarded.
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

cd "$PROJECT_DIR" || { errln "cannot cd $PROJECT_DIR"; phase failed; exit 1; }
# 75: another updater holds it, a refusal (nothing ran, so no phase; lib.js refusal).
update_lock "$PROJECT_DIR" || { _lk=$?; [ "$_lk" = 75 ] || phase failed; exit "$_lk"; }
# mode_problem, and _mode_env (a .env value as compose reads it: the last line)
# shellcheck source=supervisor/mode-guard.sh
. "${BASH_SOURCE[0]%/*}/mode-guard.sh"
HEALTH_TIMEOUT="$(health_timeout)"

# The server answers, and the edge stays up (supervisor/health.sh).
# shellcheck source=supervisor/health.sh
. "${BASH_SOURCE[0]%/*}/health.sh"

phase rollback
STAMP="$(cat "$BACKUP_DIR/latest" 2>/dev/null)"
if [ -z "$STAMP" ]; then errln "no backup recorded to roll back to"; phase failed; exit 1; fi

ENV_SNAP="$BACKUP_DIR/$STAMP.env"
SQL_SNAP="$BACKUP_DIR/$STAMP.sql"

# The previous image versions, from the snapshot. Written to .env only after the database restore succeeded.
OLD_SERVER="" OLD_WEB="" OLD_CURRENT=""
if [ -f "$ENV_SNAP" ]; then
  OLD_SERVER="$(ENV_FILE=$ENV_SNAP _mode_env SERVER_VERSION)"
  OLD_WEB="$(ENV_FILE=$ENV_SNAP _mode_env WEB_VERSION)"
  # Snapshots from before CURRENT_VERSION was recorded fall back to the server tag, as they always did.
  OLD_CURRENT="$(ENV_FILE=$ENV_SNAP _mode_env CURRENT_VERSION)"
  [ -n "$OLD_CURRENT" ] || OLD_CURRENT="$OLD_SERVER"
  [ -n "$OLD_WEB" ] || OLD_WEB="$OLD_SERVER"   # as apply.sh snapshots it
else
  errln "version snapshot $ENV_SNAP missing — recreating current images"
fi
# The install's hosting mode allows the version it would go back to (supervisor/mode-guard.sh): checked before the
# database is touched.
_why="$(mode_problem "${OLD_CURRENT:-}")"
[ -n "$_why" ] || _why="$(mode_problem "${OLD_WEB:-}")"
if [ -n "$_why" ]; then errln "$_why"; phase failed; exit 1; fi
# Restore the database dump with the server stopped; .env keeps naming the running version until that succeeded.
# The versions are then written in one write. If that fails, .env still names the version rolled back from, whose
# images must not start on the restored database: the server stays stopped, and Roll back restores the same backup
# again. With no dump nothing was stopped or restored, so nothing has changed.
if [ -s "$SQL_SNAP" ]; then
  restore_db "$SQL_SNAP" "$BACKUP_DIR/$STAMP.restore.log" || { phase failed; exit 1; }
  env_failed="the database is restored, but .env could not be written, so it still names the version rolled back from and the server stays stopped. If the disk is full: free space outside /backups (the backup there is needed), then Roll back again from /recovery."
else
  errln "db dump $SQL_SNAP missing/empty — restored versions only"
  env_failed=".env could not be written, so nothing was changed: no database was restored and .env still names the version rolled back from. If the disk is full, free some space."
fi
if [ -n "$OLD_SERVER" ] && ! set_env SERVER_VERSION "$OLD_SERVER" WEB_VERSION "$OLD_WEB" CURRENT_VERSION "$OLD_CURRENT"; then
  errln "$env_failed"
  phase failed
  exit 1
fi

if ! dc up -d --no-deps server caddy; then
  errln "could not start the old server (see the log above); .env names the old versions and the database is restored: run 'docker compose up -d server caddy' in the install directory, or Roll back again."
  phase failed
  exit 1
fi

if healthy; then phase rolled_back; echo "OK ${OLD_CURRENT:-}"; exit 0; fi
errln "still unhealthy after rollback (${HEALTH_TIMEOUT}s) — manual intervention needed"
phase failed
exit 1
