#!/usr/bin/env bash
#
# Moves a Docker install's database from PostgreSQL 14 (volume pgdata) to PostgreSQL 18 (volume pgdata18), once.
# PostgreSQL 14 is end of life (November 2026), and a new major can't open an older one's data directory, so the data
# goes over with pg_dump / pg_restore:
#   1. checks everything it can before touching anything (Docker, the volumes, the compose file it may have to edit);
#   2. stops the stack (`docker compose stop`);
#   3. starts a throwaway PostgreSQL 14 (the image the install ran) on the old volume (no network) and dumps the
#      database (pg_dump -Fc) into ./pg-upgrade-18/ — the dump stays there;
#   4. creates the pgdata18 volume, initializes PostgreSQL 18 in it with a throwaway container (no network), restores
#      the dump in one transaction, gives the database role back its password (the same hash as before) and runs
#      ANALYZE;
#   5. counts the rows of every table on both sides and stops if any count differs (pgdata18 is then removed and the
#      stack stays stopped on 14: `docker compose start` starts it again as it was); only then does it mark pgdata18
#      as moved (MARKER below). pgdata18 without that mark next to 14 data is an unfinished move, and with a mark from
#      before 14 ran again (going back) an out-of-date one: the postgres container refuses to start on either, and
#      --check reports it. A run of this script starts an unfinished move over (it removes a pgdata18 only when it is
#      that, or one this run made); next to an out-of-date one, or anything else, it stops and the operator decides;
#   6. a compose file from before 0.7.0 (a quick start: postgres:14 on pgdata) gets its postgres service moved to
#      postgres:18 on pgdata18, with the release's check that keeps 18 from starting on an unfinished or out-of-date
#      pgdata18 — the original is kept as ./pg-upgrade-18/docker-compose.yml.pg14;
#   7. starts the stack again (`docker compose up -d`). A from-source install (./setup.sh is there) is left stopped:
#      re-run ./setup.sh, which builds and starts it.
# The PostgreSQL 14 volume is never changed or removed: going back is putting the old compose file back (or checking
# out the old release) and `docker compose up -d`, losing what was written since. Remove it by hand once the install
# has run well on 18 for a while (docs/UPGRADING.md, PostgreSQL 18).
#
# It holds the install's update lock (.update.lock) to the end, as an update, Roll back and ./setup.sh do, and stops if
# one of them has it: none of them may be running when the stack stops.
#
# Run it in the install directory (the one with .env and docker-compose.yml), as the user who runs docker compose there.
# It takes the PostgreSQL 18 service from the release's docker-compose.release.yml, one directory up from the script:
# a clone's own, or the one downloaded and checked with it (docs/UPGRADING.md, PostgreSQL 18).
# Usage: scripts/pg-upgrade-18.sh [-y]       -y: don't ask before stopping the stack
#        scripts/pg-upgrade-18.sh --check    exit 10 when this install still has to move (setup.sh asks), 0 when it
#                                            doesn't; anything else: it could not tell (the reason is printed)
set -euo pipefail

WORKDIR=pg-upgrade-18
# In pgdata18's root (next to 18/docker): written once the database is restored and checked, with the sha256 of the
# old volume's global/pg_control as it was moved. PostgreSQL rewrites that file whenever it runs, so if 14 ran again on
# the old volume since (a rollback), the mark no longer matches and pgdata18 is out of date. docker-compose*.yml's
# postgres guard reads it too.
MARKER=.mdmesh-moved-from-pg14
# Next to it while a move is under way, from the moment this script has the volume until MARKER is written: a pgdata18
# with it and no MARKER is this script's own unfinished move, which a later run may remove and start over.
IN_PROGRESS=.mdmesh-move-in-progress
YES=0; CHECK=0
for a in "$@"; do
  case "$a" in
    -y|--yes) YES=1 ;;
    --check)  CHECK=1 ;;
    -h|--help) sed -n '2,/^set -euo/p' "$0" | sed -e '$d' -e 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown argument: $a (see --help)" >&2; exit 2 ;;
  esac
done

say()  { printf '▸ %s\n' "$*"; }
ok()   { printf '  ✓ %s\n' "$*"; }
die()  { printf '✗ %s\n' "$*" >&2; exit 1; }

[ -f .env ] && [ -f docker-compose.yml ] || die "run this in the install directory (the one with .env and docker-compose.yml)"
command -v docker >/dev/null || die "docker is not on PATH"
docker compose version >/dev/null 2>&1 || die "docker compose is not available"
# compose would read the files COMPOSE_ENV_FILES names instead of this install's .env (as setup.sh, it is ignored).
unset COMPOSE_ENV_FILES

