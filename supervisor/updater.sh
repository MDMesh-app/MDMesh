# shellcheck shell=bash
# What the updaters share: apply.sh and rollback.sh (in the supervisor) and setup.sh (on the host) source it. Safe under
# setup.sh's set -euo pipefail. apply.sh and rollback.sh also source mode-guard.sh (_mode_env) and health.sh.

phase() { echo "PHASE $1"; }
errln() { echo "ERR $1" >&2; }
dc()    { docker compose "$@"; }   # unbounded: it also runs the database dump and restore

# dc_within SECS ARGS...: `docker compose ARGS`, ended after SECS (TERM, then KILL 30 s later), so a stalled pull or
# start fails the step instead of hanging the run. Sets DC_LATE to SECS when it ran that long, else empty: the clock
# decides, as busybox's timeout exits 143 or 137 and GNU's 124. busybox's (the supervisor image's, node:24-alpine,
# unpinned: the tests there catch a change) leaves a watcher that would hold fd 9, the update lock, up to 30 s after a
# timed-out call, so 9>&- keeps it from the call. The limits are fixed; the environment sets them for the tests only.
UPD_PULL_LIMIT=${UPD_PULL_LIMIT:-1800} UPD_UP_LIMIT=${UPD_UP_LIMIT:-300}
# shellcheck disable=SC2034  # DC_LATE is the caller's
dc_within() {
  local s=$1 t=$SECONDS rc; shift
  timeout -k 30 "$s" docker compose "$@" 9>&-; rc=$?
  DC_LATE=''; [ $((SECONDS - t)) -lt "$s" ] || DC_LATE=$s
  return "$rc"
}

# update_lock DIR: one updater at a time in this install. It locks DIR/.update.lock (fd 9; made if missing, never
# deleted), which the host and the supervisor container share through the bind mount, so the lock holds across both.
# The file is the install's: run as root (the supervisor, or ./setup.sh under sudo), this gives it to DIR's owner, so
# everyone opens it read-write, as an exclusive flock on NFS (a POSIX lock there) needs. A fd 9 that already is the
# file (inherited from the setup.sh that exec'd this one) is reused, so a handover keeps the lock. The lock goes when the
# holder exits, killed or not. Docker Desktop's file sharing between the host and its VM may not carry the lock: no
# worse than before it existed.
# Returns 75 when another updater holds the lock: a refusal, which apply.sh and rollback.sh signal by exiting 75 with
# the reason as their ERR line and no PHASE line (lib.js refusal). Returns 1 when it can't be taken at all (a lock file
# this user can't open, any other flock error): a failure. Each after its ERR line; the caller exits with it. A file
# system without locks (ENOLCK: NFSv3 without lockd) gets a warning and runs unlocked, as before the lock existed.
# >>> update_lock >>>  scripts/pg-upgrade-18.sh has the same lines (tests/pg-upgrade compares them)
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

