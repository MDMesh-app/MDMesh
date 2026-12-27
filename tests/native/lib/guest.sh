#!/usr/bin/env bash
# T2 native rig, guest side: runs INSIDE a tests/native container (as root, via `docker exec`), never on a real host.
# run.sh copies it to /t2/guest.sh. Subcommands:
#
#   clone <origin-url>             clone /t2/repo.bundle as t2user into ~t2user/MDMesh, origin set to <origin-url>
#   checkout <sha>                 as t2user: the checkout's main branch moves to <sha> (what `git pull` leaves behind)
#   install <out> [kill-point]     the documented command, as t2user: `sudo BASE_URL=… HTTP_PORT=… ./setup.sh --native -y`
#                                  (T2_BASE_URL, T2_HTTP_PORT from the environment; an empty one leaves BASE_URL or
#                                  HTTP_PORT out; T2_GITHUB_REPO / T2_GITHUB_TOKEN, when set, add GITHUB_REPO= /
#                                  GITHUB_TOKEN=, and T2_REPLACE_DATA adds REPLACE_DATA=), output to <out>. With a kill
#                                  point, SIGKILLs the installer's process group when the point is reached (see KILL POINTS).
#   update-release <sha> <version> [rig-key]  a signed release v<version> of <sha> that `./setup.sh --update` finds (a
#                                  local origin, a throwaway release key committed into the checkout, a curl stub for
#                                  the manifest); with rig-key the release itself carries that key too
#   update <out> <repo>            the documented update, as t2user: `sudo ./setup.sh --update --native`, without -y and
#                                  with stdin closed, GITHUB_REPO=<repo>; output to <out>
#   pg-start                       PostgreSQL installed and started with its init script, as on a host without systemd
#                                  (where nothing else starts it)
#   pg-read-only on|off            every new PostgreSQL session read-only (on) or not (off), so that a write the
#                                  installer makes fails where it makes it
#   pg-hold-template on|off        a session held open on template1 (on), so CREATE DATABASE fails, or none (off)
#   fail-dump on|off               every pg_dump fails after a few bytes (a stub in /usr/local/bin), or works again
#   dumps                          the names in the backups directory, half-written ones too, comma-separated
#   dump-has <text>                "yes" when the newest pre-upgrade dump restores to SQL holding <text>, else "no"
#   release-state                  the installed release: its version and a fingerprint of its ROOT.xml, Tomcat, webapps,
#                                  supervisor code and units (owners, modes, contents)
#   out-holders <file>             how many processes still have <file> open
#   update-locked <out> <repo>     the same update while another updater holds the install's update lock
#   update-lock                    the update lock (the checkout's .update.lock): its owner and mode, then "free" when no
#                                  process has it open and it can be taken, else "held" and who has it open; or "missing"
#   move-clone <version>           as t2user, with sudo: the checkout detached at origin's v<version>, as an update that stopped
#                                  after moving it leaves it (an older setup.sh's --update, then "no" at its question)
#   decline <out>                  as t2user: `sudo ./setup.sh --native`, answering "no" to its question; output to <out>
#   kill-points                    list the kill points, one per line
#   admin-temp-password <out>      the temporary admin password a fresh install printed in <out>
#   secrets                        a short fingerprint (sha256) of hash.secret / jwt.secretkey in ROOT.xml
#   settings                       what a re-run must keep: base.url and proxy.addresses (ROOT.xml), GITHUB_REPO, a
#                                  fingerprint of GITHUB_TOKEN, and the owner and mode of the supervisor.env they are in
#                                  and of the installed-version record
#   set-token <token>              GITHUB_TOKEN=<token> in the current supervisor.env, as an admin would edit it
#   set-proxy <addresses>          proxy.addresses=<addresses> added to ROOT.xml, as an admin would edit it (docs/OPERATIONS.md)
#   counts                         configurations / devices / users counts (psql as postgres)
#   dup-config [<id>]              add a configuration named as the first one, in upper case with a space after, and
#                                  print its id; "indexed" instead when the names' unique index would refuse it; with
#                                  an id, delete that configuration
#   db-login                       "ok" when ROOT.xml's JDBC.password opens a new connection as the mdmesh role, as the
#                                  server's next connection would; "refused" otherwise
#   new-devices [<create> <id>]    the settings for new devices: createnewdevices and newdeviceconfigurationid ("true 1",
#                                  "false none"); with arguments, set to them first (true|false, a configuration id, or NULL or none)
#   deployed                       "match" when Tomcat serves this checkout's build (server WAR + console)
#   port                           server.xml's HTTP connector port, and whether it is listening ("9090 listening")
#   error-valves                   how many lines of server.xml name an ErrorReportValve (install/tomcat-server.sed adds one)
#   tomcat                         Tomcat's version, catalina.sh's owner, which of temp work webapps/* and copies are there
#   plant-extras / extras          an operator's jar, server.xml edit and log in Tomcat's tree / their owners and md5s
#                                  (server.xml's without the error-page valve line, which an installer may add)
#   block-apache on|off            archive.apache.org unreachable (/etc/hosts, written in place: Docker mounts it), or not
#   old-jars save|restore          lib/catalina.jar copied aside / put back, server stopped, temp/ and work/ gone (a half swap)
#   tc-break jar|webxml|conf       server stopped, then lib/catalina.jar root's (mode 600), or conf/web.xml gone, or
#                                  bin/catalina.sh, conf/web.xml and conf/context.xml gone; tc-files: which of those three are there
#   initialized                    the server's initialized.txt
#   units                          systemctl is-active of the MDMesh units that are installed
#   state                          a diagnostic snapshot (units, ports, owners of the files a re-run must read)
#   collect <dir>                  copy logs and journals into <dir> (inside the container)
#   install-log                    the last installer run's part of /var/log/mdmesh-install.log (T2_INSTALL_LOG), or nothing
#   mark-install-log               end the log's last run there, as every installer run here does first
set -euo pipefail
unset CDPATH

