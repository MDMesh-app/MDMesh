#!/usr/bin/env bash
# self-update.sh [--helper]: a one-click update moves the supervisor too (docs/UPGRADING.md, Quick-start installs).
# apply.sh ends an update by pinning SUPERVISOR_VERSION to the release's digest. The supervisor can't recreate itself
# (stopping its container ends that compose run, and its `.` is /project), so server.js runs this at the top of every
# poll. With a digest pin the running supervisor isn't on, it starts a helper container ($NAME, one at a time) on the
# running image, with the socket, the install dir at its host path and the backups volume. The run is recorded in
# /backups/supervisor-update.json (status.supervisorUpdate) from then on. The helper (--helper) logs to
# supervisor-update.log in the install dir, pulls, waits for the update lock (30 min at most), decides again, recreates
# with --wait and checks the new one stays up. A failure before it holds the lock, or with the old container still
# running, changes nothing (the next poll retries); with it stopped or gone (compose removes it before it starts the
# new one), the old pin is put back and started; when docker can't say which, nothing is.
set -uo pipefail
umask 077
PROJECT_DIR="${COMPOSE_PROJECT_DIR:-/project}"
ENV_FILE="$PROJECT_DIR/.env"
RECORD="${BACKUP_DIR:-/backups}/supervisor-update.json"
NAME="${COMPOSE_PROJECT_NAME:-mdmesh}-supervisor-update"
# shellcheck source=supervisor/updater.sh
. "${BASH_SOURCE[0]%/*}/updater.sh"
# shellcheck source=supervisor/mode-guard.sh
. "${BASH_SOURCE[0]%/*}/mode-guard.sh"
cd "$PROJECT_DIR" || exit 1
owner="${IMAGE_OWNER:-$(_mode_env IMAGE_OWNER)}"
REPO="ghcr.io/${owner:-mdmesh-app}/mdmesh-supervisor:"
old='' old_image='' from='' to='' locked=''

# settled: 0 when there is nothing to do (no digest pin, or the one running supervisor runs it), 1 when the supervisor
# must move, 2 when that can't be told (not exactly one supervisor runs, or docker failed). Sets old, old_image, from, to.
settled() {
  local pin want n
  pin="$(_mode_env SUPERVISOR_VERSION)"
  [[ "$pin" == *@sha256:* ]] || return 0
  old="$(dc ps -q supervisor)" && want="$(dc config --images supervisor)" || return 2
  n="$(printf '%s' "$old" | grep -c .)"
  [ "$n" = 1 ] || { echo "$n supervisor containers run, not one"; return 2; }
  old_image="$(docker container inspect -f '{{.Config.Image}}' "$old")" || return 2
  from="${old_image#"$REPO"}" from="${from%%@*}" to="${pin%%@*}"
  [ "$old_image" = "$want" ] && return 0
  return 1
}
# record STATE [ERROR]: the run, for /update/status, as JSON strings (esc), through a temp file and a rename.
esc() { local s=${1//\\/\\\\}; printf '%s' "${s//\"/\\\"}"; }
record() {
  printf '{"state":"%s","from":"%s","to":"%s","at":%s%s}\n' "$1" "$(esc "$from")" "$(esc "$to")" "$(date +%s)000" \
    "${2:+,\"error\":\"$(esc "$2")\"}" > "$RECORD.tmp" && mv -f "$RECORD.tmp" "$RECORD"
}

if [ "${1:-}" != --helper ]; then
  settled; c=$?
  if [ "$c" = 0 ]; then [ -f "$RECORD" ] && grep -q '"state":"running"' "$RECORD" && rm -f "$RECORD"; exit 0; fi
  [ "$c" = 1 ] || exit 1
  case "$(docker container inspect -f '{{.State.Running}}' "$NAME" 2>&1)" in
    true) echo "$NAME is already running"; exit 0 ;;
    false) docker rm "$NAME" || exit 1 ;;
  esac
  IFS='|' read -r image sock host vol < <(docker container inspect -f '{{.Image}}|{{range .Mounts}}{{if eq .Destination "/var/run/docker.sock"}}{{.Source}}{{end}}{{end}}|{{range .Mounts}}{{if eq .Destination "/project"}}{{.Source}}{{end}}{{end}}|{{range .Mounts}}{{if eq .Destination "/backups"}}{{if .Name}}{{.Name}}{{else}}{{.Source}}{{end}}{{end}}{{end}}' "$old")
  [[ -n ${image:-} && -n ${sock:-} && -n ${host:-} && -n ${vol:-} ]] \
    || { echo "the supervisor's image or mounts could not be read: not updating it to $to"; exit 1; }
  echo "updating the supervisor from $from to $to in $NAME (its log: supervisor-update.log in the install directory)"
  # Recorded before the helper starts, so the status says "running" from the moment this decided (server.js).
  record running
  docker run -d --rm --name "$NAME" --network none -v "$sock:/var/run/docker.sock" -v "$host:$host" -w "$host" \
    -v "$vol:/backups" -e COMPOSE_PROJECT_NAME -e COMPOSE_FILE -e COMPOSE_PROFILES -e "COMPOSE_PROJECT_DIR=$host" \
    "$image" bash /app/self-update.sh --helper || { record failed "the helper $NAME could not be started"; exit 1; }
  exit 0