# One updater at a time in this install: stopping the stack in the middle of a one-click update, a Roll back or
# ./setup.sh would cut off its backup or database update. This is their lock (supervisor/updater.sh has what it does
# and when it refuses), repeated here as a quick start downloads this script alone. --check changes nothing and runs
# inside setup.sh, so it takes none.
errln() { printf '✗ %s\n' "$*" >&2; }
# >>> update_lock >>>
UPDATE_LOCK_HELD="Another update, Roll back or ./setup.sh is running in this install; nothing was changed. Try again once it has finished. The updater also holds this lock while it updates itself."
update_lock() {
  local f="$1/.update.lock" why owner
  if ! [ /dev/fd/9 -ef "$f" ]; then
    # Never through a link: as root, that would open, and then give away, another file.
    if [ -L "$f" ]; then errln "$f is a symbolic link, not a file: nothing was changed. Remove it, then try again."; return 1; fi
    if ! exec 9<>"$f"; then
      why=''
      if [ -O "$f" ]; then why=" Make it writable (chmod 600 $f), then try again."
      elif [ -e "$f" ]; then why=" Give it to this user (sudo chown $(id -u) $f), then try again."; fi
      errln "could not open $f (see the line above): nothing was changed.$why"; return 1
    fi
    if [ "$EUID" = 0 ]; then
      # Given away through fd 9, the file that is open, and only while it is still DIR's own entry with no other name:
      # a link swapped in since the check above, or a hard link to another file, is refused before anything is given away.
      if [ -L "$f" ] || ! [ /dev/fd/9 -ef "$f" ] || [ "$(stat -L -c %h /dev/fd/9)" != 1 ]; then
        errln "$f is a link, not a file: nothing was changed. Remove it, then try again."; return 1
      fi
      owner="$(stat -c %u:%g "$1")"
      if [ "$(stat -L -c %u:%g /dev/fd/9)" != "$owner" ] && ! chown "$owner" /dev/fd/9; then
        echo "WARNING: could not give $f to the owner of $1 ($owner); ./setup.sh run as that user will ask for it." >&2
      fi
    fi
  fi
  why="$(LC_ALL=C flock -n 9 2>&1)" && return 0
  # flock says nothing when another holder has the lock; any other failure says why. busybox and util-linux both print
  # ENOLCK's strerror, kept in English by LC_ALL=C.
  if [ -z "$why" ]; then errln "$UPDATE_LOCK_HELD"; return 75; fi
  case $why in *": No locks available")
    echo "WARNING: this file system doesn't support locks ($why); running without the update lock." >&2; return 0;;
  esac
  errln "could not lock the install directory $1 ($why): nothing was changed."; return 1
}
# <<< update_lock <<<
if [ "$CHECK" != 1 ]; then
  if command -v flock >/dev/null; then
    update_lock . || exit
  else   # macOS
    echo "WARNING: no flock on this machine, so this can't tell whether an update is running: make sure none is, and start none until this is done." >&2
  fi
fi

# The release's postgres service (the region between its markers, which docker-compose.yml repeats) and its image as
# compose resolves it: what a quick start's compose file is moved to, and what the throwaway containers run.
REL_COMPOSE="$(dirname -- "$0")/../docker-compose.release.yml"
PG_SERVICE=$(sed -n '/^  # >>> postgres service >>>/,/^  # <<< postgres service <<<$/p' "$REL_COMPOSE" 2>/dev/null) || PG_SERVICE=
NEW_IMAGE=$(DB_PASSWORD=x BASE_URL=x HASH_SECRET=x docker compose -f "$REL_COMPOSE" config --images postgres 2>/dev/null) || NEW_IMAGE=
case "$NEW_IMAGE" in postgres:18*@sha256:*) ;; *) NEW_IMAGE= ;; esac
release_service() { # the lines the move needs from it, once each
  local l
  for l in "    image: $NEW_IMAGE" '    command: ["postgres"]' '      - pgdata18:/var/lib/postgresql' '      - pgdata:/var/lib/mdmesh-pg14:ro'; do
    [ "$(printf '%s\n' "$PG_SERVICE" | grep -cxF -- "$l")" = 1 ] || return 1
  done
}
[ -n "$NEW_IMAGE" ] && release_service \
  || die "no PostgreSQL 18 service in $REL_COMPOSE: run the script from a clone of a 0.7.0 or later release, or with that release's docker-compose.release.yml as docs/UPGRADING.md (PostgreSQL 18) downloads them. Nothing was changed."

# The install's settings as compose resolves them (.env, the shell's environment over it), from its own JSON, read
# with Perl's JSON::PP in the PostgreSQL 18 image (no parser needed on the host): the project, the database volumes'
# names, and the postgres service's role, database, password and image. A configuration that doesn't load stops here,
# with compose's own words: nothing is guessed, as the volumes are found by it.
CONFIG=$(docker compose config --format json) \
  || die "docker compose can't load this install's configuration (above): nothing was changed."