CHECKOUT=/home/t2user/MDMesh
CATALINA=/opt/mdmesh-tc
BASE_DIR=/opt/mdmesh
ROOT_XML=$CATALINA/conf/Catalina/localhost/ROOT.xml
INSTALL_LOG=${T2_INSTALL_LOG:-/var/log/mdmesh-install.log}
INSTALL_LOG_MARK='=== t2: an installer run starts ==='

as_user() { runuser -u t2user -- "$@"; }

cmd_clone() {
  as_user git clone -q /t2/repo.bundle "$CHECKOUT"
  as_user git -C "$CHECKOUT" remote set-url origin "$1"
}

cmd_checkout() {
  as_user git -C "$CHECKOUT" checkout -q -B main "$1"
  as_user git -C "$CHECKOUT" log -1 --format='checked out %h %s'
}

# ---------------------------------------------------------------------------------------------------------------------
# KILL POINTS. Each one names a moment of an upgrade run of install/install-native.sh, recognised by a line the installer
# prints (non-TTY output: step = "▸ Label", run/info = "  · Label…", ok = "  ✓ Label") plus, for some, a condition or a
# delay. When it is reached, the installer's whole process group gets SIGKILL: the harshest interruption (OOM killer,
# a hard reboot of the shell, kill -9), and unlike a closed terminal nothing gets a chance to clean up. The systemd units
# the installer started are not in that group and keep their state, as they would on a real host.
#
# A marker that never appears, or a kill that lands too late (the point's "too late" line is already in the output when
# the kill is due), fails the run loudly as NOT-REACHED: the installer's wording or timing changed, update the table.
# Format: name|marker|condition (a function below, polled; empty = none)|delay seconds after both|too-late line
KILL_POINTS=(
  # role password set (ALTER ROLE, to the one ROOT.xml has) while the old server still runs; the kill lands as Maven starts
  "db-role|PostgreSQL role + database 'mdmesh' ready||0|✓ Maven package"
  # mid Maven build, old server still running
  "mvn|· Maven package|maven_running|2|✓ Maven package"
  # mid console build (npm ci / tsc / vite)
  "npm|· npm ci + vite build|npm_running|1|✓ npm ci + vite build"
  # while systemd stops the old server (the installer waits in `systemctl stop`; hold_stop keeps it there)
  "stopping-server|▸ Backing up the database|server_deactivating|0|pg_dump written"
  # during the pre-upgrade pg_dump (hold_at keeps it there), nothing written yet
  "backup|▸ Backing up the database|held|0|pg_dump written"
  # the dump written, before the deploy's first write: heal_trees' chown -R (hold_at keeps it there)
  "dumped|pg_dump written|held|0|· HTTP port set to"
  # server.xml rewritten, webapps about to be replaced
  "mid-deploy|· HTTP port set to||0|server + console deployed"
  # new code + ROOT.xml in place, supervisor files and unit being rewritten
  "supervisor|▸ Updater supervisor||0|▸ Starting the server"
  # the new server booting (Liquibase migrations)
  "migrating|▸ Starting the server|server_booting|3|✓ database schema ready"
)

maven_running() { pgrep -f 'org\.codehaus\.plexus\.classworlds' > /dev/null; }
npm_running() { pgrep -f 'npm ci|tsc -b|vite build' > /dev/null; }
server_deactivating() { [ "$(systemctl is-active mdmesh-server 2>/dev/null)" = deactivating ]; }
server_booting() { systemctl is-active --quiet mdmesh-server && [ ! -e "$BASE_DIR/initialized.txt" ]; }