fi

# fail MESSAGE: see the header. Exits 1.
fail() {
  echo "ERR $1"
  [ -n "$locked" ] || { record failed "$1"; exit 1; } # unlocked: another updater may be moving it
  local running; running="$(docker container inspect -f '{{.State.Running}}' "$old" 2>&1)"
  [ "$running" = true ] && { record failed "$1"; exit 1; }
  [ "$running" = false ] || [[ "$running" == *"No such container"* ]] \
    || { record failed "$1; the previous supervisor's state could not be read, so nothing was put back"; exit 1; }
  case "$old_image" in
    "$REPO"?*) ;;
    *) record failed "$1, and the previous supervisor ($old_image) could not be put back"; exit 1 ;;
  esac
  if set_env SUPERVISOR_VERSION "${old_image#"$REPO"}" \
     && timeout 300 docker compose up -d --no-deps --pull never --wait --wait-timeout 90 supervisor; then
    record failed "$1; $from was put back"
  else
    record failed "$1, and the previous supervisor could not be started"
  fi
  exit 1
}
settled; c=$?
[ "$c" = 0 ] && { rm -f "$RECORD"; exit 0; }
[ "$c" = 1 ] || { record failed "the supervisor could not be read"; exit 1; }
# The log, never through a link (as root, that would truncate and then give away another file), given away by its fd.
LOG="$PROJECT_DIR/supervisor-update.log"
if [ -L "$LOG" ] || { [ -f "$LOG" ] && [ "$(stat -c %h "$LOG")" != 1 ]; }; then
  record failed "supervisor-update.log in the install directory is a link, not a file; remove it"; exit 1
fi
exec > "$LOG" 2>&1 || { record failed "supervisor-update.log in the install directory could not be written"; exit 1; }
[ "$EUID" != 0 ] || chown "$(stat -c %u:%g "$PROJECT_DIR")" /dev/fd/1
record running
echo "$(date -u +%FT%TZ) updating the supervisor from $from to $to"
timeout 600 docker compose pull --quiet supervisor || fail "the supervisor $to could not be pulled"
waited=0
until update_lock "$PROJECT_DIR"; do
  if [ $? != 75 ] || [ "$waited" -ge "${SU_LOCK_WAIT:-1800}" ]; then
    fail "the update lock could not be taken to update the supervisor to $to"
  fi
  sleep "${SU_LOCK_POLL:-10}"; waited=$((waited + ${SU_LOCK_POLL:-10}))
done; locked=1
settled; c=$?
[ "$c" = 0 ] && { echo "already updated"; rm -f "$RECORD"; exit 0; }
[ "$c" = 1 ] || { record failed "the supervisor could not be read"; exit 1; }
timeout 300 docker compose up -d --no-deps --pull never --wait --wait-timeout 90 supervisor || fail "the supervisor $to did not start"
sleep "${SU_SETTLE:-15}"
new="$(dc ps -a -q supervisor)"
case "$(docker container inspect -f '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.RestartCount}}' "$new")" in
  "running healthy 0"|"running none 0") ;;
  *) fail "the supervisor $to did not stay up" ;;
esac
rm -f "$RECORD"
echo "$(date -u +%FT%TZ) the supervisor runs $to"