# set_env KEY VALUE [KEY VALUE ...]: writes the keys to $ENV_FILE in one sed -i, which is one rename, so all of them
# change or none (and the file keeps its owner and mode). Every KEY= line is replaced; a missing key is appended.
# Non-zero when the file can't be written (a full disk, say). The value is escaped for sed (\ # &): written as given.
set_env() {
  local f=${ENV_FILE:?} k v e=()
  while [ $# -ge 2 ]; do
    k=$1 v=${2//\\/\\\\}; shift 2
    if grep -q "^$k=" "$f" 2>/dev/null; then v=${v//#/\\#}; e+=(-e "s#^$k=.*#$k=${v//&/\\&}#")
    else e+=(-e "\$a $k=$v"); fi
  done
  [ -s "$f" ] || echo >> "$f" || return   # sed appends after the last line, and an empty file has none
  sed -i "${e[@]}" "$f"
}

# How long the server gets to answer after a recreate, in whole seconds: HEALTH_TIMEOUT in the project .env (read here,
# so an edit there counts without recreating the supervisor), else the supervisor's environment, else 180. A large
# database update on the first start can need more (docs/UPGRADING.md). At least 30: a smaller value (0 included, which
# is not "no limit") would fail every update at once. HEALTH_TIMEOUT_MIN lowers that floor for the tests only.
health_timeout() {
  local v min="${HEALTH_TIMEOUT_MIN:-30}" file
  file="$(ENV_FILE=$ENV_FILE _mode_env HEALTH_TIMEOUT)"
  for v in "${file//[[:space:]]/}" "${HEALTH_TIMEOUT:-}"; do
    [ -z "$v" ] && continue
    if [[ "$v" =~ ^[0-9]{1,6}$ ]] && [ "$((10#$v))" -ge "$min" ]; then echo "$((10#$v))"; return; fi
    echo "HEALTH_TIMEOUT=$v is not a whole number of seconds, at least $min; ignored" >&2
  done
  echo 180
}

# --- restore_db <dump> <log>: put the database back to the pre-update dump. Returns non-zero after ERR lines. ---
# The dump is plain SQL from `pg_dump` of the database before the update. So:
#  1. the server is STOPPED first: it holds pooled connections whose locks would block (or race) the drops, and
#     whatever runs next must not see a half-restored schema. caddy keeps running, so /recovery stays up;
#  2. ONE psql session, ONE transaction, in order: BEGIN, a bounded lock_timeout, every other session on the database
#     ended (a stray client or a stuck backend holding a lock), the schema reset, the dump, COMMIT. Same session, so no
#     gap for a new lock to slip in between. The COMMIT is the last line of the stream, and only when the whole dump
#     went in: awk adds it after the dump's closing `-- PostgreSQL database dump complete` line. A dump cut short gets
#     a RAISE instead (a loud failure), and a stream that just stops (awk failed) ends the session without a COMMIT,
#     which rolls back (pipefail then fails the step). Never --single-transaction: it commits whatever arrived, and
#     after the reset that would be an emptied database;
#  2b. the schema reset: `public` is dropped with everything in it and made again, empty, with the same owner and
#     grants, so the dump restores into a clean schema (its own --clean DROPs then find nothing). The DROPs alone
#     only know the objects from before the update: one the update added that depends on them (0.5.0's foreign key
#     to configurations) made them fail, and the whole restore with it. The role must own `public`: on the quick
#     start's postgres it is the bootstrap user (DB_USER), on PostgreSQL 15+ the database owner (pg_database_owner);
#  3. the bound (60s) holds for the whole dump: its preamble says `SET lock_timeout = 0;`, which would cancel an earlier SET,
#     so that one line (the preamble's, never data) is rewritten on the way in. A lock that cannot be ended (e.g. a prepared transaction) is then a loud
#     "lock timeout" failure instead of a restore that hangs forever;
#  4. -o /dev/null: result rows (the dump's setval()s) are dropped, so restore.log holds only notices (the number of
#     sessions ended) and errors;
#  5. ON_ERROR_STOP=1: any error aborts the transaction with a non-zero exit and the database is left exactly as it
#     was (without it, psql exits 0 on SQL errors and a failed restore went unreported).
# The caller switches .env to the backup's versions only AFTER this succeeds, so on any failure .env still names the
# version the database belongs to (a later `docker compose up` never pairs old images with the new database). On a
# failed restore the server is left stopped on purpose. The operator retries Roll back (same backup) once the cause is
# fixed; docs/UPGRADING.md ("Restoring by hand") has the by-hand restore.
restore_db() {
  local sql="$1" log="$2" running lt=60s   # the lock bound: a constant, never taken from the environment (it goes into SQL)
  local reset="DO \$reset\$ DECLARE o regrole; a aclitem[]; g record; BEGIN SELECT nspowner::regrole, nspacl INTO o, a FROM pg_namespace WHERE nspname = 'public'; DROP SCHEMA public CASCADE; EXECUTE format('CREATE SCHEMA public AUTHORIZATION %s', o); FOR g IN SELECT grantee, privilege_type FROM aclexplode(a) WHERE grantee <> o LOOP EXECUTE format('GRANT %s ON SCHEMA public TO %s', g.privilege_type, CASE g.grantee WHEN 0 THEN 'PUBLIC' ELSE g.grantee::regrole::text END); END LOOP; END \$reset\$"
  running="$(_mode_env CURRENT_VERSION)"
  if ! dc stop server; then
    errln "could not stop the server, so the database was NOT restored and nothing was changed: .env still names ${running:-the running version}, which may still be running (a failed recreate can leave it stopped). Fix the cause (see the log above), then Roll back again from /recovery."
    return 1
  fi
  # Rewrite the preamble's `SET lock_timeout = 0;` (first match only, and only while still in the preamble: blank,
  # `--`, `\` meta-command, SET and set_config lines). A COPY row or function-body line with the same text is data.
  # Then COMMIT, or the RAISE for a dump cut short (see 2).
  if ! awk -v q="'" -v lt="$lt" '
         !body && $0 == "SET lock_timeout = 0;" { print "SET lock_timeout = " q lt q ";"; body = 1; next }
         !body && !($0 == "" || /^--/ || /^\\/ || /^SET / || /^SELECT pg_catalog\.set_config\(/) { body = 1 }
         $0 == "-- PostgreSQL database dump complete" { complete = 1 }
         { print }
         END { if (complete) print "COMMIT;"
               else print "DO $x$ BEGIN RAISE EXCEPTION " q "the backup is incomplete (it does not end like a pg_dump)" q "; END $x$;" }' "$sql" \
     | dc exec -T postgres psql -X -q -v ON_ERROR_STOP=1 -U "$DB_USER" -d "$DB_NAME" -o /dev/null \
         -c BEGIN -c "SET lock_timeout = '$lt'" \
         -c "DO \$restore\$ DECLARE n int; BEGIN SELECT count(pg_terminate_backend(pid)) INTO n FROM pg_stat_activity WHERE datname = current_database() AND pid <> pg_backend_pid(); RAISE NOTICE 'ended % other session(s)', n; END \$restore\$" \
         -c "$reset" -f - > "$log" 2>&1; then
    # The psql text goes to the supervisor log as a plain line (and stays in $log); the ERR line reaches the public
    # /update/status, so it only points at the file.
    echo "psql: $(grep -m1 -E 'ERROR|FATAL' "$log" || tail -n1 "$log")" >&2
    errln "database restore failed: see $log"
    errln "the server is stopped (on purpose: the old version must not run on a database it was not restored for); the database is unchanged (the restore runs in one transaction); .env still names ${running:-the running version}, the version this database belongs to; caddy and /recovery are up. Fix the cause (full psql output: docker compose exec supervisor cat $log), then Roll back again from /recovery; to restore by hand see docs/UPGRADING.md (Restoring by hand)."
    return 1
  fi
}