SETTINGS=()
while IFS= read -r -d '' v; do SETTINGS+=("$v"); done < <(printf '%s' "$CONFIG" \
  | docker run --rm -i --network none --log-driver none --entrypoint perl "$NEW_IMAGE" -MJSON::PP -0777 -ne '
my $c = decode_json($_); my $n = $c->{name} // "";
my $pg = ($c->{services} // {})->{postgres} // {}; my $e = $pg->{environment} // {};
my $vol = sub { (($c->{volumes} // {})->{$_[0]} // {})->{name} || "${n}_$_[0]" };
my %ours = ("/var/lib/postgresql/data" => "pgdata", "/var/lib/postgresql" => "pgdata18");
my %elsewhere = map { $_->{target} => 1 } grep { $ours{$_->{target} // ""}
  && (($_->{type} // "") ne "volume" || ($_->{source} // "") ne $ours{$_->{target}}) } @{$pg->{volumes} // []};
print map { "$_\0" } $n, $vol->("pgdata"), $vol->("pgdata18"), $e->{POSTGRES_USER} || "mdmesh",
  $e->{POSTGRES_DB} || "mdmesh", $e->{POSTGRES_PASSWORD} // "", $pg->{image} // "",
  $elsewhere{"/var/lib/postgresql/data"} ? 1 : "", $elsewhere{"/var/lib/postgresql"} ? 1 : "";')
CONFIG=
[ "${#SETTINGS[@]}" = 9 ] && [ -n "${SETTINGS[0]}" ] \
  || die "could not read this install's configuration from docker compose config --format json (above): it needs Docker Compose 2.3 or newer and the image $NEW_IMAGE, pulled if it is not here. Nothing was changed."
PROJECT=${SETTINGS[0]}; OLD_VOL=${SETTINGS[1]}; NEW_VOL=${SETTINGS[2]}
DB_USER=${SETTINGS[3]}; DB_NAME=${SETTINGS[4]}; DB_PASSWORD=${SETTINGS[5]}; COMPOSE_IMAGE=${SETTINGS[6]}
# A database kept outside the volumes (a bind mount, another volume) is not this script's. PostgreSQL 14 data there
# stops it: it can't tell what is there. PostgreSQL 18's data there is an install moved by hand (as the stop below
# asks): nothing for this script, and --check says so, so that setup.sh goes on.
[ -z "${SETTINGS[7]}" ] \
  || die "this install keeps its PostgreSQL 14 database outside the pgdata volume (the postgres service mounts something else at /var/lib/postgresql/data): move it by hand (docs/UPGRADING.md, PostgreSQL 18). Nothing was changed."
if [ -n "${SETTINGS[8]}" ]; then
  [ "$CHECK" = 1 ] && exit 0
  die "this install keeps PostgreSQL 18's data outside the pgdata18 volume (the postgres service mounts something else at /var/lib/postgresql): this script does not move into it (docs/UPGRADING.md, PostgreSQL 18). Nothing was changed."
fi

# What the volumes hold is read here, before anything is decided. A docker that fails at it stops the script: an error
# taken for "no such volume" or "no mark" would have the move restore into, or remove, a volume that is in use.
# vol_exists VOLUME: whether Docker has it.
vol_exists() {
  local l
  l=$(docker volume ls -q --filter "name=$1") || die "could not list Docker's volumes (above): nothing was changed."
  printf '%s\n' "$l" | grep -qxF -- "$1"
}
# vol_pgver VOLUME PATH: the major version of the data directory at PATH in VOLUME, or nothing.
vol_pgver() {
  local v
  v=$(docker run --rm --network none -v "$1:/v:ro" --entrypoint sh "$NEW_IMAGE" -c "cat /v/$2/PG_VERSION 2>/dev/null || true") \
    || die "could not read the volume $1 (above): nothing was changed."
  printf '%s' "$v" | tr -dc '0-9'
}
# new_state: what pgdata18 is, in one word that the container itself prints:
#   moved       marked, and the old volume is as it was moved (or holds no database any more)
#   outdated    marked, but PostgreSQL ran on the old volume after the move (going back)
#   unfinished  this script's own unfinished move (IN_PROGRESS, no mark)
#   empty       nothing in it (compose made it for a postgres container that then refused to start)
#   other       anything else: not this script's work
new_state() {
  local o=() s
  if vol_exists "$OLD_VOL"; then o=(-v "${OLD_VOL}:/o:ro"); fi
  s=$(docker run --rm --network none -v "${NEW_VOL}:/n:ro" ${o[@]+"${o[@]}"} --entrypoint sh "$NEW_IMAGE" -c '
    if [ -e "/n/$1" ]; then
      [ -s /o/PG_VERSION ] || { echo moved; exit 0; }
      sum=$(sha256sum /o/global/pg_control | cut -c1-64); [ "${#sum}" = 64 ] || exit 1
      if grep -qx "pg_control=$sum" "/n/$1"; then echo moved; else echo outdated; fi
    elif [ -e "/n/$2" ]; then echo unfinished
    elif [ -z "$(ls -A /n)" ]; then echo empty
    else echo other; fi' sh "$MARKER" "$IN_PROGRESS") || s=
  case "$s" in
    moved|outdated|unfinished|empty|other) printf '%s' "$s" ;;
    *) die "could not tell what the volume ${NEW_VOL} holds (above): nothing was changed." ;;
  esac
}
# new_mark: the first line of pgdata18's mark (which move, when).
new_mark() {
  docker run --rm --network none -v "${NEW_VOL}:/n:ro" --entrypoint head "$NEW_IMAGE" -n1 "/n/$MARKER" || echo "its mark can't be read"
}

OLD_VER=; NEW_VER=; STATE=absent
if vol_exists "$OLD_VOL"; then OLD_VER=$(vol_pgver "$OLD_VOL" .) || exit 1; fi
if vol_exists "$NEW_VOL"; then
  NEW_VER=$(vol_pgver "$NEW_VOL" 18/docker) || exit 1
  STATE=$(new_state) || exit 1
fi
MOVED=0; [ "$STATE" = moved ] && MOVED=1

# The compose file: from 0.7.0 on it already runs postgres:18 on pgdata18; a quick start's older copy needs its postgres
# service moved, which only works on the lines as we shipped them.
# The postgres image line of a major, as we shipped it: by tag (postgres:14) or pinned (postgres:14.25-trixie@sha256:…).
image_re() { printf '^    image: postgres:%s([.][0-9]+-[a-z]+)?(@sha256:[0-9a-f]+)?$' "$1"; }
compose_on_18() {
  grep -qE "$(image_re 18)" docker-compose.yml && grep -qxF '      - pgdata18:/var/lib/postgresql' docker-compose.yml
}
compose_check_old() { # OLD_VER: dies unless docker-compose.yml has the lines edit_compose changes, once each
  local l
  [ "$(grep -cE "$(image_re "$1")" docker-compose.yml)" = 1 ] \
    || die "docker-compose.yml doesn't have the postgres lines this script knows (\"image: postgres:$1\" once): nothing was changed. Take the postgres service from the docker-compose.release.yml of a 0.7.0 or later release (or edit it by hand as there), then run this again."
  for l in '      - pgdata:/var/lib/postgresql/data' '  pgdata:'; do
    [ "$(grep -cxF -- "$l" docker-compose.yml)" = 1 ] \
      || die "docker-compose.yml doesn't have the postgres lines this script knows (\"${l#"${l%%[! ]*}"}\" once): nothing was changed. Take the postgres service from the docker-compose.release.yml of a 0.7.0 or later release (or edit it by hand as there), then run this again."
  done
}
# build_compose OLD_VER: the moved compose file, as $NEW_COMPOSE, checked with compose: before anything stops, so that a
# file it can't load (a postgres service with keys of its own) stops the script while nothing is changed.
NEW_COMPOSE="$WORKDIR/docker-compose.yml.new"
build_compose() {
  (umask 077; mkdir -p "$WORKDIR")
  # From the release's service: its image line with the check that follows it (entrypoint to command, which keeps 18
  # from starting on an unfinished or out-of-date pgdata18, also after going back to 14), and its two volume lines.
  PG_IMAGE=$(printf '%s\n' "$PG_SERVICE" | sed -n '/^    image: /,/^    command: /p') \
  PG_MOUNTS=$(printf '%s\n' "$PG_SERVICE" | grep -E '^      - pgdata(18)?:') \
  awk -v old="$(image_re "$1")" '
    $0 ~ old                                        { print ENVIRON["PG_IMAGE"]; next }
    $0 == "      - pgdata:/var/lib/postgresql/data" { print ENVIRON["PG_MOUNTS"]; next }
    $0 == "  pgdata:"                               { print "  pgdata18:"; print; next }
                                                    { print }' docker-compose.yml > "$NEW_COMPOSE"
  chmod 644 "$NEW_COMPOSE"
  docker compose --project-directory . -f "$NEW_COMPOSE" config -q \
    || die "docker-compose.yml with its postgres service moved to 18 does not load (above): nothing was changed. Make the postgres service the one of a 0.7.0 or later release's docker-compose.release.yml by hand (image, entrypoint, command, its two volumes, pgdata18 under volumes:), then run this again."
}
edit_compose() { # OLD_VER
  say "Moving docker-compose.yml's postgres service to ${NEW_IMAGE}"
  BAK="$WORKDIR/docker-compose.yml.pg$1"
  cp -p docker-compose.yml "$BAK"
  cat "$NEW_COMPOSE" > docker-compose.yml   # in place: the file keeps its mode, owner and links
  rm -f -- "$NEW_COMPOSE"
  if ! docker compose config -q; then
    cp -p "$BAK" docker-compose.yml
    die "the edited compose file does not load (above); the original is back. ${NEW_VOL} holds the moved database: make the postgres service the one of a 0.7.0 or later release's docker-compose.release.yml by hand (image, entrypoint, command, its two volumes, pgdata18 under volumes:), then docker compose up -d."
  fi
  ok "docker-compose.yml: postgres:18 on pgdata18, with the release's check of the old volume (the original: $BAK)"
}
start_stack() {
  if [ -f setup.sh ]; then
    say "Done. This is a from-source install: re-run ./setup.sh (it reuses .env) to build and start the stack."
  else
    say "Starting the stack"
    docker compose up -d
    say "Done: the database runs on PostgreSQL 18."
  fi
  STARTED=1
}

# Done: pgdata18 is marked as moved, or there is no older data to move (a new install, or the 14 volume was removed).
if [ "$CHECK" = 1 ]; then
  [ -n "$OLD_VER" ] && [ "$MOVED" = 0 ] && exit 10
  exit 0
fi

# Every exit from here on goes through cleanup (below).
STAMP=$(date +%Y%m%d-%H%M%S)
C_OLD="${PROJECT}-pgupgrade-old"; C_NEW="${PROJECT}-pgupgrade-new"
ENVF="$WORKDIR/.init-env"
NEW_OURS=0; DONE=0; STOPPED=0; STARTED=0; DUMP=
# drop_new: remove pgdata18, with the stopped containers that reference it (a postgres container compose created from
# an 18 compose file, which can't run next to the old data anyway). Fails if a running one still uses it.
drop_new() {
  docker ps -aq --filter "volume=${NEW_VOL}" --filter status=exited --filter status=created | xargs -r docker rm >/dev/null 2>&1 || true
  docker volume rm "$NEW_VOL" >/dev/null 2>&1
}
cleanup() {
  docker stop -t 60 "$C_OLD" "$C_NEW" >/dev/null 2>&1 || true
  docker rm "$C_OLD" "$C_NEW" >/dev/null 2>&1 || true
  rm -f -- "$ENVF" ${DUMP:+"$DUMP.partial"}
  # The stack stopped and did not start again: whatever ended the run (an error, Ctrl-C), say where things are.
  if [ "$STOPPED" = 1 ] && [ "$DONE" = 0 ]; then
    printf '  The move did not finish. The PostgreSQL %s database and the compose file are unchanged: %s.\n' "$OLD_VER" "$AS_IT_WAS" >&2
  elif [ "$STOPPED" = 1 ] && [ "$STARTED" = 0 ]; then
    printf '  The database is moved: %s holds it on PostgreSQL 18, marked as moved. The stack is stopped: run this script again to finish (docs/UPGRADING.md, PostgreSQL 18).\n' "$NEW_VOL" >&2
  fi
  # Stopped part way (an error, Ctrl-C): pgdata18 is unfinished and unmarked, so remove it. If this doesn't run (the
  # machine went down), the missing mark still keeps it from being used, and the next run starts over.
  if [ "$NEW_OURS" = 1 ] && [ "$DONE" = 0 ] && drop_new; then
    printf '  (%s, unfinished, was removed)\n' "$NEW_VOL" >&2
  fi
}
trap cleanup EXIT
trap 'exit 130' INT; trap 'exit 143' TERM

say "MDMesh · PostgreSQL 14 → 18 (project ${PROJECT}, database ${DB_NAME}, role ${DB_USER})"
if [ "$MOVED" = 1 ]; then
  if compose_on_18; then
    ok "${NEW_VOL} already holds the moved database (PostgreSQL ${NEW_VER:-18}): nothing to move."
    # A run that stopped after the move, before the stack started again: start it.
    [ -n "$(docker compose ps -q)" ] || start_stack
    exit 0
  fi
  # A run that stopped between marking pgdata18 and editing the compose file: finish the edit.
  [ -n "$OLD_VER" ] || die "${NEW_VOL} holds the moved database, but docker-compose.yml doesn't run postgres:18 on pgdata18: edit its postgres service as in a 0.7.0 or later release's docker-compose.release.yml, then docker compose up -d."
  ok "${NEW_VOL} holds the moved database; docker-compose.yml still runs PostgreSQL ${OLD_VER}: moving it now"
  [ -w . ] || die "can't write in $(pwd) (the compose backup goes there): run as the install's owner"
  compose_check_old "$OLD_VER"
  build_compose "$OLD_VER"
  DONE=1; STOPPED=1
  docker compose stop
  edit_compose "$OLD_VER"
  start_stack
  exit 0
fi
if [ -n "$NEW_VER" ] && [ -z "$OLD_VER" ]; then
  ok "${NEW_VOL} already holds a PostgreSQL ${NEW_VER} database and there is no older one: nothing to move."
  exit 0
fi
[ -n "$OLD_VER" ] || die "no PostgreSQL data in volume ${OLD_VOL}: nothing to move (a new install starts on 18 by itself)."
[ "$OLD_VER" -lt 18 ] || die "${OLD_VOL} holds PostgreSQL ${OLD_VER} data, not an older version: not moving it."
OLD_TAG="postgres:${OLD_VER}"
# pgdata18 next to the old data is removed and the move started over, from the untouched old volume, only when it is
# a run of this script that stopped part way (unfinished: the postgres container refuses to start on it, so nothing
# was written to it since). An empty one is used as it is. Next to anything else the script stops: it removes no data
# it didn't put there. An out-of-date one holds what the server wrote on 18 before going back: the operator decides.
REDO=0
case "$STATE" in
  outdated)
    die "${NEW_VOL} holds an earlier move to PostgreSQL 18 ($(new_mark)) that is out of date: PostgreSQL ${OLD_VER} ran on ${OLD_VOL} after it (going back). What was written on 18 before going back is only in ${NEW_VOL}: not touching either, and nothing was changed. To move again, keep that data if you want it, then remove ${NEW_VOL} yourself (docs/UPGRADING.md, PostgreSQL 18, \"Moving again after going back\"), and run this again." ;;
  unfinished)
    REDO=1
    ok "${OLD_VOL}: PostgreSQL ${OLD_VER}; ${NEW_VOL}: an unfinished move, which is removed and done again" ;;
  empty)  ok "${OLD_VOL}: PostgreSQL ${OLD_VER}; ${NEW_VOL}: empty" ;;
  absent) ok "${OLD_VOL}: PostgreSQL ${OLD_VER}; ${NEW_VOL}: not created yet" ;;
  *) die "${NEW_VOL} holds ${NEW_VER:+a PostgreSQL ${NEW_VER} database, }data this script did not put there, next to the PostgreSQL ${OLD_VER} database in ${OLD_VOL}: not touching either, and nothing was changed. If ${NEW_VOL} is not the database you run, remove it yourself (docker volume rm ${NEW_VOL}), then run this again." ;;
esac

# The compose file, edited and checked now, before anything stops (it goes in place after the move).
[ -w . ] || die "can't write in $(pwd) (the dump and the compose backup go there): run as the install's owner"
EDIT_COMPOSE=0
if compose_on_18; then
  ok "docker-compose.yml already runs ${NEW_IMAGE} on pgdata18"
else
  compose_check_old "$OLD_VER"
  build_compose "$OLD_VER"
  EDIT_COMPOSE=1
  ok "docker-compose.yml will be moved to ${NEW_IMAGE} on pgdata18 (the original is kept)"
fi

# What to do after a failure that left the old database and the compose file as they were. While the stack's postgres
# container is still the old one, `start` (not `up`) starts the stopped containers as they were: on a from-source
# install the compose file already runs 18, so `up -d` would recreate postgres from it, and its guard would refuse to
# start next to the old data. The old one by its major version: its image is postgres:14 or, from 0.6.0, pinned
# (postgres:14.25-trixie@sha256:…).
PG_CTR=$(docker compose ps -aq postgres 2>/dev/null | head -n1) || PG_CTR=
PG_CTR_IMAGE=
[ -z "$PG_CTR" ] || PG_CTR_IMAGE=$(docker inspect -f '{{.Config.Image}}' "$PG_CTR" 2>/dev/null) || PG_CTR_IMAGE=
# The image to dump the old cluster with: the one the install ran (its postgres container's, else its compose file's),
# pinned since 0.6.0; the plain tag only when neither is a PostgreSQL ${OLD_VER} image.
OLD_IMAGE=$OLD_TAG
for i in "$COMPOSE_IMAGE" "$PG_CTR_IMAGE"; do case "$i" in "$OLD_TAG"[.@-]*) OLD_IMAGE=$i ;; esac; done
case "$PG_CTR_IMAGE" in
  "$OLD_TAG"|"$OLD_TAG"[.@-]*)
    AS_IT_WAS="docker compose start starts the stack again as it was, on PostgreSQL ${OLD_VER}" ;;
  *)
    if [ "$EDIT_COMPOSE" = 1 ]; then
      AS_IT_WAS="docker compose up -d starts the stack again on PostgreSQL ${OLD_VER}"
    else
      AS_IT_WAS="the stack stays stopped, as this compose file runs PostgreSQL 18, which won't start next to the ${OLD_VER} data. Fix the cause and run this again, or check out the release you ran before and run ./setup.sh to run on ${OLD_VER} meanwhile"
    fi ;;
