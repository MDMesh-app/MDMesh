#!/bin/sh
# A docker stand-in that answers like a running MDMesh stack, for the installer suites (tests/installer-answers,
# tests/setup-update). Copy it into a directory first on PATH as `docker`.
#
# Every call is added to $STUB_LOG ("docker ARGS"), and what psql reads on stdin to $STUB_LOG.stdin. Anything not
# listed succeeds and prints nothing. Knobs, from the environment of the run:
#   STUB_STATE    the database's settings/devices count (default 1/0)
#   STUB_ADMIN    the admin account's passwordreset (t or f)
#   STUB_REPAIRS  the database repairs' postcondition (default 1)
#   STUB_EDGE     what inspect says of the edge container (default running)
#   STUB_BIND     the edge's port bindings once the stack's `up` ran (none before it); "fail" makes inspect fail
#   STUB_UP_FAIL  1: the stack's `up` fails (exit 99), which ends the run
#   PGDATA_VOL    the project's pgdata volume (default none)
#   PG_STOPPED    1: postgres is not running (its stopped container mounts PG_MOUNTS, default /var/lib/postgresql)
#   PG18_IMAGE    the image `compose config --images postgres` names
#   `compose config --format json` is an install on 18 (project mdmesh, its pgdata and pgdata18 volumes), read by this
#                 machine's perl as the image's would (`run … --entrypoint perl IMAGE ARGS`)
#   PG18_BIND     1: its postgres service mounts a directory, not pgdata18, at /var/lib/postgresql
#   PG14          1: the pgdata volume holds a PostgreSQL 14 database, and there is no pgdata18; fail: Docker can't read it
#   DB_SIZE       the database's size in bytes (default 1024)
#   DUMP_FAIL     1: pg_dump fails, after writing a few bytes
: "${STUB_LOG:?docker-stub.sh needs STUB_LOG}"
echo "docker $*" >> "$STUB_LOG"
case "$*" in
  "info --format {{.Architecture}}") exit 1 ;;
  "volume ls"*com.docker.compose.volume=pgdata) [ -z "${PGDATA_VOL:-}" ] || echo "$PGDATA_VOL" ;;
  compose*" config --images postgres") echo "${PG18_IMAGE:-}" ;;
  "compose config --format json")
    m='{"type":"volume","source":"pgdata18","target":"/var/lib/postgresql"}'
    [ "${PG18_BIND:-}" != 1 ] || m='{"type":"bind","source":"/srv/pg18","target":"/var/lib/postgresql"}'
    echo '{"name":"mdmesh","services":{"postgres":{"image":"postgres:18","environment":{"POSTGRES_USER":"mdmesh","POSTGRES_DB":"mdmesh","POSTGRES_PASSWORD":"x"},"volumes":['"$m"']}},"volumes":{"pgdata":{"name":"mdmesh_pgdata"},"pgdata18":{"name":"mdmesh_pgdata18"}}}' ;;
  run*" --entrypoint perl "*) while [ "$1" != perl ]; do shift; done; shift 2; exec perl "$@" ;;
  "volume ls -q --filter name=mdmesh_pgdata") [ -z "${PG14:-}" ] || echo mdmesh_pgdata ;;
  run*PG_VERSION*)
    [ "${PG14:-}" != fail ] || { echo 'docker: Error response from daemon: no' >&2; exit 125; }
    [ -z "${PG14:-}" ] || echo 14 ;;
  compose*" ps -q --status running postgres") [ "${PG_STOPPED:-}" = 1 ] || echo pg ;;
  compose*" ps -aq postgres") [ "${PG_STOPPED:-}" != 1 ] || echo pg ;;
  "inspect -f {{range .Mounts}}{{println .Destination}}{{end}} pg") echo "${PG_MOUNTS:-/var/lib/postgresql}" ;;
  *"exec -T -u mdmesh server cat"*) echo OK ;;
  *psql*"pg_database_size"*) echo "${DB_SIZE:-1024}" ;;
  *psql*"FROM settings)||"*) echo "${STUB_STATE:-1/0}" ;;
  *psql*"SELECT passwordreset FROM users"*) echo "${STUB_ADMIN:-}" ;;
  *psql*"createnewdevices AND"*) echo "${STUB_REPAIRS:-1}" ;;
  *psql*) cat >> "$STUB_LOG.stdin" ;;
  *" pg_dump "*)
    printf PGDMP
    [ "${DUMP_FAIL:-}" != 1 ] || { echo 'pg_dump: error: connection to server failed' >&2; exit 1; } ;;
  compose*" up -d --no-recreate --wait postgres"|compose*" up -d --wait postgres") ;;
  compose*" up "*)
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