# hold_stop / release_stop: an idle Tomcat stops in milliseconds, too fast for the poll above to see the unit
# deactivating (on CI it never did). For stopping-server a runtime drop-in (under /run, gone at the next boot) holds the
# stop in ExecStopPost until release_stop, so the kill always lands while the installer waits in `systemctl stop`. The
# hold gives up by itself after 120 s, so a lost rig cannot wedge the stop ($$ is a literal $ in a unit file). After
# the kill systemd finishes the stop, as it would on a real host; the re-run then starts without the drop-in.
HOLD_DIR=/run/systemd/system/mdmesh-server.service.d
HOLD_FLAG=/run/t2-release-stop
hold_stop() {
  rm -f "$HOLD_FLAG"
  mkdir -p "$HOLD_DIR"
  printf '[Service]\nTimeoutStopSec=180\nExecStopPost=/bin/sh -c "i=0; while [ ! -e %s ] && [ $$i -lt 1200 ]; do sleep 0.1; i=$$((i+1)); done"\n' \
    "$HOLD_FLAG" > "$HOLD_DIR/t2-hold.conf"
  systemctl daemon-reload
}
release_stop() {
  local i
  [ -e "$HOLD_DIR/t2-hold.conf" ] || return 0
  touch "$HOLD_FLAG"
  for i in $(seq 1 300); do server_deactivating || break; sleep 0.1; done
  rm -f "$HOLD_DIR/t2-hold.conf" "$HOLD_FLAG"
  rmdir "$HOLD_DIR" 2>/dev/null || true
  systemctl daemon-reload
}

# hold_at POINT / held / release_hold: a stub in /usr/local/bin, first on the installer's PATH, stops the run at POINT for
# up to 120 s (then the too-late line fails it): in the middle of pg_dump, or at heal_trees' chown -R, before it runs.
HELD=/run/t2-held
hold_at() {
  local cmd=pg_dump when='*' out=PGDMP
  if [ "$1" = dumped ]; then cmd='chown'; out=; when="\"-R mdmesh:mdmesh $CATALINA\""; fi
  rm -f "$HELD"
  printf '#!/bin/sh\ncase "$*" in %s) printf "%s"; touch %s; exec sleep 120 ;; esac\nexec /usr/bin/%s "$@"\n' \
    "$when" "$out" "$HELD" "$cmd" > "/usr/local/bin/$cmd"
  chmod 755 "/usr/local/bin/$cmd"
}
held() { [ -e "$HELD" ]; }
release_hold() { rm -f "$HELD" /usr/local/bin/pg_dump /usr/local/bin/chown; }

cmd_fail_dump() {
  if [ "$1" = off ]; then rm -f /usr/local/bin/pg_dump; return; fi
  printf '#!/bin/sh\nprintf PGDMP\necho "pg_dump: error: t2: the dump fails" >&2\nexit 1\n' > /usr/local/bin/pg_dump
  chmod 755 /usr/local/bin/pg_dump
}
cmd_dumps() { { ls -A "$BASE_DIR/backups" 2>/dev/null || true; } | paste -sd, -; }
cmd_dump_has() {
  local f
  f=$(find "$BASE_DIR/backups" -name 'mdmesh-pre-upgrade-*.dump' | sort | tail -n 1)
  if [ -n "$f" ] && pg_restore -f - "$f" | grep -F -- "$1" > /dev/null; then echo yes; else echo no; fi
}
cmd_release_state() {
  echo "$(cat /etc/mdmesh/installed-version 2>/dev/null || sup_param CURRENT_VERSION)" "$(
    { find "$ROOT_XML" "$CATALINA/conf/server.xml" "$CATALINA/bin" "$CATALINA/lib" "$CATALINA/webapps" "$BASE_DIR/supervisor" \
        "$BASE_DIR/files/agent.apk" /etc/mdmesh/supervisor.env /etc/systemd/system/mdmesh-*.service \
        -type f ! -path '*/apk/*' ! -name '*.json' \
        -exec stat -c '%U %a %n' {} + -exec md5sum {} + 2>/dev/null || true; } | sort | md5sum | cut -c1-16)"
}

cmd_kill_points() { local p; for p in "${KILL_POINTS[@]}"; do printf '%s\n' "${p%%|*}"; done; }

# The pgid of the installer (the oldest process running install-native.sh), or nothing.
installer_pgid() {
  local p
  p=$(pgrep -o -f 'install/install-native\.sh' || true)
  [ -n "$p" ] || return 0
  ps -o pgid= -p "$p" | tr -d ' ' || true
}