esac

say "Pulling ${OLD_IMAGE} and ${NEW_IMAGE}"
{ docker pull -q "$OLD_IMAGE" && docker pull -q "$NEW_IMAGE"; } >/dev/null || die "docker pull failed (above): nothing was changed"

# Room for the move, checked before anything stops. PostgreSQL 18's copy goes on Docker's disk, next to the PostgreSQL
# 14 volume, which is kept; the dump goes here. Both are measured where they are: the volume's size and its disk's free
# space from inside Docker (also with Docker Desktop or a remote daemon), this directory's here. Docker's disk needs 2.5
# times the 14 volume's size (the copy, the dump when it is the same disk, and room to spare), this directory its size.
SPACE=$(docker run --rm --network none -v "${OLD_VOL}:/o:ro" --entrypoint sh "$NEW_IMAGE" -c 'du -sk /o && df -Pk /o') || SPACE=
OLD_KB=$(printf '%s\n' "$SPACE" | awk 'NR == 1 { print $1 }')
ROOT_KB=$(printf '%s\n' "$SPACE" | awk 'NR == 3 { print $4 }')
HERE_KB=$(df -Pk . | awk 'NR == 2 { print $4 }') || HERE_KB=
for n in "$OLD_KB" "$ROOT_KB" "$HERE_KB"; do
  case "$n" in ''|*[!0-9]*) die "could not measure ${OLD_VOL}, the free space on its disk, or the free space here: nothing was changed." ;; esac
