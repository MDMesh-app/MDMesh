#!/usr/bin/env bash
# apply.sh <target-version> <server-ref> <web-ref> <supervisor-ref>
#
# The refs are the signed manifest's components.images, ghcr.io/<owner>/mdmesh-<name>@sha256:<digest> (server.js passes
# them after verifying the manifest). The images are pinned by digest: .env gets
# SERVER_VERSION/WEB_VERSION=<version>@<digest>, so compose's ghcr.io/${IMAGE_OWNER}/mdmesh-server:${SERVER_VERSION}
# becomes repo:tag@digest, which docker pulls and runs by the digest alone (the tag is ignored). A release whose refs are
# missing, malformed or under another owner than IMAGE_OWNER is refused before anything changes.
#
# This is the copy baked into the RUNNING supervisor image (server.js runs its own /app/apply.sh), so an update is
# applied by the supervisor already installed, never by the release being installed: a supervisor before 0.5.0 applies
# by tag as it always did, and pinning starts once a 0.5.0+ supervisor runs.
#
# Runs inside the supervisor container (project mounted at /project, docker.sock mounted). Applies a VERIFIED
# update to the `server` + `caddy` services with a pre-update DB backup and AUTOMATIC ROLLBACK on any
# failure. Emits `PHASE <name>` / `ERR <msg>` / `OK <version>` lines on stdout — server.js parses these
# to drive /update/status. It NEVER touches `supervisor` or `postgres` (no self-destruct, no data loss).
#
# Sequence: check the pins + compose → backup → pull (+ digest check) → recreate → healthcheck → done (+ pin the supervisor).
# .env names the new versions only from just before the recreate, so a failed pull or digest check changes nothing (no
# container, no .env) → rolled_back. A later failure → rollback (stop the server, restore the DB, restore the versions,
# recreate the old images, re-health-check) → rolled_back, or failed (non-zero, with ERR lines saying what state it is
# in) if the rollback itself can't recover. A .env it can't write (a full disk) fails the step it is in. /backups/latest
# arms the backup for Roll back (rollback.sh) from just before the recreate; whoever restores its dump removes it.
#
# supervisor/test.js drives it with a stub docker (order, exit codes, messages). tests/rollback-e2e runs the update and
# the rollback for real (docker:dind, the compose file's postgres): across a schema change, from v0.4.0 and from main,
# with a restore that fails at its very end and a backup cut short (both must leave the database as it was).
set -uo pipefail   # deliberately NOT -e: failures are handled explicitly so we can roll back.
# Everything these scripts create is private: the DB dump holds password hashes, and the .env snapshot, the pointer
# and restore.log sit beside it. (The host .env is only rewritten in place: sed -i and >> keep its mode and owner.)
umask 077

VERSION="${1:?usage: apply.sh <version> <server-ref> <web-ref> <supervisor-ref>}"
SERVER_REF="${2:-}"
WEB_REF="${3:-}"
SUPERVISOR_REF="${4:-}"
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

# --- health: the server answers its unauthenticated /public/name, and the edge stays up (supervisor/health.sh) ---
# shellcheck source=supervisor/health.sh
. "${BASH_SOURCE[0]%/*}/health.sh"

# --- the digest pins: checked before anything is touched (same rule as supervisor/lib.js imagePins) ---
# The owner compose pulls from: IMAGE_OWNER in .env, else compose's default.
IMAGE_OWNER_NOW="$(_mode_env IMAGE_OWNER)"
IMAGE_OWNER_NOW="${IMAGE_OWNER_NOW:-mdmesh-app}"
pin_problem() {  # pin_problem <name> <ref>: prints why <ref> can't be applied as the <name> image; nothing when it can
  local name="$1" ref="$2" want="ghcr.io/${IMAGE_OWNER_NOW}/mdmesh-$1"
  if [ -z "$ref" ]; then
    echo "the signed release ${VERSION} names no digest for its ${name} image (its release workflow predates digest pinning), so it is not applied. Publish it with the current release workflow, or update by hand (docs/UPGRADING.md)."
  elif ! [[ "$ref" =~ ^[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*)+@sha256:[0-9a-f]{64}$ ]]; then
    echo "the signed release ${VERSION} has no valid digest for its ${name} image, so it is not applied."
  elif [ "${ref%@*}" != "$want" ]; then
    echo "the signed release ${VERSION} pins its ${name} image at ${ref%@*}, but this install pulls ${want} (IMAGE_OWNER=${IMAGE_OWNER_NOW} in .env), so it is not applied. Set GITHUB_REPO to the repository that publishes ${IMAGE_OWNER_NOW}'s images, or IMAGE_OWNER to the owner this release names."
  fi
}
_why="$(pin_problem server "$SERVER_REF")"
[ -n "$_why" ] || _why="$(pin_problem web "$WEB_REF")"
[ -n "$_why" ] || _why="$(pin_problem supervisor "$SUPERVISOR_REF")"
if [ -n "$_why" ]; then errln "$_why Nothing was changed."; phase failed; exit 1; fi
# The install's hosting mode allows this version (supervisor/mode-guard.sh).
_why="$(mode_problem "$VERSION")"
if [ -n "$_why" ]; then errln "$_why"; phase failed; exit 1; fi
SERVER_PIN="${VERSION}@${SERVER_REF#*@}"   # SERVER_VERSION / WEB_VERSION / SUPERVISOR_VERSION values: <version>@sha256:…
WEB_PIN="${VERSION}@${WEB_REF#*@}"
SUPERVISOR_PIN="${VERSION}@${SUPERVISOR_REF#*@}"