cmd_install() {
  local out=$1 point=${2:-} spec="" marker cond delay late rc=0 pid pg i
  cmd_mark_install_log
  # T2_BASE_URL / T2_HTTP_PORT empty: the command without BASE_URL / HTTP_PORT (a re-run must keep the base URL and
  # the port the install has). The values are the rig's own (no quotes in them).
  local env_args=""
  [ -z "${T2_BASE_URL:-}" ] || env_args+="BASE_URL='$T2_BASE_URL' "
  [ -z "${T2_HTTP_PORT:-}" ] || env_args+="HTTP_PORT='$T2_HTTP_PORT' "
  [ "${T2_ALLOW_HTTP:-1}" != 1 ] || env_args+="MDMESH_ALLOW_HTTP=1 "   # the rig's lab URL is http://
  [ -z "${T2_GITHUB_REPO+x}" ] || env_args+="GITHUB_REPO='$T2_GITHUB_REPO' "
  [ -z "${T2_GITHUB_TOKEN+x}" ] || env_args+="GITHUB_TOKEN='$T2_GITHUB_TOKEN' "
  [ -z "${T2_REPLACE_DATA:-}" ] || env_args+="REPLACE_DATA='$T2_REPLACE_DATA' "
  if [ -n "$point" ]; then
    for spec in "${KILL_POINTS[@]}"; do [ "${spec%%|*}" = "$point" ] && break; spec=""; done
    [ -n "$spec" ] || { echo "unknown kill point: $point (known: $(cmd_kill_points | tr '\n' ' '))" >&2; return 2; }
    IFS='|' read -r _ marker cond delay late <<< "$spec"
    case "$point" in
      stopping-server) hold_stop; trap release_stop EXIT ;;
      backup|dumped) hold_at "$point"; trap release_hold EXIT ;;
    esac
  fi
  : > "$out"
  # The user's shell: a login shell of the sudo user in the checkout, running the documented command. setsid gives the
  # run a session (and process group) of its own, as a terminal would.
  setsid runuser -l t2user -c "cd MDMesh && exec sudo ${env_args}./setup.sh --native -y" \
    < /dev/null > "$out" 2>&1 &
  pid=$!
  if [ -z "$point" ]; then
    wait "$pid" || rc=$?
    echo "T2 install rc=$rc"
    return "$rc"
  fi
  # Wait for the marker (and the condition) while the installer is still running.
  for i in $(seq 1 72000); do   # 60 minutes at 0.05 s
    if grep -qF -- "$marker" "$out" && { [ -z "$cond" ] || "$cond"; }; then break; fi
    if ! kill -0 "$pid" 2>/dev/null; then
      wait "$pid" || rc=$?
      echo "T2 kill point $point NOT REACHED: the installer exited (rc=$rc) before it (marker: $marker)"
      return 3
    fi
    sleep 0.05
  done
  [ "$i" -lt 72000 ] || { echo "T2 kill point $point: timed out waiting for it"; return 3; }
  sleep "${delay:-0}"
  if [ -n "$late" ] && grep -qF -- "$late" "$out"; then
    echo "T2 kill point $point NOT REACHED: the kill was due after '$late' had already happened (timing changed?)"
    wait "$pid" 2>/dev/null || true
    return 3
  fi
  pg=$(installer_pgid)
  if [ -z "$pg" ]; then
    wait "$pid" || rc=$?
    echo "T2 kill point $point NOT REACHED: the installer had already exited (rc=$rc)"
    return 3
  fi
  echo "T2 kill point $point: SIGKILL to process group $pg; last installer line: $(grep -v '^[[:space:]]*$' "$out" | tail -n 1)"
  kill -KILL -- "-$pg" 2>/dev/null || true
  # The user's side of the session (runuser, sudo: sudo runs the installer in a process group of its own) notices and
  # exits; never wait on it forever.
  for i in $(seq 1 100); do kill -0 "$pid" 2>/dev/null || break; sleep 0.1; done
  local left
  left=$(ps -eo pid=,pgid=,args= | awk -v g="$pg" '$2 == g' || true)
  if [ -n "$left" ]; then echo "T2 kill point $point: still running after the kill:"; printf '%s\n' "$left" | sed 's/^/    /'; fi
  if kill -0 "$pid" 2>/dev/null; then
    echo "T2 kill point $point: the session wrapper (runuser/sudo) did not exit; killing the session"
    pkill -KILL -s "$pid" 2>/dev/null || true
  fi
  wait "$pid" 2>/dev/null || true
  echo "T2 install killed at $point"
  return 0
}