done
[ "$ROOT_KB" -ge $((OLD_KB * 5 / 2)) ] \
  || die "not enough free space on Docker's disk (where ${OLD_VOL} is): $((ROOT_KB / 1024)) MB free, and the move needs about $((OLD_KB * 5 / 2 / 1024)) MB (2.5 times the ${OLD_VOL} volume, which is kept). Free some space, then run this again. Nothing was changed."
[ "$HERE_KB" -ge "$OLD_KB" ] \
  || die "not enough free space in $(pwd) for the dump: $((HERE_KB / 1024)) MB free, and it needs up to $((OLD_KB / 1024)) MB. Free some space, then run this again. Nothing was changed."
ok "free space: $((ROOT_KB / 1024)) MB on Docker's disk, $((HERE_KB / 1024)) MB here, for a ${OLD_VOL} of $((OLD_KB / 1024)) MB"

if [ "$YES" != 1 ]; then
  # What a start-over deletes is said before it is asked.
  gone=
  case "$STATE" in
    unfinished) gone="
The unfinished ${NEW_VOL} that an earlier run of this script left is deleted and made again." ;;
  esac
  printf '\nThis stops the whole stack (devices and the console are offline meanwhile: a few minutes for a small\ndatabase), copies the database to PostgreSQL 18 and starts it again. The PostgreSQL %s volume is left as it is.%s\nContinue? [y/N] ' "$OLD_VER" "$gone"
  read -r ans || ans=
  case "$ans" in y|Y|yes|YES) ;; *) echo "Nothing was changed."; exit 1 ;; esac
