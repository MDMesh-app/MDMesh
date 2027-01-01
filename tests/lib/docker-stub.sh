#!/bin/sh
# A docker stand-in that answers like a running MDMesh stack, for the installer suites (tests/installer-answers,
# tests/setup-update). Copy it into a directory first on PATH as `docker`.
#
# Every call is added to $STUB_LOG ("docker ARGS"), and what psql reads on stdin to $STUB_LOG.stdin. Anything not
# listed succeeds and prints nothing. Knobs, from the environment of the run:
#   STUB_STATE    the database's settings/devices count (default 1/0)
#   STUB_ADMIN    the admin account's passwordreset (t or f)
#   STUB_REPAIRS  0: the database repairs (install/sql/post_seed.sql) fail. A run of them adds "psql: post-seed repairs"
#                 to $STUB_LOG
#   STUB_NAMES    the configuration names check (configuration-names-check.sql): dup, psql stops on duplicates (exit
#                 3); many, on 23 groups of 100-character names, listing 20; down, postgres doesn't answer (exit 1);
#                 unset, it passes
#   STUB_EDGE     what inspect says of the edge container (default running)
#   STUB_BIND     the edge's port bindings once the stack's `up` ran (none before it); "fail" makes inspect fail
#   STUB_UP_FAIL  1: the stack's `up` fails (exit 99), which ends the run
#   STUB_BUILD_FAIL 1: the images' build fails (exit 98): `compose build`, and `up --build`
#   PGDATA_VOL    the project's pgdata volume (default none)
#   PG_STOPPED    1: postgres is not running (its stopped container mounts PG_MOUNTS, default /var/lib/postgresql)
#   PG18_IMAGE    the image `compose config --images postgres` names
#   `compose config --format json` is an install on 18 (project mdmesh, its pgdata and pgdata18 volumes), read by this
#                 machine's perl as the image's would (`run … --entrypoint perl IMAGE ARGS`)
#   PG18_BIND     1: its postgres service mounts a directory, not pgdata18, at /var/lib/postgresql
#   PG14          1: the pgdata volume holds a PostgreSQL 14 database, and there is no pgdata18; fail: Docker can't read it
#   DB_SIZE       the database's size in bytes (default 1024)
#   DUMP_FAIL     1: pg_dump fails, after writing a few bytes
#   DUMP_LOCKS    1: pg_dump leaves the install's directory read-only, so .env can't be written after it
#   STUB_MINISIGN a real minisign: `run … --entrypoint minisign IMAGE ARGS` (setup.sh's supervisor-image minisign) runs
#                 it, with the -v mounts' container paths in ARGS turned back into this host's; unset, the image has none
: "${STUB_LOG:?docker-stub.sh needs STUB_LOG}"
echo "docker $*" >> "$STUB_LOG"
pg_running() {
  [ "${PG_STOPPED:-}" != 1 ] \
    || grep -qE '^docker compose (.* )?up -d( --no-recreate)? --wait postgres$|^docker compose (.* )?up -d( --build)?$' "$STUB_LOG"
}
case "$*" in
  "info --format {{.Architecture}}") exit 1 ;;
  "volume ls"*com.docker.compose.volume=pgdata) [ -z "${PGDATA_VOL:-}" ] || echo "$PGDATA_VOL" ;;
  compose*" config --images postgres") echo "${PG18_IMAGE:-}" ;;
  "compose config --format json")
    m='{"type":"volume","source":"pgdata18","target":"/var/lib/postgresql"}'
    [ "${PG18_BIND:-}" != 1 ] || m='{"type":"bind","source":"/srv/pg18","target":"/var/lib/postgresql"}'
    echo '{"name":"mdmesh","services":{"postgres":{"image":"postgres:18","environment":{"POSTGRES_USER":"mdmesh","POSTGRES_DB":"mdmesh","POSTGRES_PASSWORD":"x"},"volumes":['"$m"']}},"volumes":{"pgdata":{"name":"mdmesh_pgdata"},"pgdata18":{"name":"mdmesh_pgdata18"}}}' ;;
  run*" --entrypoint minisign "*)
    # shellcheck disable=SC2016  # docker's own message, $PATH as written
    [ -n "${STUB_MINISIGN:-}" ] || { echo 'docker: exec: "minisign": executable file not found in $PATH' >&2; exit 127; }
    # setup.sh's form: … --entrypoint minisign [-v SRC:DST[:ro]]... IMAGE ARGS. m: a sed s command per mount, DST to SRC.
    while [ "$1" != --entrypoint ]; do shift; done; shift 2; m=''
    while [ "$1" = -v ]; do d=${2#*:}; m="$m;s#^${d%%:*}#${2%%:*}#"; shift 2; done
    shift; n=$#
    while [ "$n" -gt 0 ]; do a=$(printf '%s' "$1" | sed "${m#;}"); shift; set -- "$@" "$a"; n=$((n - 1)); done
    exec "$STUB_MINISIGN" "$@" ;;
  run*" --entrypoint perl "*) while [ "$1" != perl ]; do shift; done; shift 2; exec perl "$@" ;;
  "volume ls -q --filter name=mdmesh_pgdata") [ -z "${PG14:-}" ] || echo mdmesh_pgdata ;;
  run*PG_VERSION*)
    [ "${PG14:-}" != fail ] || { echo 'docker: Error response from daemon: no' >&2; exit 125; }
    [ -z "${PG14:-}" ] || echo 14 ;;
  compose*" ps -q --status running postgres") pg_running && echo pg ;;
  compose*" ps -aq postgres") [ "${PG_STOPPED:-}" != 1 ] || echo pg ;;
  "inspect -f {{range .Mounts}}{{println .Destination}}{{end}} pg") echo "${PG_MOUNTS:-/var/lib/postgresql}" ;;
  *"exec -T -u mdmesh server cat"*) echo OK ;;
  *psql*"pg_database_size"*) pg_running || { echo 'service "postgres" is not running' >&2; exit 1; }; echo "${DB_SIZE:-1024}" ;;
  *psql*"FROM settings)||"*) pg_running || { echo 'service "postgres" is not running' >&2; exit 1; }; echo "${STUB_STATE:-1/0}" ;;
  *psql*"SELECT passwordreset FROM users"*) pg_running || { echo 'service "postgres" is not running' >&2; exit 1; }; echo "${STUB_ADMIN:-}" ;;
  *psql*)
    pg_running || { echo 'service "postgres" is not running' >&2; exit 1; }
    in=$(cat); printf '%s\n' "$in" >> "$STUB_LOG.stdin"
    case "$(printf '%s\n' "$in" | head -n 1)${STUB_NAMES:-}" in
      "-- Post-seed repairs"*) echo "psql: post-seed repairs" >> "$STUB_LOG"; [ "${STUB_REPAIRS:-1}" = 1 ] || exit 3 ;;
      "-- Configuration names are unique"*dup)
        printf 'psql:<stdin>:24: ERROR:  Configurations were not changed: some have the same name. Acme: #12 "Kiosk", #31 "\033[2Jkiosk ".\nCONTEXT:  PL/pgSQL function inline_code_block line 18 at RAISE\n' >&2
        exit 3 ;;
      "-- Configuration names are unique"*many)
        l=$(printf 'x%.0s' $(seq 100)); g=
        for i in $(seq 20); do g="$g${g:+; }Acme: #$i \"$l\", #$((i + 100)) \"$l \""; done
        printf 'psql:<stdin>:27: ERROR:  Configurations were not changed: some have the same name. %s; and 3 more.\n' "$g" >&2
        exit 3 ;;
      "-- Configuration names are unique"*down) echo 'service "postgres" is not running' >&2; exit 1 ;;
    esac ;;
  *" pg_dump "*)
    printf PGDMP
    [ "${DUMP_LOCKS:-}" != 1 ] || chmod a-w .
    [ "${DUMP_FAIL:-}" != 1 ] || { echo 'pg_dump: error: connection to server failed' >&2; exit 1; } ;;
  compose*" up -d --no-recreate --wait postgres"|compose*" up -d --wait postgres") ;;
  compose*" build") [ "${STUB_BUILD_FAIL:-}" != 1 ] || { echo 'failed to solve: a build docker-stub.sh fails' >&2; exit 98; } ;;
  compose*" up "*)
    case "$*" in *" --build") [ "${STUB_BUILD_FAIL:-}" != 1 ] || exit 98 ;; esac
    echo "up env MDMESH_BIND=${MDMESH_BIND-unset} COMPOSE_ENV_FILES=${COMPOSE_ENV_FILES-unset}" >> "$STUB_LOG"
    [ "${STUB_UP_FAIL:-}" != 1 ] || exit 99 ;;
  "compose ps -a -q caddy") echo edge1 ;;
  "inspect --format {{json .HostConfig.PortBindings}} "*)
    grep -qE ' up -d( --build)?$' "$STUB_LOG" || { echo "{}"; exit 0; }
    [ "${STUB_BIND:-}" != fail ] || exit 1
    echo "${STUB_BIND:-}" ;;
  "inspect "*) echo "${STUB_EDGE:-running} t0" ;;
  "compose logs"*) echo "the edge log line" ;;
esac
exit 0