# cmd_update_release SHA VERSION: a signed release vVERSION of SHA for `./setup.sh --update` to find, with no GitHub
# involved, shaped like a squash-merged release: origin a local bare repository whose tag vVERSION is a commit of its
# own holding SHA's code (SHA's tree, on SHA's parent), so it is not an ancestor of the checkout; a throwaway release key
# (minisign, which the install put in), committed as t2user into the checkout's release/minisign.pub (the key --update
# checks with; the release keeps the real one, which its agent APK download needs), so the checkout is SHA plus a commit,
# on SHA's release; and a curl in /t2/stub that answers the release's manifest downloads from /t2/rel, passing every
# other call to the real one. Prints the release commit last ("release <commit>").
# With rig-key, the release's own release/minisign.pub is the rig's key, as a real release carries the key that signs
# it: a checkout ON the release (update-resumed moves the clone there before --update) can then verify it. Its agent APK
# download, which needs the real key, is then not verified.
cmd_update_release() {
  local sha=$1 ver=$2 keyed=${3:-} rel tree
  command -v minisign > /dev/null || { echo "no minisign in the guest (the install puts it in)" >&2; return 1; }
  mkdir -p /t2/rel /t2/stub
  git clone -q --bare /t2/repo.bundle /t2/origin.git
  minisign -G -W -p /t2/rig.pub -s /t2/rig.key > /dev/null
  tree=$(git -C /t2/origin.git rev-parse "$sha^{tree}")
  if [ "$keyed" = rig-key ]; then
    # SHA's tree with release/minisign.pub replaced (a scratch index, so the bare repository's own is untouched).
    tree=$(export GIT_INDEX_FILE=/t2/rel/index
           git -C /t2/origin.git read-tree "$tree" \
             && git -C /t2/origin.git update-index --cacheinfo "100644,$(git -C /t2/origin.git hash-object -w /t2/rig.pub),release/minisign.pub" \
             && git -C /t2/origin.git write-tree) || return 1
    rm -f /t2/rel/index
  fi
  rel=$(git -C /t2/origin.git -c user.name=t2 -c user.email=t2@t2.test \
          commit-tree "$tree" -p "$sha^" -m "v$ver (t2: the code under test, squash-merged)")
  git -C /t2/origin.git tag "v$ver" "$rel"
  printf '{\n  "version": "%s",\n  "channel": "stable",\n  "commit": "%s"\n}\n' "$ver" "$rel" > /t2/rel/manifest.json
  minisign -S -s /t2/rig.key -m /t2/rel/manifest.json > /dev/null
  as_user git -C "$CHECKOUT" remote set-url origin /t2/origin.git
  as_user cp /t2/rig.pub "$CHECKOUT/release/minisign.pub"
  as_user git -C "$CHECKOUT" -c user.name=t2 -c user.email=t2@t2.test commit -q -m "t2: the rig's release key" release/minisign.pub
  # shellcheck disable=SC2016  # the stub's own variables
  printf '%s\n' '#!/bin/sh' \
    "# The rig's release v$ver: its manifest files from /t2/rel; anything else goes to the real curl." \
    'f=""; out=""; prev=""' \
    'for a; do' \
    "  case \"\$a\" in https://github.com/*/releases/download/v$ver/*) f=/t2/rel/\${a##*/} ;; esac" \
    '  [ "$prev" != -o ] || out=$a; prev=$a' \
    'done' \
    '[ -n "$f" ] || exec /usr/bin/curl "$@"' \
    '[ -f "$f" ] || { printf 404; exit 0; }' \
    'cp "$f" "$out" && printf 200' > /t2/stub/curl
  chmod 755 /t2/stub/curl
  as_user git -C "$CHECKOUT" log -1 --format='checked out %h %s'
  echo "release $rel"
}

# cmd_update OUT REPO: the documented update, as t2user: `sudo ./setup.sh --update --native`, WITHOUT -y and with stdin
# from /dev/null (any question reads end-of-file and stops it), with /t2/stub first on PATH and GITHUB_REPO=REPO (the
# updater setting the install has; --update can't read a repo from the local origin). Output to OUT.
cmd_update() {
  local out=$1 repo=$2 rc=0
  cmd_mark_install_log
  : > "$out"
  setsid runuser -l t2user -c "cd MDMesh && exec sudo env PATH=/t2/stub:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin GITHUB_REPO='$repo' ./setup.sh --update --native" \
    < /dev/null > "$out" 2>&1 || rc=$?
  echo "T2 update rc=$rc"
  return "$rc"
}

cmd_pg_start() {
  apt-get update -qq && apt-get install -y -qq --no-install-recommends postgresql > /dev/null && service postgresql start
}

cmd_pg_read_only() {
  local sql="ALTER SYSTEM SET default_transaction_read_only = on"
  [ "$1" = on ] || sql="ALTER SYSTEM RESET default_transaction_read_only"
  ( cd / && runuser -u postgres -- env PGOPTIONS='-c default_transaction_read_only=off' \
      psql -X -q -v ON_ERROR_STOP=1 -c "$sql" -c 'SELECT pg_reload_conf()' > /dev/null )
}