fi

umask 077
mkdir -p "$WORKDIR"
DUMP="$WORKDIR/${DB_NAME}-pg${OLD_VER}-${STAMP}.dump"
say "Stopping the stack"
STOPPED=1
docker compose stop
# Left over by a run that was killed: this script's own throwaway containers.
docker rm -f "$C_OLD" "$C_NEW" >/dev/null 2>&1 || true
[ -z "$(docker ps -q --filter "volume=${OLD_VOL}")" ] \
  || die "a running container still uses ${OLD_VOL} ($(docker ps --filter "volume=${OLD_VOL}" --format '{{.Names}}' | tr '\n' ' ')): stop it, then run this again. Nothing was changed."

# wait_ready CONTAINER: until the server answers after the image's start-up. On an empty volume the image first runs
# a temporary server to initialize it (pg_isready would answer during that), so wait for the line that ends it.
wait_ready() {
  local _
  for _ in $(seq 1 180); do
    if docker logs "$1" 2>&1 | grep -qE 'init process complete|Skipping initialization' \
       && docker exec "$1" pg_isready -q -U "$DB_USER" -d "$DB_NAME" 2>/dev/null; then
      return 0
    fi
    [ "$(docker inspect -f '{{.State.Running}}' "$1" 2>/dev/null)" = true ] || break
    sleep 1
  done
  docker logs --tail 30 "$1" >&2; return 1
}
# psql_in CONTAINER [ARGS...]: psql there as the role. MDM_PW, when set, reaches it through the environment (\getenv),
# not the command line.
psql_in() { local c=$1; shift; docker exec -i -e MDM_PW "$c" psql -X -q -v ON_ERROR_STOP=1 -U "$DB_USER" -d "$DB_NAME" "$@"; }
# The exact row count of every table: one "schema.table count" line each, sorted.
COUNTS_SQL="SELECT n.nspname || '.' || c.relname || ' ' ||
  (xpath('/row/c/text()', query_to_xml(format('SELECT count(*) AS c FROM %I.%I', n.nspname, c.relname), false, true, '')))[1]::text
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE c.relkind IN ('r', 'p') AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname NOT LIKE 'pg_toast%'
ORDER BY 1;"