# compose must resolve server + caddy to exactly the pinned refs (a compose file whose image lines don't follow
# IMAGE_OWNER/SERVER_VERSION/WEB_VERSION would run something else). Checked before the backup, with the pins passed in
# the environment (compose prefers it over .env), so a mismatch changes nothing: no dump, no new /backups/latest.
if ! IMAGES_NOW="$(SERVER_VERSION="$SERVER_PIN" WEB_VERSION="$WEB_PIN" dc config --images server caddy)"; then
  errln "could not read the compose configuration (docker compose config failed, see the log above). Nothing was changed."
  phase failed
  exit 1
fi
for want in "${SERVER_REF%@*}:${SERVER_PIN}" "${WEB_REF%@*}:${WEB_PIN}"; do
  # A here-string, not a pipe: under pipefail, grep -q exiting at the first match can fail the writer with SIGPIPE.
  if ! grep -qxF -- "$want" <<< "$IMAGES_NOW"; then
    errln "this install's compose file does not resolve to the signed image ${want} (it resolves to: $(printf '%s' "$IMAGES_NOW" | tr '\n' ' ')). Its image lines must be ghcr.io/\${IMAGE_OWNER}/mdmesh-server:\${SERVER_VERSION} and ghcr.io/\${IMAGE_OWNER}/mdmesh-web:\${WEB_VERSION}, as in docker-compose.release.yml. Nothing was changed."
    phase failed
    exit 1
  fi
done

OLD_SERVER="$(_mode_env SERVER_VERSION)"
OLD_WEB="$(_mode_env WEB_VERSION)"
OLD_CURRENT="$(_mode_env CURRENT_VERSION)"
[ -n "$OLD_SERVER" ]  || OLD_SERVER="${CURRENT_VERSION:-latest}"
[ -n "$OLD_WEB" ]     || OLD_WEB="$OLD_SERVER"
# CURRENT_VERSION is the release the supervisor reports; it can differ from the image tag (a :latest quick start
# runs SERVER_VERSION=latest with CURRENT_VERSION=0.0.0), so it is snapshotted and restored on its own.
[ -n "$OLD_CURRENT" ] || OLD_CURRENT="${CURRENT_VERSION:-$OLD_SERVER}"

if ! shared_profile_rollback_supported "$OLD_SERVER"; then
  errln "Cannot update this Shared installation automatically: its rollback server image does not support the service-provider seal. Install a compatible release manually first."
  phase failed
  exit 1
fi
if requires_shared_profile_support &&
   { ! docker pull --quiet "$SERVER_REF" || ! shared_profile_image_supported "$SERVER_REF"; }; then
  errln "The target server image could not be verified to support the service-provider seal."
  phase failed
  exit 1
fi

STAMP="$(date +%Y%m%d-%H%M%S)"
BACKUP_SQL="$BACKUP_DIR/$STAMP.sql"
BACKUP_ENV="$BACKUP_DIR/$STAMP.env"