cmd_pg_hold_template() {
  if [ "$1" = on ]; then
    ( cd / && setsid runuser -u postgres -- psql -X -q -d template1 -c 'SELECT pg_sleep(3600)' > /dev/null 2>&1 & )
    for _ in $(seq 50); do   # until the session is there
      [ "$(cd / && runuser -u postgres -- psql -X -tAc "SELECT count(*) FROM pg_stat_activity WHERE datname='template1'")" -gt 0 ] && return 0
      sleep 0.2
    done
    return 1
  fi
  ( cd / && runuser -u postgres -- psql -X -q -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname='template1'" > /dev/null )
}

cmd_out_holders() { find /proc/[0-9]*/fd -lname "$1" 2>/dev/null | wc -l; }

# cmd_update_locked OUT REPO: cmd_update while another updater (flock(1) here) holds the update lock, as a one-click
# update, Roll back or another ./setup.sh would (supervisor/updater.sh). -o: the update itself gets no lock fd.
cmd_update_locked() { flock -n -E 98 -o "$CHECKOUT/.update.lock" bash "$0" update "$@"; }

# cmd_update_lock: see the header. A process that keeps the lock open (a daemon an installer run started, say) keeps
# it held, and every later ./setup.sh stops.
cmd_update_lock() {
  local f=$CHECKOUT/.update.lock who
  [ -e "$f" ] || { echo missing; return 0; }
  who=$(find /proc/[0-9]*/fd -maxdepth 1 -lname "$f" 2>/dev/null | cut -d/ -f3 | sort -un \
        | while read -r p; do printf ' %s(%s)' "$(cat "/proc/$p/comm" 2>/dev/null)" "$p"; done) || true
  if [ -z "$who" ] && flock -n "$f" true; then echo "$(stat -c '%U:%G %a' "$f") free"
  else echo "$(stat -c '%U:%G %a' "$f") held${who:- (no open fd found)}"; fi
}

# cmd_move_clone VERSION: as an older setup.sh's --update moves it, under sudo from t2user (so as root, with SUDO_UID
# set, which is how git accepts t2user's checkout): fetch the tag from origin, then a detached checkout of it. Not as
# t2user: origin (/t2/origin.git, made by update-release) is root's, and git refuses another user's repository
# ("dubious ownership").
cmd_move_clone() {
  setsid runuser -l t2user -c "cd MDMesh && sudo git fetch -q --no-tags origin 'refs/tags/v$1:refs/tags/v$1' \
    && sudo git -c advice.detachedHead=false checkout -q --detach 'v$1'"
  as_user git -C "$CHECKOUT" log -1 --format='checked out %h %s'
}

# cmd_decline OUT: what a 0.5.0 setup.sh's --update ends in once it has moved the clone (it hands over without
# MDMESH_UPDATING, so the installer asks), answered "no". Output to OUT.
cmd_decline() {
  local out=$1 rc=0
  cmd_mark_install_log
  : > "$out"
  printf 'no\n' | setsid runuser -l t2user -c "cd MDMesh && exec sudo ./setup.sh --native" > "$out" 2>&1 || rc=$?
  echo "T2 decline rc=$rc"
  return "$rc"
}

cmd_admin_temp_password() {
  sed -n 's/.*admin \/ \([0-9a-f]\{16,\}\).*/\1/p' "$1" | head -n 1
}

fp() { if [ -n "$1" ]; then printf '%s' "$1" | sha256sum | cut -c1-16; else echo none; fi; }
xml_param() { sed -n "s/.*name=\"$1\"[[:space:]]*value=\"\([^\"]*\)\".*/\1/p" "$ROOT_XML" 2>/dev/null | head -n 1; }

cmd_secrets() {
  [ -f "$ROOT_XML" ] || { echo "ROOT.xml=missing"; return 0; }
  echo "hash.secret=$(fp "$(xml_param hash.secret)")"
  echo "jwt.secretkey=$(fp "$(xml_param jwt.secretkey)")"
}

# The supervisor's settings file: /etc/mdmesh/supervisor.env, or $BASE_DIR/supervisor.env before v0.3.2.
sup_env_file() { if [ -f /etc/mdmesh/supervisor.env ]; then echo /etc/mdmesh/supervisor.env; else echo "$BASE_DIR/supervisor.env"; fi; }
sup_param() { sed -n "s/^$1=//p" "$(sup_env_file)" 2>/dev/null | tail -n 1; }

# A hand edit, not GITHUB_TOKEN= on the install command: an installer from before v0.3.2 aborts when GitHub refuses the
# release lookup (as it does for a dummy token). GNU sed -i keeps the file's owner and mode.
cmd_set_token() { sed -i "s/^GITHUB_TOKEN=.*/GITHUB_TOKEN=$1/" "$(sup_env_file)"; }
# Rewritten in place (not sed -i, which would make it root's): the installer reads ROOT.xml as the service user. Its
# mtime is kept: a newer one makes Tomcat redeploy the running server ~10 s later, under the checks that follow.
cmd_set_proxy() {
  local xml t
  t=$(stat -c %y "$ROOT_XML")
  xml=$(grep -v 'name="proxy.addresses"' "$ROOT_XML" | sed "s#</Context>#    <Parameter name=\"proxy.addresses\" value=\"$1\"/>\n</Context>#")
  printf '%s\n' "$xml" > "$ROOT_XML" && touch -d "$t" "$ROOT_XML"
}

cmd_settings() {
  echo "base.url=$(xml_param base.url)"
  echo "proxy.addresses=$(xml_param proxy.addresses)"
  echo "GITHUB_REPO=$(sup_param GITHUB_REPO)"
  echo "GITHUB_REPO_FROM=$(sup_param GITHUB_REPO_FROM)"
  echo "GITHUB_TOKEN=$(fp "$(sup_param GITHUB_TOKEN)")"
  echo "supervisor.env=$(stat -c '%U:%G %a' /etc/mdmesh/supervisor.env 2>/dev/null || echo missing)"
  echo "installed-version=$(stat -c '%U:%G %a' /etc/mdmesh/installed-version 2>/dev/null || echo missing)"
}

psql_pg() { (cd / && runuser -u postgres -- psql -X -d mdmesh -tAc "$1"); }

cmd_dup_config() {
  if [ "$#" = 1 ]; then psql_pg "DELETE FROM configurations WHERE id = $1" > /dev/null; return; fi
  if [ -n "$(psql_pg "SELECT to_regclass('configurations_customer_name_key')")" ]; then echo indexed; return; fi
  psql_pg "WITH n AS (INSERT INTO configurations (name, customerId) SELECT upper(name) || ' ', customerId
    FROM configurations ORDER BY id LIMIT 1 RETURNING id) SELECT id FROM n"
}