say "Dumping the PostgreSQL ${OLD_VER} database"
docker run -d --name "$C_OLD" --network none -v "${OLD_VOL}:/var/lib/postgresql/data" "$OLD_IMAGE" >/dev/null
wait_ready "$C_OLD" || die "PostgreSQL ${OLD_VER} did not start on ${OLD_VOL} (above). Nothing was changed."
# Under a temporary name until it is complete: a dump that failed part way leaves nothing named like a good one.
{ docker exec "$C_OLD" pg_dump -U "$DB_USER" -d "$DB_NAME" -Fc > "$DUMP.partial" && mv -f -- "$DUMP.partial" "$DUMP"; } \
  || die "pg_dump failed (above). Nothing was changed."
OLD_COUNTS=$(psql_in "$C_OLD" -tA -c "$COUNTS_SQL")
ROLE_HASH=$(psql_in "$C_OLD" -tA -v r="$DB_USER" <<'SQL'
SELECT rolpassword FROM pg_authid WHERE rolname = :'r';
SQL
)
docker stop -t 60 "$C_OLD" >/dev/null; docker rm "$C_OLD" >/dev/null
# The old cluster as it was moved (see MARKER): nothing starts PostgreSQL on it from here on.
OLD_CONTROL=$(docker run --rm --network none -v "${OLD_VOL}:/o:ro" --entrypoint sh "$NEW_IMAGE" -c 'sha256sum /o/global/pg_control' | cut -c1-64)
case "$OLD_CONTROL" in *[!0-9a-f]*|'') die "could not read ${OLD_VOL}'s global/pg_control. Nothing was changed." ;; esac
[ "${#OLD_CONTROL}" = 64 ] || die "could not read ${OLD_VOL}'s global/pg_control. Nothing was changed."
ok "dump: $DUMP ($(du -h "$DUMP" | cut -f1)), $(printf '%s\n' "$OLD_COUNTS" | grep -c .) tables"

say "Creating PostgreSQL 18 in ${NEW_VOL}"
if [ "$REDO" = 1 ]; then
  drop_new || die "could not remove ${NEW_VOL} to start the move over (a running container uses it: docker ps --filter volume=${NEW_VOL}). Nothing was changed."
  STATE=absent
fi
if [ "$STATE" = absent ]; then
  # Made here, so that it is this run's own: one that appeared meanwhile is someone else's.
  ! vol_exists "$NEW_VOL" || die "the volume ${NEW_VOL} was made by something else while this ran: not touching it. Nothing was changed."
  docker volume create \
    --label "com.docker.compose.project=${PROJECT}" --label com.docker.compose.volume=pgdata18 \
    --label "com.docker.compose.version=$(docker compose version --short 2>/dev/null || echo 2)" "$NEW_VOL" >/dev/null