# --- rollback: stop the server, restore the DB, then point .env back at the previous versions, start the old server
# and re-health-check. ---
rollback() {
  phase rollback
  if ! shared_profile_rollback_supported "$OLD_SERVER"; then
    errln "Automatic rollback refused: the previous server image does not support the service-provider seal."
    phase failed
    return 1
  fi
  if [ -s "$BACKUP_SQL" ]; then
    restore_db "$BACKUP_SQL" "$BACKUP_DIR/$STAMP.restore.log" || { phase failed; return; }
  fi
  # Only now: .env must keep naming the version the database belongs to until the restore succeeded. If it can't be
  # written, the new images must not start on the restored database: the server stays stopped.
  if ! set_env SERVER_VERSION "$OLD_SERVER" WEB_VERSION "$OLD_WEB" CURRENT_VERSION "$OLD_CURRENT"; then
    errln "the database is restored, but .env could not be written, so it still names ${VERSION} and the server stays stopped. If the disk is full: free space outside /backups (the backup there is needed), then Roll back from /recovery."
    phase failed
    return
  fi
  # The dump is used: Roll back won't restore it again. Unchecked: should it stay, .env no longer names UPDATED_TO, so
  # rollback.sh refuses it all the same.
  rm -f "$BACKUP_DIR/latest"
  local -a pull_policy=()
  if requires_shared_profile_support; then pull_policy=(--pull never); fi
  if ! SERVER_VERSION="$OLD_SERVER" WEB_VERSION="$OLD_WEB" dc up -d --no-deps "${pull_policy[@]}" server caddy; then
    errln "could not start the old server (see the log above); .env names the old versions and the database is restored: run 'docker compose up -d server caddy' in the install directory."
    phase failed
    return
  fi
  if healthy; then phase rolled_back; return; fi
  errln "still unhealthy after the rollback (${HEALTH_TIMEOUT}s); .env names the old versions and the database is restored, so restore no backup: see why with 'docker compose logs server' in the install directory, then run 'docker compose restart server'."
  phase failed
}

# ---------------- backup ----------------
phase backup
mkdir -p "$BACKUP_DIR"
# UPDATED_TO: the update this backup undoes. rollback.sh restores it only while .env still names that server pin.
{ echo "SERVER_VERSION=$OLD_SERVER"; echo "WEB_VERSION=$OLD_WEB"; echo "CURRENT_VERSION=$OLD_CURRENT"
  echo "UPDATED_TO=$SERVER_PIN"; } > "$BACKUP_ENV"
if ! dc exec -T postgres pg_dump --clean --if-exists -U "$DB_USER" "$DB_NAME" > "$BACKUP_SQL"; then
  errln "pg_dump failed — aborting before any change"
  rm -f "$BACKUP_SQL"
  phase failed
  exit 1
fi

# ---------------- pull ----------------
phase pull
# The new versions in the environment (compose prefers it over .env), as for the check above: .env is not touched yet.
if ! SERVER_VERSION="$SERVER_PIN" WEB_VERSION="$WEB_PIN" dc pull --quiet server caddy; then   # --quiet: no per-layer progress; errors still print
  errln "image pull failed"
  phase rolled_back
  exit 1
fi
# Pulled by digest, so docker checked the content against it; confirm the local images carry exactly the signed digests.
for ref in "$SERVER_REF" "$WEB_REF"; do
  digests="$(docker image inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' "$ref" 2>/dev/null)" || digests=""
  if ! grep -qxF -- "$ref" <<< "$digests"; then
    errln "the pulled image does not carry the signed digest ${ref}, so it is not used"
    phase rolled_back
    exit 1
  fi
done

# ---------------- recreate ----------------
phase recreate
# From here on the data can change: the backup is armed for Roll back, then .env names the new release, all three
# versions in one write.
if ! echo "$STAMP" > "$BACKUP_DIR/latest" ||
   ! set_env SERVER_VERSION "$SERVER_PIN" WEB_VERSION "$WEB_PIN" CURRENT_VERSION "$VERSION"; then
  # `latest` may already name this update, so Roll back refuses the backup of the update before (safe).
  errln "could not write .env or /backups/latest, so the update did not start, and Roll back may no longer undo the update before: see Restoring by hand in docs/UPGRADING.md. If the disk is full, free some space, then update again."
  phase failed
  exit 1
fi
if ! dc up -d --no-deps server caddy; then
  errln "recreate failed"
  rollback
  exit 1
fi

# ---------------- healthcheck ----------------
phase healthcheck
if healthy; then
  # The supervisor itself is never recreated here (this script runs inside it). Its pin moves to this release's signed
  # digest, so the next `docker compose up -d` brings that exact image. Only when it follows releases: `latest` (the old
  # quick-start default), unset, or an earlier pin; a version set by hand or by setup.sh (which builds it) is kept.
  case "$(_mode_env SUPERVISOR_VERSION)" in
    ''|latest|*@sha256:*) set_env SUPERVISOR_VERSION "$SUPERVISOR_PIN" &&
                          echo "supervisor pinned to ${SUPERVISOR_REF} in .env; 'docker compose up -d' starts it" ;;
  esac
  phase "done"   # quoted: shellcheck SC1010 reads a bare done as the keyword
  echo "OK $VERSION"
  exit 0
fi
errln "health check failed after ${HEALTH_TIMEOUT}s"
rollback
exit 1