cmd_db_login() {
  if (cd / && PGPASSWORD=$(xml_param JDBC.password) psql -X -h 127.0.0.1 -U mdmesh -d mdmesh -tAc 'SELECT 1') > /dev/null 2>&1
  then echo ok; else echo refused; fi
}

cmd_counts() {
  psql_pg "SELECT 'configurations='||(SELECT count(*) FROM configurations)||' devices='||(SELECT count(*) FROM devices)||' users='||(SELECT count(*) FROM users)"
}

cmd_new_devices() {
  [ "$#" = 0 ] || psql_pg "UPDATE settings SET createnewdevices=$1, newdeviceconfigurationid=${2/#none/NULL}" > /dev/null
  psql_pg "SELECT createnewdevices||' '||coalesce(newdeviceconfigurationid::text, 'none') FROM settings"
}

# What Tomcat serves is this checkout's build: the exploded webapp holds the checkout's server/target/launcher.war (files
# the console build overlays excepted) and the checkout's console (web/dist). Prints "match" or the differences.
unit_java_home() { systemctl show -p Environment --value mdmesh-server 2>/dev/null | tr ' ' '\n' | sed -n 's/^JAVA_HOME=//p'; }
cmd_deployed() {
  local war=$CHECKOUT/server/target/launcher.war dist=$CHECKOUT/web/dist root=$CATALINA/webapps/ROOT tmp jar f bad=""
  jar=$(unit_java_home)/bin/jar
  if [ ! -f "$war" ] || [ ! -d "$dist" ] || [ ! -x "$jar" ]; then
    echo "nothing to compare (WAR, console build or the unit's jar tool missing)"; return 0
  fi
  tmp=$(mktemp -d)
  (cd "$tmp" && "$jar" -xf "$war")
  while IFS= read -r f; do
    f=${f#"$tmp"/}
    [ -e "$dist/$f" ] && continue
    cmp -s "$tmp/$f" "$root/$f" || bad="$bad WAR:$f"
  done < <(find "$tmp" -type f)
  while IFS= read -r f; do
    f=${f#"$dist"/}
    cmp -s "$dist/$f" "$root/$f" || bad="$bad console:$f"
  done < <(find "$dist" -type f)
  rm -rf "$tmp"
  if [ -z "$bad" ]; then echo match; else echo "differs:$(printf '%s' "$bad" | cut -c1-300)"; fi
}

# The HTTP/1.1 connector port in server.xml, and whether something listens there: "<port> listening" when it does.
cmd_port() {
  local port
  port=$(sed -nE 's#.*<Connector port="([0-9]+)" protocol="HTTP/1\.1".*#\1#p' "$CATALINA/conf/server.xml" 2>/dev/null | head -n 1)
  if [ -n "$port" ] && ss -ltn 2>/dev/null | awk '{print $4}' | grep -qE ":$port\$"; then echo "$port listening"; else echo "${port:-none} not-listening"; fi
}

cmd_error_valves() { grep -c 'ErrorReportValve' "$CATALINA/conf/server.xml" || true; }

# The server JVM's UseBASE64Intrinsics, as jcmd reads it from the live process as the service user: its value and where
# it came from ("false {command line}" once the installer sets -XX:-UseBASE64Intrinsics).
cmd_base64_flag() {
  (cd / && runuser -u mdmesh -- "$(unit_java_home)/bin/jcmd" org.apache.catalina.startup.Bootstrap VM.flags -all 2>/dev/null) \
    | sed -nE 's/^[[:space:]]*bool[[:space:]]+UseBASE64Intrinsics[[:space:]]+= ([a-z]+)[[:space:]].*(\{[^}]*\})[[:space:]]*$/\1 \2/p'
}

cmd_tomcat() {
  local v
  v=$(cd / && runuser -u mdmesh -- "$(unit_java_home)/bin/java" -cp "$CATALINA/lib/catalina.jar" org.apache.catalina.util.ServerInfo \
      | sed -n 's/^Server number: *\([0-9]*\.[0-9]*\.[0-9]*\).*/\1/p') || v=''
  echo "${v:-none} $(stat -c %U "$CATALINA/bin/catalina.sh") $(cd "$CATALINA" && ls -d temp work webapps/* .tc-new.* /opt/mdmesh-runtime/apache-tomcat-* 2>/dev/null | paste -sd, -)"
}
EXTRAS="lib/t2-operator.jar conf/server.xml logs/t2-keep.log"
cmd_plant_extras() {
  # shellcheck disable=SC2016  # the inner shell's positional
  runuser -u mdmesh -- sh -c 'cd "$1" && echo t2 > lib/t2-operator.jar && echo t2 > logs/t2-keep.log \
    && sed -i "s/connectionTimeout=\"20000\"/connectionTimeout=\"20001\"/" conf/server.xml' _ "$CATALINA"
}
# shellcheck disable=SC2086  # EXTRAS is a list
cmd_extras() {
  cd "$CATALINA" && stat -c '%U %n' $EXTRAS && md5sum lib/t2-operator.jar logs/t2-keep.log
  echo "$(grep -v 'ErrorReportValve' conf/server.xml | md5sum | cut -d' ' -f1)  conf/server.xml"
}
cmd_block_apache() {
  local h; h=$(grep -v ' archive\.apache\.org$' /etc/hosts); [ "$1" != on ] || h+=$'\n0.0.0.0 archive.apache.org\n:: archive.apache.org'
  printf '%s\n' "$h" > /etc/hosts
}
cmd_old_jars() {
  if [ "$1" = save ]; then mkdir -p /t2/old-jars && cp "$CATALINA/lib/catalina.jar" /t2/old-jars/; return; fi
  systemctl stop mdmesh-server && cp /t2/old-jars/*.jar "$CATALINA/lib/" && rm -rf "$CATALINA/temp" "$CATALINA/work"
}

cmd_tc_break() {
  systemctl stop mdmesh-server
  if [ "$1" = jar ]; then chown root:root "$CATALINA/lib/catalina.jar" && chmod 600 "$CATALINA/lib/catalina.jar"
  elif [ "$1" = webxml ]; then rm -f "$CATALINA/conf/web.xml"
  else rm -f "$CATALINA/bin/catalina.sh" "$CATALINA/conf/web.xml" "$CATALINA/conf/context.xml"; fi
}
cmd_tc_files() { cd "$CATALINA" && ls -d bin/catalina.sh conf/context.xml conf/web.xml 2>/dev/null | paste -sd, -; }

cmd_initialized() { cat "$BASE_DIR/initialized.txt" 2>/dev/null || echo "(no $BASE_DIR/initialized.txt)"; }

cmd_units() {
  local u
  for u in mdmesh-server mdmesh-supervisor; do
    if [ -n "$(systemctl list-unit-files --no-legend "$u.service" 2>/dev/null)" ]; then
      echo "$u=$(systemctl is-active "$u" 2>/dev/null || true)"
    fi
  done
}

cmd_state() {
  echo "--- units"; cmd_units; systemctl is-active postgresql 2>/dev/null | sed 's/^/postgresql=/' || true
  echo "--- listening"; ss -ltnp 2>/dev/null | sed -n '1!p' || true
  echo "--- initialized.txt"; cmd_initialized | head -c 400; echo
  echo "--- owners of what a re-run reads or writes"
  ls -la "$CATALINA/conf" "$CATALINA/conf/Catalina/localhost" 2>&1 || true
  ls -la "$CATALINA/webapps" "$BASE_DIR" "$BASE_DIR/supervisor" /etc/mdmesh 2>&1 || true
  find "$CATALINA" "$BASE_DIR" -maxdepth 4 \( -name '.*.mdmesh-tmp.*' -o ! -user mdmesh \) -printf '%u %m %p\n' 2>/dev/null | head -n 40 || true
  echo "--- installer processes"; pgrep -af 'install-native|mvn|npm|vite' || true
}

# The installer empties its log once it starts changing the host, but a run that stops sooner appends to the last
# one's. So each run here first marks the log (when there is one), and install-log prints what follows the last mark.
cmd_mark_install_log() { [ ! -f "$INSTALL_LOG" ] || printf '%s\n' "$INSTALL_LOG_MARK" >> "$INSTALL_LOG"; }
cmd_install_log() {
  [ ! -f "$INSTALL_LOG" ] || awk -v m="$INSTALL_LOG_MARK" 'NR == FNR { if ($0 == m) n = FNR; next } FNR > n' \
    "$INSTALL_LOG" "$INSTALL_LOG"
}

cmd_collect() {
  local d=$1 u
  mkdir -p "$d"
  cp -f /var/log/mdmesh-install.log "$d/" 2>/dev/null || true
  cp -f /t2/out/*.out "$d/" 2>/dev/null || true
  for u in mdmesh-server mdmesh-supervisor postgresql; do
    journalctl -u "$u" --no-pager -o short-iso > "$d/journal-$u.log" 2>&1 || true
  done
  journalctl -b --no-pager -o short-iso | tail -n 3000 > "$d/journal-boot.log" 2>&1 || true
  cmd_state > "$d/state.txt" 2>&1 || true
  cp -rf "$CATALINA/logs" "$d/tomcat-logs" 2>/dev/null || true
}

cmd=${1:?usage: guest.sh <subcommand> ...}; shift
case "$cmd" in
  clone|checkout|install|update-release|update|update-locked|update-lock|pg-start|pg-read-only|pg-hold-template|fail-dump|dumps|dump-has|release-state|out-holders|move-clone|decline|admin-temp-password|secrets|settings|set-token|set-proxy|counts|new-devices|dup-config|db-login|deployed|port|error-valves|base64-flag|tomcat|plant-extras|extras|block-apache|old-jars|tc-break|tc-files|initialized|units|state|collect|install-log|mark-install-log) "cmd_${cmd//-/_}" "$@" ;;
  kill-points) cmd_kill_points ;;
  *) echo "unknown subcommand: $cmd" >&2; exit 2 ;;
esac