fi
# This run's own from here on (cleanup and fail_new may remove it): it made the volume just now, or found it empty.
NEW_OURS=1
fail_new() {
  local gone="was removed"
  docker stop -t 60 "$C_NEW" >/dev/null 2>&1 || true; docker rm "$C_NEW" >/dev/null 2>&1 || true
  drop_new || gone="could not be removed (a running container uses it: docker ps --filter volume=${NEW_VOL}); it has no mark, so nothing will start on it, and the next run starts over"
  NEW_OURS=0
  die "$1 ${NEW_VOL} ${gone}. The dump is kept: $DUMP"
}
docker run --rm --network none -v "${NEW_VOL}:/v" --entrypoint sh "$NEW_IMAGE" -c ': > "/v/$1"' sh "$IN_PROGRESS" \
  || fail_new "could not write to ${NEW_VOL} (above)."
# A throwaway password, in a file only this user reads (not on the command line): the role gets its own password back
# from the old database right after the restore.
printf 'POSTGRES_USER=%s\nPOSTGRES_DB=%s\nPOSTGRES_PASSWORD=%s\n' "$DB_USER" "$DB_NAME" "$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')" > "$ENVF"
docker run -d --name "$C_NEW" --network none --env-file "$ENVF" -v "${NEW_VOL}:/var/lib/postgresql" "$NEW_IMAGE" >/dev/null
: > "$ENVF"
wait_ready "$C_NEW" || fail_new "PostgreSQL 18 did not start (above)."

say "Restoring into PostgreSQL 18"
docker exec -i "$C_NEW" pg_restore -U "$DB_USER" -d "$DB_NAME" --single-transaction --exit-on-error < "$DUMP" \
  || fail_new "pg_restore failed (above)."
case "$ROLE_HASH" in
  SCRAM-SHA-256\$*)
    MDM_PW=$ROLE_HASH psql_in "$C_NEW" -v r="$DB_USER" <<'SQL' || fail_new "could not set the role's password (above)."
\getenv h MDM_PW
ALTER ROLE :"r" PASSWORD :'h';
SQL
    ok "role ${DB_USER}: same password as before" ;;
  *)
    # md5 (or none): PostgreSQL 18's image checks passwords with SCRAM, so set the one .env gives the server.
    [ -n "$DB_PASSWORD" ] || fail_new "the old role's password is not a SCRAM hash, and .env has no DB_PASSWORD to set instead."
    MDM_PW=$DB_PASSWORD psql_in "$C_NEW" -v r="$DB_USER" <<'SQL' || fail_new "could not set the role's password (above)."
\getenv p MDM_PW
SET password_encryption = 'scram-sha-256';
ALTER ROLE :"r" PASSWORD :'p';
SQL
    ok "role ${DB_USER}: password set from .env (DB_PASSWORD), stored as SCRAM" ;;
esac
docker exec "$C_NEW" vacuumdb -q -U "$DB_USER" -d "$DB_NAME" --analyze-only || fail_new "ANALYZE failed (above)."

NEW_COUNTS=$(psql_in "$C_NEW" -tA -c "$COUNTS_SQL")
if [ "$OLD_COUNTS" != "$NEW_COUNTS" ]; then
  diff <(printf '%s\n' "$OLD_COUNTS") <(printf '%s\n' "$NEW_COUNTS") >&2 || true
  fail_new "the row counts differ between PostgreSQL ${OLD_VER} and 18 (above: < is ${OLD_VER}, > is 18)."
fi
ok "row counts match ($(printf '%s\n' "$NEW_COUNTS" | grep -c .) tables, $(printf '%s\n' "$NEW_COUNTS" | awk '{s+=$2} END {print s+0}') rows)"
docker stop -t 60 "$C_NEW" >/dev/null || fail_new "PostgreSQL 18 did not stop cleanly (above)."
docker rm "$C_NEW" >/dev/null
# The mark goes last, once the database is complete and checked (see MARKER).
docker run --rm --network none -v "${NEW_VOL}:/v" --entrypoint sh "$NEW_IMAGE" \
  -c "printf 'moved from PostgreSQL %s, %s\npg_control=%s\n' \"\$1\" \"\$2\" \"\$3\" > /v/$MARKER && rm -f /v/$IN_PROGRESS" sh "$OLD_VER" "$STAMP" "$OLD_CONTROL" \
  || fail_new "could not mark ${NEW_VOL} as moved (above)."
DONE=1

if [ "$EDIT_COMPOSE" = 1 ]; then edit_compose "$OLD_VER"; fi
start_stack
cat <<EOF

  Kept: the PostgreSQL ${OLD_VER} volume ${OLD_VOL} (unchanged) and the dump ${DUMP}.
  Once the install has run well on 18 for a while, remove them (the postgres container mounts the old volume
  read-only, so take the stack down first, without -v; compose then creates an empty pgdata again, as on a new install):
      docker compose down && docker volume rm ${OLD_VOL} && docker compose up -d
      rm -r ${WORKDIR}
  To go back to ${OLD_VER} meanwhile (what was written since is not carried over): docs/UPGRADING.md, PostgreSQL 18,
  "Going back to 14".
EOF
