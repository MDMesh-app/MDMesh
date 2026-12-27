#!/usr/bin/env bash
# Lean native (non-Docker) installer for MDMesh — Debian/Ubuntu. Stands up Postgres + Tomcat 9 + the
# server on the host and assumes you terminate TLS yourself (your own reverse proxy / cert, or Caddy in
# front). For the turnkey experience use ./setup.sh (Docker). Flags: -y/--yes (skip confirm), -v/--verbose
# (stream all output instead of hiding it in the log). Best-effort + idempotent; review before prod use.
# Each question can be answered in advance with an environment variable (MDMESH_ASSUME_YES, MDMESH_BASE_URL,
# MDMESH_HTTP_PORT, MDMESH_REPLACE_DATA; the older BASE_URL, HTTP_PORT, REPLACE_DATA and ASSUME_YES still work) or an
# answers file (MDMESH_ANSWERS). A new http:// base URL needs MDMESH_ALLOW_HTTP=1. MDMESH_DRY_RUN=1 only checks the
# answers and prints the plan (no root needed). See install/options.json and DEPLOY.md.
# shellcheck source-path=SCRIPTDIR  # lets shellcheck -x follow lib/*.sh from any working directory
set -euo pipefail
# An exported CDPATH makes cd (here and in every child, e.g. `bash -c 'cd web && …'`) resolve a relative path against
# CDPATH's directories, not the current one — silently building or reading from a same-named directory elsewhere. Unset
# it for this script and its children.
unset CDPATH
# Secrets hygiene: files this script writes (the install log, ROOT.xml, temp downloads) can carry
# the DB password / hash secret, so create everything owner-only by default. Tomcat and the server
# run as the mdmesh user; the deploy step chowns their trees to it, so 0600/0700 artifacts stay
# readable by the things that need them.
umask 077
export PATH="/usr/sbin:/sbin:$PATH"   # useradd/userdel/pg tools live here; not every root shell has it
# -P resolves symbolic links so REPO is the real checkout.
# (No dirname: no program may start before the answers are loaded, the tunnel token would be in its environment.)
case "$0" in */*) cd -P -- "${0%/*}/.." ;; *) cd -P -- .. ;; esac
REPO="$PWD"   # repo root — used for absolute paths inside subshells (e.g. exploding the WAR)
# Shared DB provisioning rules (seed gate, verified seed, post-seed repairs) — same file setup.sh uses.
# shellcheck source=lib/db.sh
. "$REPO/install/lib/db.sh"
# shellcheck source=lib/version.sh
. "$REPO/install/lib/version.sh"
# mdm_envfile_param, mdm_installed_version: the install's own records in /etc/mdmesh (supervisor.env, installed-version).
# shellcheck source=lib/envfile.sh
. "$REPO/install/lib/envfile.sh"
# shellcheck source=lib/url.sh
. "$REPO/install/lib/url.sh"
# as_svc_user / as_postgres / as_mdmesh_role: the service account, postgres (superuser-only statements, in the postgres
# database), or the mdmesh role (anything reading the mdmesh database), isolated from root's environment and terminal.
# shellcheck source=lib/runas.sh
. "$REPO/install/lib/runas.sh"
# shellcheck source=lib/release.sh
. "$REPO/install/lib/release.sh"
# shellcheck source=lib/answers.sh
. "$REPO/install/lib/answers.sh"
# mdm_apt: apt-get, non-interactive, waiting for another apt run's lock.
# shellcheck source=lib/apt.sh
. "$REPO/install/lib/apt.sh"
# mdm_jdk17_base64_affected: which JDK 17 builds have the Base64 decoder bug of CVE-2026-114938 (OpenJDK).
# shellcheck source=lib/jdk.sh
. "$REPO/install/lib/jdk.sh"

# Answers given in advance (install/lib/answers.sh, install/options.json), all checked here, before anything else (a base
# URL that isn't the install's current one gets the rest of its rule below, once ROOT.xml is read).
mdm_answers_load
mdm_answer assume-yes ASSUME_YES flag MDMESH_ASSUME_YES ASSUME_YES
mdm_answer base-url BASE_URL base-url MDMESH_BASE_URL BASE_URL
mdm_answer http-port HTTP_PORT port MDMESH_HTTP_PORT HTTP_PORT
mdm_answer replace-data REPLACE_DATA yes-no MDMESH_REPLACE_DATA REPLACE_DATA
# http_refused URL: URL is http:// and MDMESH_ALLOW_HTTP=1 (a lab or test install) is not set. A new such base URL stops
# the install: Android 9 and later phones can't enroll against it, and enrolled devices keep the address they got.
http_refused() { [ "${1%%://*}" = http ] && [ "${MDMESH_ALLOW_HTTP:-0}" != 1 ]; }

ASSUME_YES="${ASSUME_YES:-0}"; VERBOSE="${VERBOSE:-0}"
for a in "$@"; do
  case "$a" in
    -y|--yes) ASSUME_YES=1 ;;
    -v|--verbose) VERBOSE=1 ;;
    # Anything else stops it: an option meant for something else (setup.sh's --update, say) must not run an install.
    *) echo "Unknown option: $a (the native installer takes -y and -v; from setup.sh: --update, --native)." >&2; exit 2 ;;
  esac
done
# MDMESH_UPDATING=1: `./setup.sh --update` hands over. Over an install (its ROOT.xml) that is an update: nothing to
# confirm, and the base URL, the port and the data are kept, as with -y (an answer given in advance still counts). On a
# host without one it is an install, with its questions. (The release it updates from is the install's own record, read
# below, never anything in the environment.)
HAS_INSTALL=0   # this host has an install: its ROOT.xml
if [ -e /opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml ] || [ -L /opt/mdmesh-tc/conf/Catalina/localhost/ROOT.xml ]; then
  HAS_INSTALL=1
fi
UPDATING=0
if [ "${MDMESH_UPDATING:-0}" = 1 ] && [ "$HAS_INSTALL" = 1 ]; then UPDATING=1; ASSUME_YES=1; fi
# Without -y the run starts with the confirmation, which MDMESH_NONINTERACTIVE=1 can't answer.
[ "$ASSUME_YES" = 1 ] || mdm_ask assume-yes
if [ "${MDMESH_DRY_RUN:-0}" = 1 ]; then
  printf '\n  MDMesh · native install: dry run (MDMESH_DRY_RUN=1)\n\n'
  echo "  The answers check out. Nothing on this host was checked or changed. What a run would do:"
  if [ "$ASSUME_YES" != 1 ]; then mdm_plan_row assume-yes '?' ask
  elif mdm_given assume-yes; then mdm_plan_line assume-yes ''
  else mdm_plan_row assume-yes 1 -y; fi
  _keep=0
  if mdm_given base-url || [ "$ASSUME_YES" != 1 ]; then mdm_plan_line base-url ''
  else mdm_plan_row base-url '(current)' keep; _keep=1; fi
  ! mdm_given base-url || ! http_refused "$BASE_URL" \
    || echo "  base-url: http:// stops the install unless MDMESH_ALLOW_HTTP=1 or it is the install's current base URL."
  if mdm_given base-url && ! _why=$(mdm_check_base_url BASE_URL 2>&1); then
    printf '  base-url: this stops the install unless it is the install'\''s current base URL. %s\n' "$_why"
  fi
  mdm_plan_line http-port 8080 "$ASSUME_YES"
  mdm_plan_line replace-data no "$ASSUME_YES"
  [ "$_keep" = 0 ] || echo "  base-url: a re-run keeps the current one; a fresh install stops without one (set MDMESH_BASE_URL)."
  echo "  A re-run keeps its HTTP port unless one is given. replace-data is asked only when the database holds data."
  echo "  Then, as root: install the packages and runtimes, build the server and run it under systemd (the list a"
  echo "  real run shows before it asks you to type yes)."
  exit 0
fi

[ "$(id -u)" = "0" ] || { echo "Run as root (sudo)."; exit 1; }
command -v apt-get >/dev/null || { echo "This script targets Debian/Ubuntu."; exit 1; }

# ------------------------------------------------------------------------------------------------------
# Lightweight UI (zero deps): colored status lines, a spinner for long steps, and verbose command output
# tucked into a logfile that is auto-expanded only when something fails. Run with -v to stream it inline.
# Colour/spinner auto-disable when stdout isn't a TTY or NO_COLOR is set, so piped runs stay clean.
# ------------------------------------------------------------------------------------------------------
# The log can capture echoed SQL, including the DB password (see the Database step), so it is owner-only: LOGFILE
# (default /var/log/mdmesh-install.log) when, as the run starts, its directory is writable and it is a regular file
# (not a link) or absent; otherwise a fresh private file from mktemp in /tmp (created exclusively, mode 600, so a link
# planted at a fixed /tmp name can't redirect it). That check is made once, before the question; each step reopens the
# log by its path. It is emptied only once the run is confirmed (below the question): answered no, it keeps the
# previous run's log, which may hold the failure being looked into. Nothing writes to it before then, and the error
# handler shows its lines only from then on (_log_started).
LOGFILE="${LOGFILE:-/var/log/mdmesh-install.log}"; _log_tmp=0; _log_started=0
if [ -L "$LOGFILE" ] || { [ -e "$LOGFILE" ] && [ ! -f "$LOGFILE" ]; } || [ ! -d "${LOGFILE%/*}" ] || [ ! -w "${LOGFILE%/*}" ]; then
  LOGFILE=$(mktemp /tmp/mdmesh-install.XXXXXX) || { echo "Could not create a log file (${LOGFILE} is not usable, nor is /tmp)." >&2; exit 1; }
  _log_tmp=1
fi
if [ -t 1 ] && [ -z "${NO_COLOR:-}" ]; then
  c_reset=$'\033[0m'; c_dim=$'\033[2m'; c_grn=$'\033[32m'; c_red=$'\033[31m'
  c_yel=$'\033[33m'; c_cyn=$'\033[36m'; c_bold=$'\033[1m'; TTY=1
else
  c_reset=; c_dim=; c_grn=; c_red=; c_yel=; c_cyn=; c_bold=; TTY=0
fi
hr()   { printf '  %s%s%s\n' "$c_dim" '────────────────────────────────────────────────' "$c_reset"; }
step() { printf '\n%s▸%s %s%s%s\n' "$c_cyn" "$c_reset" "$c_bold" "$1" "$c_reset"; }
ok()   { printf '  %s✓%s %s\n' "$c_grn" "$c_reset" "$1"; }
info() { printf '  %s·%s %s%s%s\n' "$c_dim" "$c_reset" "$c_dim" "$1" "$c_reset"; }

_spin_pid=
_spin_start() {
  [ "$TTY" = 1 ] || { printf '  %s·%s %s…\n' "$c_dim" "$c_reset" "$1"; return; }
  local label="$1" frames='⣾⣽⣻⢿⡿⣟⣯⣷' i=0
  ( while :; do i=$(( (i+1) % ${#frames} )); printf '\r  %s%s%s %s… ' "$c_cyn" "${frames:$i:1}" "$c_reset" "$label"; sleep 0.1; done ) &
  _spin_pid=$!
}
_spin_stop() {
  [ -n "$_spin_pid" ] && { kill "$_spin_pid" 2>/dev/null || true; wait "$_spin_pid" 2>/dev/null || true; _spin_pid=; }
  [ "$TTY" = 1 ] && printf '\r\033[K'
  return 0
}
# fd 3 is the terminal (this run's stdout) for the whole run. The failure messages below go there, so a command that
# fails inside a block whose output goes to the log (`{ … } >> "$LOGFILE"`) is still shown on screen; the log keeps its
# output. Tomcat, the one daemon this run starts itself, is started without fd 3, so it doesn't hold the terminal.
# set -E: the ERR trap also fires for a command that fails inside a function (as_postgres, say), not only in the main
# script. It prints only from the main shell: a subshell that fails ($(…), a pipe) is reported by the command around it.
exec 3>&1
set -E
_show_log() { [ "$_log_started" = 1 ] || return 0; hr; tail -n 30 "$LOGFILE" 2>/dev/null | sed "s/^/    ${c_dim}/;s/$/${c_reset}/"; hr; printf '  full log: %s\n' "$LOGFILE"; }
_fail()     { { _spin_stop; printf '  %s✗ %s%s\n' "$c_red" "$1" "$c_reset"; printf '\n  %sIt failed — last lines of the log:%s\n' "$c_yel" "$c_reset"; _show_log; } >&3; exit 1; }
trap '[ "$BASHPID" != "$$" ] || { _spin_stop; printf "\n  %s✗ install aborted (line %s)%s\n" "$c_red" "$LINENO" "$c_reset"; _show_log; } >&3' ERR

# run "Label" cmd...  — run a command with a ✓/✗ summary. -v streams everything inline; on a TTY the
# default shows the command's latest output line live next to a spinner (so you can watch progress) and
# collapses to a single ✓ when it succeeds; on failure the log tail is shown automatically. Non-TTY runs
# just print a start/✓ line. Full output always goes to $LOGFILE (tail -f it, or re-run with -v).
run() {
  local label="$1"; shift
  printf '\n=== %s ===\n' "$label" >> "$LOGFILE"
  if [ "$VERBOSE" = 1 ]; then
    printf '  %s▸%s %s\n' "$c_cyn" "$c_reset" "$label"
    "$@" 2>&1 | tee -a "$LOGFILE"; [ "${PIPESTATUS[0]}" -eq 0 ] || _fail "$label"
    ok "$label"; return 0
  fi
  if [ "$TTY" != 1 ]; then
    printf '  %s·%s %s…\n' "$c_dim" "$c_reset" "$label"
    "$@" >> "$LOGFILE" 2>&1 || _fail "$label"
    ok "$label"; return 0
  fi
  # TTY: live single-line tail of the command's output, collapsing to ✓ on success.
  local frames='⣾⣽⣻⢿⡿⣟⣯⣷' fi=0 cols width rc_file rc line clip
  cols=$(tput cols 2>/dev/null || echo 100); [ "$cols" -ge 20 ] 2>/dev/null || cols=100
  width=$(( cols - ${#label} - 8 )); [ "$width" -ge 12 ] || width=12
  rc_file=$(mktemp)
  printf '\r\033[K  %s%s%s %s…' "$c_cyn" "${frames:0:1}" "$c_reset" "$label"
  # set +e is local to this pipe subshell: without it, set -e would kill the subshell at a failing
  # command before `echo $?` records the code, and the run would abort raw instead of showing ✗ + log.
  { set +e; "$@" 2>&1; echo $? > "$rc_file"; } | while IFS= read -r line; do
    printf '%s\n' "$line" >> "$LOGFILE"
    line=${line//$'\r'/}; clip=${line:0:$width}
    fi=$(( (fi + 1) % 8 ))
    printf '\r\033[K  %s%s%s %s %s%s%s' "$c_cyn" "${frames:$fi:1}" "$c_reset" "$label" "$c_dim" "$clip" "$c_reset"
  done
  rc=$(cat "$rc_file" 2>/dev/null || echo 1); rm -f "$rc_file"
  printf '\r\033[K'
  [ "$rc" -eq 0 ] || _fail "$label"
  ok "$label"
}

# ------------------------------------------------------------------------------------------------------
# The supervisor's settings (GITHUB_TOKEN included). They live outside $BASE_DIR on purpose: systemd reads an
# EnvironmentFile as root and follows links, so one inside the service user's tree would let that user point it at any
# root-only KEY=VALUE file and receive its contents in the supervisor's environment. The install's own record of the
# release it runs is kept there too (installed-version, written last; see the end of this script).
SUP_ENV_DIR=/etc/mdmesh
# The release this host runs (mdm_installed_version: the install's record, read before anything changes; never the
# clone's tag, which an update stopped halfway or a git pull has already moved) and the one this clone holds.
# Only over an install (HAS_INSTALL, the same signal as UPDATING and the early record write below): a record left by an
# older uninstaller on a host with no install must not make a fresh install say "this host runs vX".
INSTALLED_VERSION=''
if [ "$HAS_INSTALL" = 1 ]; then INSTALLED_VERSION=$(mdm_installed_version "$SUP_ENV_DIR"); fi
CLONE_VERSION=$(mdm_repo_version "$REPO")
# (mdm_native_title, mdm_native_host_line, mdm_native_declined: install/lib/version.sh.)
printf '\n  %s%s%s\n' "$c_bold" "$(mdm_native_title "$UPDATING" "$INSTALLED_VERSION" "$CLONE_VERSION")" "$c_reset"
if [ "$UPDATING" != 1 ] && [ -n "$INSTALLED_VERSION" ]; then
  printf '  %s\n' "$(mdm_native_host_line "$INSTALLED_VERSION" "$CLONE_VERSION")"
fi
cat <<WARN

  ${c_yel}⚠  This will modify THIS host:${c_reset}
    • apt-get install postgresql, maven, curl, python3, aapt (and openjdk-17-jdk where the distro packages it)
    • download Node.js 24 and/or a JDK 17 into /opt/mdmesh-runtime when this host has no suitable one
    • create or alter a PostgreSQL role and database "mdmesh" (an update keeps the role's password)
    • download and unpack Apache Tomcat 9 into /opt/mdmesh-tc (clears its webapps/)
    • write config and uploaded files under /opt/mdmesh (the server logs to the systemd journal)
    • write the updater's settings and the installed release to /etc/mdmesh
    • start Tomcat, run database migrations, and seed the admin account

  Intended for a dedicated server you control. This script does not undo these changes.
  ${c_dim}Details are hidden — re-run with -v to stream them, or: tail -f ${LOGFILE}${c_reset}

WARN
if [ "$ASSUME_YES" != "1" ]; then
  mdm_ask assume-yes
  printf '  Type "yes" to proceed: '
  # End of input (stdin closed, an empty pipe) is a no as well, not an error. An answer that isn't typed at a terminal
  # (end of input, a pipe) isn't echoed, so the prompt's line is ended here.
  if read -r _confirm; then [ -t 0 ] || echo; else _confirm=''; echo; fi   # answer: assume-yes
  if [ "$_confirm" != "yes" ]; then
    mdm_native_declined "$INSTALLED_VERSION" "$CLONE_VERSION" | sed 's/^/  /'
    if [ "$_log_tmp" = 1 ]; then rm -f -- "$LOGFILE"; fi   # the empty one made above
    exit 1
  fi
fi
# Confirmed: from here on the run changes the host. A fresh log, owner-only even if it pre-existed with looser modes
# (umask only covers new files).
# If it can't be emptied (an append-only or immutable file, say), the run carries on with a private file instead.
if ! { : > "$LOGFILE" && chmod 600 "$LOGFILE"; }; then
  _log_old=$LOGFILE
  LOGFILE=$(mktemp /tmp/mdmesh-install.XXXXXX) || { echo "Could not write the log file $_log_old, nor create one in /tmp." >&2; exit 1; }
  echo "  Could not write the log file $_log_old: this run logs to $LOGFILE."
fi
_log_started=1

rand() { mdm_rand; }

printf '\n'
# The base URL (BASE_URL) is settled below, once the existing install's ROOT.xml can be read the safe way.
case "${SMTP_PORT-25}" in ''|*[!0-9]*) echo "  SMTP_PORT must be a number."; exit 1 ;; esac
# SMTP_SSL / SMTP_STARTTLS: what the server and the Docker .env accept ("true" or "1", any case; else false), written
# to ROOT.xml as true/false.
for _v in SMTP_SSL SMTP_STARTTLS; do
  [ -n "${!_v+x}" ] || continue
  case "${!_v,,}" in true|1) printf -v "$_v" true ;; false|0) printf -v "$_v" false ;;
    *) echo "  $_v must be true or false."; exit 1 ;; esac
done
# LEGACY_DEVICE_API / SWAGGER_ENABLED: same values, written to ROOT.xml as 1/0.
for _v in LEGACY_DEVICE_API SWAGGER_ENABLED; do
  [ -n "${!_v+x}" ] || continue
  case "${!_v,,}" in true|1) printf -v "$_v" 1 ;; false|0) printf -v "$_v" 0 ;;
    *) echo "  $_v must be 1 or 0."; exit 1 ;; esac
done
# GITHUB_REPO / GITHUB_TOKEN: the updater's settings. They are written to /etc/mdmesh/supervisor.env, which systemd reads
# (and a root shell might source), so they are allowlists: repo_ok is owner/name in GitHub's characters, with no "." or
# ".." for either part; token_ok is letters, digits and "_" (ghp_…, github_pat_…, a 40-hex classic token), or empty (no
# token). A value passed in the environment that fails stops the install here, before anything changes. (Kept across
# re-runs: see the release-fetch step.)
repo_ok() {
  case "$1" in */*/*|*[!${_MDM_ALNUM}._/-]*) return 1 ;; */*) ;; *) return 1 ;; esac
  case "${1%%/*}" in ''|.|..) return 1 ;; esac
  case "${1#*/}" in ''|.|..) return 1 ;; esac
}
token_ok() { case "$1" in *[!${_MDM_ALNUM}_]*) return 1 ;; esac; }
if [ -n "${GITHUB_REPO:-}" ] && ! repo_ok "$GITHUB_REPO"; then echo "  GITHUB_REPO must be owner/name (e.g. MDMesh-app/MDMesh)."; exit 1; fi
if [ -n "${GITHUB_TOKEN:-}" ] && ! token_ok "$GITHUB_TOKEN"; then echo "  GITHUB_TOKEN must be a GitHub token: letters, digits and _ only."; exit 1; fi
# The HTTP port (HTTP_PORT) is settled below, once the existing install's server.xml can be read the safe way.
DB_PASSWORD=$(rand); HASH_SECRET=$(rand); ADMIN_PASSWORD=$(rand); RESET_TOKEN=$(openssl rand -hex 16)
JWT_SECRET=$(openssl rand -hex 64)   # jwt.secretkey: hex only (see the reuse rule below)
BASE_DIR=/opt/mdmesh
CATALINA=/opt/mdmesh-tc
# Runtimes the installer downloads when the distro's are missing or too old (Debian 12 / Ubuntu 24.04 ship Node 18; Debian
# 13 packages no JDK 17), and Tomcat. Pinned with their published SHA-256s (Tomcat: SHA-512), unpacked under $RUNTIME_DIR:
# root-owned and never handed to $SVC_USER, since root runs them during the install. NODE_VER moves with web/package.json
# "engines", TOMCAT_VER with docker/server.Dockerfile's Tomcat tag (t0-fast checks; CONTRIBUTING.md says how to bump it).
TOMCAT_VER=9.0.125
TOMCAT_SHA=8ade0e83353f9b96ba3780c03c74f3f077b09602e3c3a2071f8e64214a55434a4374e6457443a9a84d8d8427fa184cd956383c7003aae0562839d7994e785f31
RUNTIME_DIR=/opt/mdmesh-runtime
NODE_VER=24.21.0
JDK17_VER=17.0.21.1+2
case "$(uname -m)" in
  x86_64)  NODE_ARCH=x64   NODE_SHA=6e1db87ef58b8819e5d5402eff1536491b18edd8eb7bee5ef7897876e88dc5ff
           JDK17_ARCH=x64     JDK17_SHA=0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4 ;;
  aarch64) NODE_ARCH=arm64 NODE_SHA=724282c3b43aec998aa9527380465b45d229e021b58035f5f4f63095eabfe5d5
           JDK17_ARCH=aarch64 JDK17_SHA=1d808f4b558e9de63d8ba3ead21ffc8b9de204894eff3c19d52c1480aa17cc58 ;;
  *)       NODE_ARCH="" JDK17_ARCH="" ;;
esac
# Tomcat lifecycle helpers. CATALINA_PID lets `catalina.sh stop -force` actually kill a JVM that ignores
# the shutdown command (the server keeps scheduler threads alive after context stop), and the pgrep
# fallback covers instances started by older versions of this script without a PID file.
export CATALINA_PID="$CATALINA/tomcat.pid"
SVC_USER=mdmesh            # unprivileged account Tomcat runs as (mirrors the Docker image)
SVC_UNIT=mdmesh-server     # systemd unit that owns Tomcat
SUP_UNIT=mdmesh-supervisor # systemd unit that owns the updater supervisor (also runs as $SVC_USER)
# Root writes into $CATALINA and $BASE_DIR, which this script chowns to $SVC_USER (on this run and on every earlier one),
# so a link planted there must never be followed. guard_under ROOT REL refuses (fails the install) when ROOT or any
# component of ROOT/REL is a symbolic link. write_under ROOT REL CMD... guards REL, runs CMD with its stdout going to a
# fresh mode-600 file (mktemp) in REL's directory, and renames that over REL in one step (mv -fT never follows a link or
# descends into a directory there). The temp file is named .NAME.mdmesh-tmp.XXXXXX, and the ones a killed run left
# behind (ROOT.xml's hold its secrets) are removed first, by that pattern only: a plain NAME.?????? glob would also
# delete an admin's NAME.backup. (Earlier versions used NAME.XXXXXX; such leftovers are left alone.) tc_guard/tc_write REL and base_guard/base_write REL are these for $CATALINA and $BASE_DIR. Before these run,
# Tomcat and the supervisor (both run as $SVC_USER) are stopped, every other $SVC_USER process is killed (kill_svc_user),
# and the install stops if the account has a crontab or at jobs that could start a new one (refuse_svc_user_jobs); the
# two units are started again after the last write. That leaves only a process that some other root service starts as
# $SVC_USER in between, which none does unless an admin set one up. So these guards stay, and root reads the files in
# these trees as $SVC_USER (svc_cat) rather than trusting that nothing can race it.
guard_under() {
  local root="$1" p="$1" part
  local -a parts
  IFS=/ read -r -a parts <<< "$2"
  if [ -L "$p" ]; then _fail "Refusing to write under $root: it is a symbolic link. Remove it and re-run."; fi
  for part in "${parts[@]}"; do
    p="$p/$part"
    if [ -L "$p" ]; then _fail "Refusing to write $root/$2: $p is a symbolic link (the service user owns this tree). Remove it and re-run."; fi
  done
}
write_under() {
  local root="$1" rel="$2" dir name tmp
  shift 2
  guard_under "$root" "$rel"
  dir=$(dirname "$root/$rel") name=$(basename "$rel")
  mkdir -p "$dir"
  rm -f "$dir/.$name".mdmesh-tmp.??????
  tmp=$(mktemp "$dir/.$name.mdmesh-tmp.XXXXXX")
  if "$@" > "$tmp" && chmod 600 "$tmp" && mv -fT "$tmp" "$root/$rel"; then return 0; fi
  rm -f "$tmp"
  _fail "Could not write $root/$rel"
}
tc_guard()   { guard_under "$CATALINA" "$1"; }
tc_write()   { local rel="$1"; shift; write_under "$CATALINA" "$rel" "$@"; }
base_guard() { guard_under "$BASE_DIR" "$1"; }
base_write() { local rel="$1"; shift; write_under "$BASE_DIR" "$rel" "$@"; }
# An install without the installed-version record (from before it): write down the release it runs, as read above
# (supervisor.env's CURRENT_VERSION, or empty when not known), now, before the first change. This run rewrites
# supervisor.env before it ends, so if it then failed, the next run would otherwise read the new release as the one it
# updates from.
if [ "$HAS_INSTALL" = 1 ] && [ ! -e "$SUP_ENV_DIR/installed-version" ] && [ ! -L "$SUP_ENV_DIR/installed-version" ]; then
  write_under "$SUP_ENV_DIR" installed-version printf '%s\n' "$INSTALLED_VERSION"
fi
have_systemd() { command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; }
# unit_installed NAME: NAME.service is installed. Not `systemctl list-unit-files | grep -q`: grep exits at the first
# match, systemctl then gets SIGPIPE writing its footer, and under pipefail the pipeline fails, so the unit reads as absent.
unit_installed() { have_systemd && [ -n "$(systemctl list-unit-files --no-legend "$1.service" 2>/dev/null)" ]; }
# Stops the supervisor unit if it exists (older installs ran it as root; either way it must not run during root writes).
# A unit that does not run as $SVC_USER is also disabled, before the first root write: the deploy step's chown -R hands
# its code to $SVC_USER, and if this run stopped before the unit is rewritten, the next boot would run that code as root.
# The supervisor step re-enables the rewritten unit; one that already runs as $SVC_USER is left enabled.
stop_supervisor() {
  if unit_installed "$SUP_UNIT"; then
    systemctl stop "$SUP_UNIT" >/dev/null 2>&1 || true
    if [ "$(systemctl show -p User --value "$SUP_UNIT" 2>/dev/null)" != "$SVC_USER" ]; then
      systemctl disable "$SUP_UNIT" >> "$LOGFILE" 2>&1 || _fail "Could not disable the old ${SUP_UNIT} unit (it runs as root)"
    fi
  fi
}
# svc_user_pids: the pids of $SVC_USER's processes, one per line, leaving out container processes that merely run as the
# same numeric uid (postgres, redis and our own server image run as uid 999, which useradd --system often hands out;
# `pkill -u` would kill them too). Those are in another PID namespace but still in the host's user namespace, which only
# a privileged container runtime sets up. A process the account starts is either in the host's PID namespace or, to get
# a PID namespace of its own without privileges, in a new user namespace too, so it is always listed. (That is why this
# is not `pgrep --ns 1 --nslist pid`: it would miss such a process.) uninstall-native.sh has the same function.
svc_user_pids() {
  local host_pid host_user p
  host_pid=$(readlink /proc/1/ns/pid) host_user=$(readlink /proc/1/ns/user)
  for p in $(pgrep -u "$SVC_USER" || true); do
    [ "$(readlink "/proc/$p/ns/pid")" != "$host_pid" ] && [ "$(readlink "/proc/$p/ns/user")" = "$host_user" ] && continue
    echo "$p"
  done
}
# Kills every process still running as $SVC_USER (svc_user_pids) and waits until none is left. Stopping the two units
# does not end a process the account started some other way (a cron or at job, or anything on a host without systemd),
# and one could race the root writes below. Before the account exists (a fresh install) there is nothing to kill.
kill_svc_user() {
  id -u "$SVC_USER" >/dev/null 2>&1 || return 0
  local _ pids
  for _ in $(seq 1 50); do
    pids=$(svc_user_pids)
    [ -n "$pids" ] || return 0
    # shellcheck disable=SC2086  # one pid per word
    kill -KILL $pids 2>/dev/null || true
    sleep 0.2
  done
  _fail "Could not stop every $SVC_USER process (still running: $(svc_user_pids | tr '\n' ' ')). Stop them and re-run."
}
# Stops the install if $SVC_USER has a crontab or pending at jobs: cron or atd could start one as $SVC_USER at any moment,
# racing the root writes, and kill_svc_user cannot stop a process that does not exist yet. The account is a system
# account this script created, and it never legitimately has either. Called twice: first before anything is changed
# (right after the port preflight), so the usual refusal leaves the running install untouched; then again after
# kill_svc_user (argument "stopped"), because a process of the account could have added a job in between, and after the
# kill none is left to add another before the writes. That second refusal comes after Tomcat and the supervisor were
# stopped, so it says so and that only a re-run restores them. Comment-only crontab lines run nothing and are ignored. The jobs are
# not printed: the account wrote them, and they are not for root's terminal.
refuse_svc_user_jobs() {
  id -u "$SVC_USER" >/dev/null 2>&1 || return 0
  local cron=0 at=0
  if command -v crontab >/dev/null 2>&1; then
    cron=$(crontab -l -u "$SVC_USER" 2>/dev/null | grep -cvE '^[[:space:]]*(#|$)' || true)
  fi
  if command -v atq >/dev/null 2>&1; then
    at=$(atq 2>/dev/null | awk -v u="$SVC_USER" '$NF == u' | grep -c . || true)
  fi
  { [ "${cron:-0}" -gt 0 ] || [ "${at:-0}" -gt 0 ]; } || return 0
  printf '\n  %s✗ the %s account has scheduled jobs%s: cron or at would run them as %s while this installer writes to\n' "$c_red" "$SVC_USER" "$c_reset" "$SVC_USER"
  printf '    its files. It is a system account this installer created, and it never has jobs of its own.\n'
  [ "${cron:-0}" -gt 0 ] && printf '    • a crontab with %s job line(s). Inspect: crontab -l -u %s   Remove: crontab -r -u %s\n' "$cron" "$SVC_USER" "$SVC_USER"
  [ "${at:-0}" -gt 0 ] && printf '    • %s at job(s). Inspect: atq, then at -c <id>   Remove: atrm <id>\n' "$at"
  printf '  Find out how they got there (it can mean the server was compromised), remove them, then re-run.\n'
  if [ "${1:-}" = stopped ]; then
    printf '  %sThe server and the updater supervisor are stopped now%s: this run stopped them before it found the jobs.\n' "$c_yel" "$c_reset"
    printf '    Remove the jobs and re-run this installer: that finishes the upgrade and starts both.\n'
    if [ "$DB_PASSWORD_KEPT" = 1 ]; then
      printf '    Until then, starting %s by hand runs the old release' "$SVC_UNIT"
    else
      printf '    Do not start %s by hand: the database role already has a new password the old server config lacks' "$SVC_UNIT"
    fi
    printf '.\n    Do not start the updater by hand: a unit from before v0.4 runs as root code that %s can change.\n' "$SVC_USER"
  fi
  exit 1
}
# svc_cat FILE: FILE's contents, read as $SVC_USER. For files in the trees that account owns: root would follow a link
# planted there and read any root-only file. Before the account exists (a fresh install, or an upgrade from a version
# whose Tomcat ran as root) nothing unprivileged owns those trees, so root reads them.
# It reads a REGULAR file only ([ -f ] rejects a FIFO, which cat would block on forever, and a symlink to a device such
# as /dev/zero, which would read without end) and at most 64 KiB (these config files are far smaller). Fails (empty, rc 1)
# when the path is missing or not a regular file, which callers already treat as "cannot read".
svc_cat() {
  if id -u "$SVC_USER" >/dev/null 2>&1; then
    # shellcheck disable=SC2016  # $1 is the inner sh's positional (the path), not a variable to expand here
    as_svc_user sh -c '[ -f "$1" ] && head -c 65536 -- "$1"' _ "$1"
  else
    [ -f "$1" ] && head -c 65536 -- "$1"
  fi
}
# as_svc_user (Tomcat's scripts as $SVC_USER), as_postgres and as_mdmesh_role (database clients) are in lib/runas.sh.
port_holder() {
  if command -v ss >/dev/null 2>&1; then ss -ltnp 2>/dev/null | awk -v p=":$HTTP_PORT$" '$4 ~ p {print; exit}'
  elif command -v lsof >/dev/null 2>&1; then lsof -iTCP:"$HTTP_PORT" -sTCP:LISTEN -nP 2>/dev/null | awk 'NR==2{print; exit}'; fi
}
# Classifies whatever listens on $HTTP_PORT: "free", "unit" (our own systemd unit), "legacy" (a Tomcat started
# from $CATALINA by an older version of this script, before the unit existed) or "foreign" (anything else —
# typically a leftover hmdm Tomcat or another web server). Only the first three may be stopped by us.
port_owner() {
  local holder hpid
  holder=$(port_holder); [ -n "$holder" ] || { echo free; return; }
  hpid=$(printf '%s' "$holder" | grep -oE 'pid=[0-9]+' | head -n 1 | cut -d= -f2)
  if have_systemd && [ -n "$hpid" ] && [ "$(systemctl show -p MainPID --value "$SVC_UNIT" 2>/dev/null)" = "$hpid" ]; then
    echo unit
  elif [ -n "$hpid" ] && tr '\0' ' ' < "/proc/${hpid}/cmdline" 2>/dev/null | grep -q "catalina.base=${CATALINA}"; then
    echo legacy
  else
    echo foreign
  fi
}
refuse_foreign_port() {
  printf '  %s✗ port %s is already in use%s by another server:\n' "$c_red" "$HTTP_PORT" "$c_reset"
  printf '    %s%s%s\n' "$c_dim" "$(port_holder)" "$c_reset"
  printf '  Not an MDMesh Tomcat, so this installer will not stop it. Stop it yourself, or pick another port\n'
  printf '  (HTTP_PORT=9090), then re-run.  %s(fuser -k %s/tcp kills whatever holds the port)%s\n' "$c_dim" "$HTTP_PORT" "$c_reset"
  exit 1
}
stop_tomcat() {
  # Preferred: the systemd unit (cgroup-tracked, kills stragglers itself), and then catalina.sh is not run at all. The
  # catalina.sh / pgrep paths below only matter without a unit (no systemd, or a Tomcat an older version of this script
  # started). catalina.sh runs as $SVC_USER (as_svc_user), never as root; before that account exists (an install from
  # before v0.2.9, whose Tomcat ran as root) the signals below stop Tomcat on their own.
  local unit=0 p i
  if unit_installed "$SVC_UNIT"; then
    unit=1; systemctl stop "$SVC_UNIT" >/dev/null 2>&1 || true
  fi
  [ -x "$CATALINA/bin/catalina.sh" ] || return 0
  if [ "$unit" = 0 ] && id -u "$SVC_USER" >/dev/null 2>&1; then
    as_svc_user "$CATALINA/bin/catalina.sh" stop 30 -force >/dev/null 2>&1 || true
  fi
  for p in $(pgrep -f "^[^ ]*/java .*catalina.base=$CATALINA" || true); do kill "$p" 2>/dev/null || true; done
  for i in $(seq 1 30); do pgrep -f "^[^ ]*/java .*catalina.base=$CATALINA" >/dev/null || break; sleep 1; done
  for p in $(pgrep -f "^[^ ]*/java .*catalina.base=$CATALINA" || true); do kill -9 "$p" 2>/dev/null || true; done
  for i in $(seq 1 15); do [ -z "$(port_holder)" ] && break; sleep 1; done
  rm -f "$CATALINA_PID"
}
# readable_after_heal ROOT REL: ROOT/REL is a regular file and no component of the path is a symbolic link, so when
# $SVC_USER cannot read it the cause is ownership or modes that heal_trees (below) repairs: a run interrupted between
# root's first write into these trees and the chown -R that hands them over leaves root-owned, mode 600 files there
# (server.xml, ROOT.xml). Root only stats the path here; it never opens it. A link anywhere on the path, or anything but a
# regular file, is not "readable after the heal", and the caller stops as before.
readable_after_heal() {
  local p="$1" part
  local -a parts
  id -u "$SVC_USER" >/dev/null 2>&1 || return 1
  [ -L "$p" ] && return 1
  IFS=/ read -r -a parts <<< "$2"
  for part in "${parts[@]}"; do p="$p/$part"; [ -L "$p" ] && return 1; done
  [ -f "$p" ]
}
# heal_trees: hands $CATALINA and $BASE_DIR to $SVC_USER, exactly as the chown -R at the end of the deploy step does, but
# before root's first write there. It repairs what a run interrupted in between (kill -9, a dropped session, a full disk)
# left root-owned: without it every later run stopped at reading server.xml or ROOT.xml as $SVC_USER and the server stayed
# down. It runs under the same conditions as that chown: no $SVC_USER process is left (stop_tomcat, stop_supervisor,
# kill_svc_user, then refuse_svc_user_jobs stopped), chown -R follows no links, and it relies on fs.protected_hardlinks=1
# (the default) like that chown. It hands over nothing the end of this run would not. Before the account exists (a fresh
# install, or an install from before v0.2.9 whose Tomcat ran as root) there is nothing to hand over.
heal_trees() {
  local d
  id -u "$SVC_USER" >/dev/null 2>&1 || return 0
  for d in "$CATALINA" "$BASE_DIR"; do
    if [ -d "$d" ] && [ ! -L "$d" ]; then
      chown -R "$SVC_USER:$SVC_USER" "$d" || _fail "Could not hand $d back to $SVC_USER"
    fi
  done
}

# Upgrades re-run this script. hash.secret signs enrollment/sync requests and download URLs, so rotating
# it would silently break every already-enrolled device; reuse the value from the existing ROOT.xml.
# The database password is kept too (adopt_db_password, below).
_old_root="$CATALINA/conf/Catalina/localhost/ROOT.xml"
# It is read as $SVC_USER (svc_cat), whose tree $CATALINA is. If that account cannot read it because it is root-owned (a
# run interrupted before it handed the tree over; see readable_after_heal), it is read again after heal_trees, before
# ROOT.xml is rewritten. Otherwise (a link, anything but a regular file) stop: carrying on would silently rotate the
# secrets enrolled devices depend on.
_old_xml=; _old_root_deferred=0
_old_root_unreadable="Could not read $_old_root as $SVC_USER. It holds hash.secret, which enrolled devices depend on: if it is a symbolic link, remove it; if root owns it, chown it to $SVC_USER. Then re-run."
if [ -f "$_old_root" ] && ! _old_xml=$(svc_cat "$_old_root" 2>>"$LOGFILE"); then
  if readable_after_heal "$CATALINA" conf/Catalina/localhost/ROOT.xml; then
    _old_root_deferred=1
    info "The existing ROOT.xml is root-owned (an earlier run was interrupted): it is read once this run has handed the tree back"
  else
    _fail "$_old_root_unreadable"
  fi
fi
# Value of <Parameter name="$1" value="…"/> in the existing ROOT.xml; empty when there is none.
old_root_param() { printf '%s\n' "$_old_xml" | sed -n "s/.*name=\"$1\"[[:space:]]*value=\"\([^\"]*\)\".*/\1/p" | head -n 1; }

# Public base URL. BASE_URL=https://mdm.example.com sets it; a fresh install with -y requires it. Otherwise a re-run keeps
# the one the install already has (base.url in ROOT.xml): -y uses it, an interactive run offers it as the default. Erase
# (REPLACE_DATA=yes) keeps it too: it is this host's public address, not data in the database, and the devices that will
# enroll again are given the same address. The value from ROOT.xml is checked (mdm_check_current_base_url) before it is
# used, since $SVC_USER can write that file; one that fails stops -y, and an interactive run asks for another. An address given
# now, in advance or typed, gets that same check when it is the current one, and the full rule otherwise. When ROOT.xml can
# only be read after heal_trees (see above), -y (or Enter at the prompt) reads it there instead.
BASE_URL="${BASE_URL:-}"; _url_deferred=0; _url_checked=0
_url_docs="Enrolled devices keep the address they have: before you set another, read docs/UPGRADING.md (Unreleased or v0.7.0, the installers check BASE_URL's host)."
if [ -z "$BASE_URL" ]; then
  _cur_url=$(old_root_param base.url)
  if [ -n "$_cur_url" ] && ! mdm_check_current_base_url _cur_url; then
    printf '  That is the base URL in the existing ROOT.xml, and it can'\''t be used. %s\n' "$_url_docs"; _cur_url=
    [ "$ASSUME_YES" != 1 ] || exit 1
  fi
  if [ -n "$_cur_url" ]; then
    [ "$ASSUME_YES" = 1 ] || { mdm_ask base-url; read -rp "  Public base URL [${_cur_url}]: " BASE_URL; }   # answer: base-url
    if [ -z "$BASE_URL" ]; then BASE_URL=$_cur_url; _url_checked=1; info "Keeping the base URL ${BASE_URL} (from ROOT.xml; set BASE_URL to change it)"; fi
  elif [ "$_old_root_deferred" = 1 ]; then
    [ "$ASSUME_YES" = 1 ] || { mdm_ask base-url; read -rp "  Public base URL [keep the current one]: " BASE_URL; }   # answer: base-url
    [ -n "$BASE_URL" ] || { _url_deferred=1; _url_checked=1; info "Keeping the base URL in ROOT.xml (read once this run has handed the tree back)"; }
  else
    [ "$ASSUME_YES" = 1 ] && { echo "  BASE_URL must be set when running with -y or from --update, which ask nothing (e.g. BASE_URL=https://mdm.example.com)."; exit 1; }
    mdm_ask base-url
    read -rp "  Public base URL (e.g. https://mdm.example.com): " BASE_URL   # answer: base-url
  fi
fi
# Is the address given now the install's current one? Compared in any case, with a trailing / or none.
_new_url=${BASE_URL%/}; _root_url=$(old_root_param base.url); _root_url=${_root_url%/}; _url_same=0
[ "${_new_url,,}" != "${_root_url,,}" ] || _url_same=1
# url_deferred_hint: for an address refused as new while ROOT.xml can't be read yet, so it may be the current one.
url_deferred_hint() {
  [ "$_old_root_deferred" = 1 ] || return 0
  printf '    If it is this install'\''s current address, leave BASE_URL out (or press Enter at the question):\n'
  printf '    the run keeps the one in ROOT.xml.\n'
}
# install/lib/url.sh: http(s)://host[:port][/path]; lower-cases the scheme. The kept one was checked above, or is below.
if [ "$_url_checked" = 1 ]; then :
elif [ "$_url_same" = 1 ]; then mdm_check_current_base_url BASE_URL || exit 1
else mdm_check_base_url BASE_URL || { url_deferred_hint; exit 1; }; fi
# A new http:// base URL stops here (http_refused); the install's current one (a re-run, an update) is kept as it is.
if http_refused "$BASE_URL" && [ "$_url_same" = 0 ]; then
  printf '  %s✗ %s is plain http://.%s Android 9 and later phones can'\''t enroll against an http:// address,\n' "$c_red" "$BASE_URL" "$c_reset"
  printf '    and the address can'\''t change once devices have enrolled. Use https:// (your TLS proxy in front of MDMesh).\n'
  printf '    For a lab or test install, allow http:// with MDMESH_ALLOW_HTTP=1, as in\n'
  printf '      sudo MDMESH_ALLOW_HTTP=1 BASE_URL=%s ./setup.sh --native\n' "$BASE_URL"
  url_deferred_hint
  exit 1
fi
# AGENT_ADDRESSES, or the list kept in ROOT.xml when it is unset (install/lib/url.sh): most bad values stop here, before
# the running server stops.
mdm_check_agent_addresses "${AGENT_ADDRESSES-$(old_root_param agent.addresses)}" "$BASE_URL" || exit 1

# HTTP port Tomcat listens on. HTTP_PORT=9090 sets it. Otherwise a re-run keeps the port the install already serves on (the
# HTTP/1.1 connector in its server.xml, read as $SVC_USER), and a fresh install takes 8080: -y takes that default, an
# interactive run asks with it as the default. If that server.xml exists but $SVC_USER cannot read it yet (root-owned by
# an interrupted run; see readable_after_heal), the port is read once heal_trees has run, and the early port check below
# is skipped: our own server is down in that state anyway, and the check before Tomcat starts still runs.
connector_port() { sed -nE 's#.*<Connector port="([0-9]+)" protocol="HTTP/1\.1".*#\1#p' | head -n 1; }
check_port() {
  case "$HTTP_PORT" in ''|*[!0-9]*) echo "  Port must be a number."; exit 1 ;; esac
  { [ "$HTTP_PORT" -ge 1 ] && [ "$HTTP_PORT" -le 65535 ]; } || { echo "  Port must be 1-65535."; exit 1; }
}
_cur_port=""; _port_deferred=0
if [ -e "$CATALINA/conf/server.xml" ] || [ -L "$CATALINA/conf/server.xml" ]; then
  if _sx=$(svc_cat "$CATALINA/conf/server.xml" 2>>"$LOGFILE"); then _cur_port=$(printf '%s\n' "$_sx" | connector_port)
  elif readable_after_heal "$CATALINA" conf/server.xml; then _port_deferred=1; fi
fi
_port_hint=${_cur_port:-8080}; [ "$_port_deferred" = 0 ] || _port_hint="keep the current port"
HTTP_PORT="${HTTP_PORT:-}"
if [ -z "$HTTP_PORT" ] && [ "$ASSUME_YES" != 1 ] && ! mdm_answered http-port; then
  read -rp "  HTTP port [${_port_hint}]: " HTTP_PORT   # answer: http-port
fi
if [ -n "$HTTP_PORT" ]; then _port_deferred=0
elif [ "$_port_deferred" = 0 ]; then HTTP_PORT=${_cur_port:-8080}; fi
[ "$_port_deferred" = 1 ] || check_port

# Fail fast on a port conflict, before packages are installed, the build runs or the running server is
# stopped — losing the bind later would leave our Tomcat dead while the other server answers with 404s.
if [ "$_port_deferred" = 0 ] && [ "$(port_owner)" = foreign ]; then refuse_foreign_port; fi
# Likewise refuse on scheduled jobs of the service account now, while the running install is untouched (it is checked
# again after the stop below, which closes the gap; see refuse_svc_user_jobs).
refuse_svc_user_jobs

# xml_attr RAW: RAW escaped for an XML attribute value (an SMTP password with & or " must not break ROOT.xml).
xml_attr() { printf '%s' "$1" | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g' -e "s/'/\&apos;/g"; }
# root_param ENV_VAR PARAM DEFAULT: the XML-ready value for <Parameter name="PARAM">. The env var when it is set (even to
# "", which is how a value is cleared), else the value in the existing ROOT.xml as it stands (already escaped), else
# DEFAULT. Settings made on an earlier run therefore survive re-runs and upgrades.
root_param() {
  if [ -n "${!1+x}" ]; then xml_attr "${!1}"
  elif grep -q "name=\"$2\"" <<< "$_old_xml"; then old_root_param "$2"
  else xml_attr "$3"; fi
}
# jwt.secretkey signs REST API clients' JWTs (/rest/public/jwt/login), so it is kept the same way: those tokens then
# survive restarts and upgrades, and an install from before it existed gets the key generated above. JJWT 0.9.1
# base64-decodes the key and silently drops characters outside the base64 alphabet and a trailing partial 4-character
# group, so only hex, a multiple of 4 characters and at least 128 long (what we generate) is reused; anything else
# (a hand edit) is replaced. Whitespace is not part of the key (the XML parser turns a tab or newline in the value into
# a space, which the JWT library drops), so a hand edit that added some is not a reason to rotate it. docker/entrypoint.sh
# applies the same rules to JWT_SECRET and its key file.
jwt_key_ok() { case "$1" in ''|*[!0-9a-fA-F]*) return 1 ;; esac; [ "${#1}" -ge 128 ] && [ $(( ${#1} % 4 )) -eq 0 ]; }
# adopt_old_secrets: keep hash.secret and jwt.secretkey from the existing ROOT.xml (_old_xml).
adopt_old_secrets() {
  _old_secret=$(old_root_param hash.secret)
  if [ -n "$_old_secret" ]; then HASH_SECRET="$_old_secret"; info "Reusing hash.secret from the existing install (enrolled devices keep working)"; fi
  _old_jwt=$(old_root_param jwt.secretkey | tr -d '[:space:]')
  if jwt_key_ok "$_old_jwt"; then JWT_SECRET="$_old_jwt"; info "Reusing jwt.secretkey from the existing install (API clients stay signed in)"
  elif [ -n "$_old_jwt" ]; then info "Replacing the existing jwt.secretkey: it is not hex, a multiple of 4 and at least 128 characters (the JWT library would drop characters)"; fi
}
# adopt_db_password: keep JDBC.password from the existing ROOT.xml (_old_xml) when it is letters and digits (every
# installer release wrote 48 hex characters). The Database step then sets the role to the password the running server
# already uses, which it doesn't notice, so a run that stops or is killed before the deploy leaves that server able to
# open new connections. Any other value (a hand-set one) is replaced, as before. Only before the Database step: on the
# deferred read below, the role already has this run's fresh password, which ROOT.xml must then get. DB_PASSWORD_KEPT
# is 1 when it was kept.
DB_PASSWORD_KEPT=0
adopt_db_password() {
  local pw
  pw=$(old_root_param JDBC.password)
  case "$pw" in
    '') ;;
    *[!${_MDM_ALNUM}]*) info "The database password in the existing ROOT.xml is not letters and digits only: this run sets a new one" ;;
    *) DB_PASSWORD=$pw; DB_PASSWORD_KEPT=1; info "Reusing the database password from the existing install (the running server keeps working)" ;;
  esac
  return 0
}
[ "$_old_root_deferred" = 1 ] || { adopt_old_secrets; adopt_db_password; }

step "Installing dependencies"
# HERMETIC BUILD: pin JDK 17 and never fall back to the host default JDK. JDK 17 is the one supported server
# JDK (CI, the Docker build + tomcat:9.0-jdk17 runtime, and this Tomcat all use it), so a host whose default is
# 21/25/… still builds and runs exactly what CI tested. (JDK 23+ would also need annotation processing enabled
# explicitly for Lombok.)
select_jdk17() {
  local c
  for c in "${JAVA17_HOME:-}" \
           /usr/lib/jvm/java-17-openjdk* /usr/lib/jvm/*temurin-17* /usr/lib/jvm/*zulu*17* \
           /usr/lib/jvm/*corretto*17* /usr/lib/jvm/*-17-* /usr/lib/jvm/*17* /opt/*jdk-17* /opt/*jdk17* "$RUNTIME_DIR/jdk-$JDK17_VER"; do
    [ -n "$c" ] && [ -x "$c/bin/javac" ] || continue
    case "$("$c/bin/javac" -version 2>&1)" in *' 17.'*) printf '%s' "$c"; return 0 ;; esac
  done
  return 1
}
# The console is built (and the supervisor run) on one Node line, NODE_VER's major: a host Node on that line is used,
# anything else (none, the distros' 18, a newer line) gets the pinned download. The host's own Node is never replaced.
# The supervisor runs it as $SVC_USER, so a Node only root can run (nvm under /root) does not count either. On a fresh
# host that account does not exist yet, and nobody stands in for it.
host_node_ok() {
  local u="$SVC_USER"
  command -v node >/dev/null && command -v npm >/dev/null || return 1
  case "$(node -v 2>/dev/null)" in "v${NODE_VER%%.*}."*) ;; *) return 1 ;; esac
  id -u "$u" >/dev/null 2>&1 || u=nobody
  ( cd / && setpriv --reuid="$u" --regid="$(id -g "$u")" --init-groups "$(command -v node)" -e '' ) >/dev/null 2>&1
}
# fetch_runtime NAME URL SHA: download URL, check it against the SHA-256 (or 128-digit SHA-512) pinned above (never one
# fetched alongside it), and unpack it as $RUNTIME_DIR/NAME. It is unpacked beside its final place and renamed into it,
# so NAME exists only once the check passed, and a re-run reuses it.
fetch_runtime() {
  local name="$1" url="$2" sha="$3" t got sum=sha256sum
  [ "${#sha}" != 128 ] || sum=sha512sum
  [ -d "$RUNTIME_DIR/$name" ] && { info "$name already in $RUNTIME_DIR"; return 0; }
  [ -n "$sha" ] || _fail "No pinned Node/JDK download for $(uname -m): install Node ${NODE_VER%%.*} / JDK 17 yourself and re-run."
  [ ! -L "$RUNTIME_DIR" ] || _fail "Refusing to use $RUNTIME_DIR: it is a symbolic link. Remove it and re-run."
  { mkdir -p "$RUNTIME_DIR" && chmod 755 "$RUNTIME_DIR" && rm -rf "$RUNTIME_DIR"/.fetch.??????; } \
    || _fail "Could not prepare $RUNTIME_DIR"   # the rm: what a killed run left behind
  t=$(mktemp -d "$RUNTIME_DIR/.fetch.XXXXXX") || _fail "Could not create a temporary directory in $RUNTIME_DIR"
  run "Downloading $name" curl -fsSL --retry 3 "$url" -o "$t/rt.tar.gz"
  got=$("$sum" "$t/rt.tar.gz" | awk '{print $1}') || _fail "Could not checksum the $name download"
  if [ "$got" != "$sha" ]; then
    rm -rf "$t"; _fail "The $name download does not match its pinned checksum"
  fi
  mkdir "$t/rt" || _fail "Could not create $t/rt"
  run "Unpacking $name" tar -xzf "$t/rt.tar.gz" -C "$t/rt" --strip-components=1 --no-same-owner
  chmod -R a+rX,go-w "$t/rt" || _fail "Could not set permissions on $name"   # umask 077 above; $SVC_USER runs these too
  mv -T "$t/rt" "$RUNTIME_DIR/$name" || _fail "Could not move $name into $RUNTIME_DIR"
  rm -rf "$t"
  ok "$name installed in $RUNTIME_DIR (checksum verified)"
}
# Install only what is missing. Asking apt for packages the host already provides another way (Node
# from nodesource, a JDK under /opt, Postgres from PGDG) is how "held broken packages" conflicts happen
# on otherwise healthy boxes. Node, and JDK 17 where the distro packages none (Debian 13), come from fetch_runtime.
PKGS=()
command -v psql    >/dev/null && command -v pg_ctlcluster >/dev/null || PKGS+=(postgresql)
command -v mvn     >/dev/null || PKGS+=(maven)
command -v curl    >/dev/null || PKGS+=(curl)
command -v python3 >/dev/null || PKGS+=(python3)
command -v aapt    >/dev/null || PKGS+=(aapt)
# The apt steps below run under `run`, whose output goes to the log (or the spinner line): mdm_apt's lines saying it
# waits for another apt run's lock go to fd 3, the terminal, instead.
mdm_apt_say() { if [ "$TTY" = 1 ]; then printf '\r\033[K' >&3; fi; info "$1" >&3; printf '%s\n' "$1" >> "$LOGFILE"; }
APT_UPDATED=0
# apt_refresh: apt-get update. Tolerates an unrelated broken third-party APT source (e.g. a Docker repo on a codename
# Docker doesn't publish for → "does not have a Release file") — the native install only needs base Debian packages —
# but not another apt run still holding apt's lock at the end of the wait.
apt_refresh() {
  local rc=0
  mdm_apt update -y || rc=$?
  [ "$rc" != "$MDM_APT_LOCKED" ] || return "$rc"
  [ "$rc" = 0 ] || echo '(some apt sources failed to refresh — continuing)'
}
apt_update() {
  [ "$APT_UPDATED" = 1 ] && return 0
  run "Refreshing package lists" apt_refresh
  APT_UPDATED=1
}
FETCH_JDK17=0
if ! select_jdk17 >/dev/null; then
  apt_update
  # A case, not `| grep -q`: grep's early exit would SIGPIPE apt-cache and fail the pipeline under pipefail. LC_ALL=C:
  # apt translates "Candidate:".
  case "$(LC_ALL=C apt-cache policy openjdk-17-jdk 2>/dev/null)" in *'Candidate: '[0-9]*) PKGS+=(openjdk-17-jdk) ;; *) FETCH_JDK17=1 ;; esac
fi
if [ ${#PKGS[@]} -eq 0 ]; then
  ok "all packaged dependencies already present — nothing to install"
else
  apt_update
  run "$(IFS=,; echo "${PKGS[*]}" | sed 's/,/, /g')" mdm_apt install -y "${PKGS[@]}"
fi
# On an update, a JDK 17 from the distribution's packages gets the upgrade apt has for it (OpenJDK security fixes); the
# server restart below loads it. Only the openjdk-17 packages already installed, never a removal. Not fatal: the update
# goes on with the JDK it has, and each apt call waits at most 2 minutes for another apt run's lock (not 5). apt's and
# dpkg's output is read with LC_ALL=C: apt translates "Installed:" and "Candidate:".
distro_jdk17_upgrade() {
  local jdk pkg pol inst cand MDM_APT_LOCK_WAIT=120
  local -a pkgs
  jdk=$(select_jdk17) || return 0
  pkg=$(LC_ALL=C dpkg-query -S "$jdk/bin/javac" 2>/dev/null | sed -n '1s/^\(openjdk-17-[a-z0-9-]*\)[:,].*/\1/p') || true
  [ -n "$pkg" ] || return 0
  info "checking for a newer JDK 17 package ($pkg)"
  if [ "$APT_UPDATED" != 1 ]; then
    printf '\n=== Refreshing package lists (JDK 17 updates) ===\n' >> "$LOGFILE"
    apt_refresh >> "$LOGFILE" 2>&1 || { info "could not refresh the package lists: the JDK 17 packages are not updated"; return 0; }
    APT_UPDATED=1
  fi
  pol=$(LC_ALL=C apt-cache policy "$pkg" 2>/dev/null) || return 0
  inst=$(sed -n 's/^ *Installed: //p' <<< "$pol"); cand=$(sed -n 's/^ *Candidate: //p' <<< "$pol")
  case "$cand" in ''|'(none)') return 0 ;; esac
  dpkg --compare-versions "$cand" gt "$inst" || return 0
  # shellcheck disable=SC2016  # a dpkg-query format, not shell
  mapfile -t pkgs < <(LC_ALL=C dpkg-query -W -f='${db:Status-Abbrev} ${Package}\n' 'openjdk-17-*' 2>/dev/null | awk '$1 == "ii" { print $2 }')
  [ "${#pkgs[@]}" -gt 0 ] || return 0
  info "updating the JDK 17 packages ($inst → $cand)"
  if mdm_apt install -y --only-upgrade --no-remove "${pkgs[@]}" >> "$LOGFILE" 2>&1; then
    ok "JDK 17 updated: ${pkgs[*]} $inst → $cand"
  else
    printf '  %s!%s Could not update the JDK 17 packages (%s → %s; see %s). Continuing with the installed one\n' \
      "$c_yel" "$c_reset" "$inst" "$cand" "$LOGFILE"
  fi
}
[ "$UPDATING" != 1 ] || distro_jdk17_upgrade
# minisign verifies release-manifest signatures for the updater supervisor. Best-effort: without it
# the supervisor still runs but reports releases as unverified (and never mirrors an APK).
mdm_apt install -y minisign >> "$LOGFILE" 2>&1 || info "minisign unavailable — updater will report releases as unverified"
if host_node_ok; then
  ok "Node $(node -v) from this host"
else
  NODE_NAME="node-v${NODE_VER}-linux-${NODE_ARCH}"
  info "no Node ${NODE_VER%%.*} on this host that $SVC_USER can run (found: $(node -v 2>/dev/null || echo none)): using the pinned Node ${NODE_VER}"
  fetch_runtime "$NODE_NAME" "https://nodejs.org/dist/v${NODE_VER}/${NODE_NAME}.tar.gz" "${NODE_ARCH:+$NODE_SHA}"
  export PATH="$RUNTIME_DIR/$NODE_NAME/bin:$PATH"
fi
if [ "$FETCH_JDK17" = 1 ]; then
  info "the distro packages no JDK 17: using the pinned Temurin ${JDK17_VER}"
  fetch_runtime "jdk-${JDK17_VER}" \
    "https://github.com/adoptium/temurin17-binaries/releases/download/jdk-${JDK17_VER/+/%2B}/OpenJDK17U-jdk_${JDK17_ARCH}_linux_hotspot_${JDK17_VER/+/_}.tar.gz" \
    "${JDK17_ARCH:+$JDK17_SHA}"
fi

step "Selecting the Java 17 toolchain"
JAVA_HOME=$(select_jdk17) || {
  _spin_stop
  echo "  ${c_red}✗ no JDK 17 found${c_reset} — the server is built and run on JDK 17 (the supported server JDK)." >&2
  echo "    Install it (apt-get install -y openjdk-17-jdk) or set JAVA17_HOME to a JDK 17 home, then re-run." >&2
  exit 1
}
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
ok "$(javac -version 2>&1) — $JAVA_HOME"
# CVE-2026-114938 (OpenJDK): the server runs with -XX:-UseBASE64Intrinsics (below), which turns the affected code off,
# but an affected JDK should still be updated.
if [ "$(uname -m)" = x86_64 ] && mdm_jdk17_base64_affected "$(javac -version 2>&1 | sed -n 's/^javac //p')"; then
  printf '  %s!%s This JDK is affected by CVE-2026-114938 (OpenJDK). The server runs with -XX:-UseBASE64Intrinsics as\n' \
    "$c_yel" "$c_reset"
  printf '    a mitigation; updating the JDK to 17.0.21.1 or later is still recommended.\n'
fi
# TOMCAT_VER is fetched now, before this run changes the server or its data (the next step sets up the role), and the
# deploy step lays it over $CATALINA, unless $CATALINA holds a newer Tomcat (sort -V: never a downgrade) or this one with
# every file below. The version is read as Tomcat's version.sh reads it, from lib/catalina.jar, without bin/setenv.sh, as
# $SVC_USER. One it can't read (no account yet, a jar a killed run left root's, no Tomcat) counts as older.
TC_HAVE=$(as_svc_user "$JAVA_HOME/bin/java" -cp "$CATALINA/lib/catalina.jar" org.apache.catalina.util.ServerInfo 2>/dev/null \
  | sed -n 's/^Server number: *\([0-9]*\.[0-9]*\.[0-9]*\).*/\1/p') || TC_HAVE=
TC_STAGED=; tc_lacks=
for _f in bin/catalina.sh conf/server.xml conf/web.xml conf/context.xml lib/catalina.jar; do [ -e "$CATALINA/$_f" ] || tc_lacks=1; done
if { [ "$TC_HAVE" != "$TOMCAT_VER" ] || [ -n "$tc_lacks" ]; } \
   && [ "$(printf '%s\n' "$TC_HAVE" "$TOMCAT_VER" | sort -V | tail -n 1)" = "$TOMCAT_VER" ]; then
  TC_STAGED=$RUNTIME_DIR/apache-tomcat-$TOMCAT_VER
  [ -d "$TC_STAGED" ] || info "Apache Tomcat ${TC_HAVE:+$TC_HAVE → }$TOMCAT_VER, from archive.apache.org. If the download fails, the installer stops here, before the server or its data change"
  fetch_runtime "apache-tomcat-$TOMCAT_VER" \
    "https://archive.apache.org/dist/tomcat/tomcat-9/v$TOMCAT_VER/bin/apache-tomcat-$TOMCAT_VER.tar.gz" "$TOMCAT_SHA"
fi

step "Database"
# Without systemd nothing starts PostgreSQL once apt has installed it, and psql below would fail with only its socket
# error. pg_isready exits 2 when nothing answers; anything else is left to psql, whose error is shown.
_pg_rc=0; as_postgres pg_isready -q || _pg_rc=$?
if [ "$_pg_rc" = 2 ]; then
  if have_systemd; then _pg_start='systemctl start postgresql'
  else
    _pg_cl=$(pg_lsclusters -h 2>/dev/null | awk '$3 == 5432 { print $1, $2; exit }') || _pg_cl=
    _pg_start="pg_ctlcluster ${_pg_cl:-<version> main} start"
  fi
  printf "  %s✗ PostgreSQL isn't running: start it with %s, then re-run.%s\n" "$c_red" "$_pg_start" "$c_reset"
  exit 1
fi
# Idempotent: ALWAYS set the role's password to DB_PASSWORD (on a re-run usually the one ROOT.xml has: adopt_db_password)
# — ALTER if the role already exists from a previous run, else CREATE — so ROOT.xml + seeding always authenticate. An
# ALTER to the password the running server uses changes nothing for it, and re-hashes it under password_encryption.
# The password reaches psql on stdin as a psql variable (:'pw' quotes it as an SQL literal), never on its command line,
# which every local user can read (ps, /proc/<pid>/cmdline). A psql error here can still echo the
# statement (password included) into $LOGFILE, which is owner-only (above).
role_password_sql() { printf '%s\n' "\\set pw $(_mdm_psql_arg "$DB_PASSWORD")" "$1 USER mdmesh WITH PASSWORD :'pw';"; }
{
  if as_postgres psql -X -tAc "SELECT 1 FROM pg_roles WHERE rolname='mdmesh'" | grep -q 1; then
    role_password_sql ALTER | as_postgres psql -X -v ON_ERROR_STOP=1
  else
    role_password_sql CREATE | as_postgres psql -X -v ON_ERROR_STOP=1
  fi
  as_postgres psql -X -tAc "SELECT 1 FROM pg_database WHERE datname='mdmesh'" | grep -q 1 || \
    as_postgres psql -X -c "CREATE DATABASE mdmesh OWNER mdmesh;"
} >> "$LOGFILE" 2>&1
ok "PostgreSQL role + database 'mdmesh' ready"
# The restore command (mdm_restore_hint, docs/OPERATIONS.md) recreates the public schema as the mdmesh role, which
# needs PostgreSQL 15+ (before 15, postgres owns that schema). Warn, don't refuse: the rest of the install works.
_pg_ver=$(as_postgres psql -X -tAc 'SHOW server_version_num' 2>>"$LOGFILE" | tr -dc '0-9') || _pg_ver=
if [ -n "$_pg_ver" ] && [ "$_pg_ver" -lt 150000 ]; then
  printf '  %s!%s PostgreSQL %s is older than 15: restoring a backup with the documented command needs 15 or newer\n' \
    "$c_yel" "$c_reset" "$(( _pg_ver / 10000 ))"
fi

# Data safety: the seed (hmdm_init.en.sql) is FRESH-DB-ONLY — it DELETEs configurations and re-inserts its
# own. So decide now whether to seed. If the DB already holds data (an existing install), default
# to KEEPING it: we only deploy new code + run Liquibase migrations (non-destructive). Replacing is opt-in
# and drops the DB for a clean slate, once it is dumped (after the server stops, below). Override non-interactively
# with REPLACE_DATA=yes|no.
q() { PGPASSWORD="$DB_PASSWORD" psql -h 127.0.0.1 -U mdmesh -d mdmesh -tAc "$1" 2>/dev/null | tr -d '[:space:]'; }
# A function, not `env PGPASSWORD=... psql`: env would carry the password on its command line.
mdmesh_psql() { PGPASSWORD="$DB_PASSWORD" psql -h 127.0.0.1 -U mdmesh -d mdmesh "$@"; }
# shellcheck disable=SC2034  # PSQL is consumed by install/lib/db.sh
PSQL=(mdmesh_psql)
SEED=yes
DB_STATE=$(mdm_db_state)   # fresh | seeded | inconsistent | unavailable (no schema yet on a new box)
# "unavailable" on a box that already HAS the schema means we could not read the settings table, not that
# the install is new. Seeding would DELETE configurations, so stop instead of guessing (a brand-new box has
# no users table yet and falls through to SEED=yes as before).
if [ "$DB_STATE" = unavailable ] && [ "$(q "SELECT to_regclass('public.users')")" = "users" ]; then
  printf '  %s✗ the schema exists but the settings table could not be read — not seeding over an existing install.%s\n' "$c_red" "$c_reset"
  printf '  %sCheck Postgres connectivity / the settings table, then re-run.%s\n' "$c_yel" "$c_reset"; exit 1
fi
if [ "$DB_STATE" = inconsistent ]; then
  printf '  %s✗ the database has devices but no settings row — refusing to seed (it would delete configurations).%s\n' "$c_red" "$c_reset"
  printf '  %sRestore a backup or repair the settings table by hand, then re-run.%s\n' "$c_yel" "$c_reset"; exit 1
fi
if [ "$DB_STATE" = seeded ]; then
  # count(*) is a bigint; keep only a plain integer (else "?") so nothing the mdmesh role owns can put control bytes
  # into the prompt printed to the terminal.
  n_or_q() { case "$1" in ''|*[!0-9]*) printf '?' ;; *) printf '%s' "$1" ;; esac; }
  uc=$(n_or_q "$(q "SELECT count(*) FROM users")"); dc=$(n_or_q "$(q "SELECT count(*) FROM devices")")
  REPLACE_DATA="${REPLACE_DATA:-}"
  if [ -z "$REPLACE_DATA" ]; then
    if [ "$ASSUME_YES" = 1 ] || mdm_answered replace-data; then
      REPLACE_DATA=no   # never destroy data unprompted
    else
      printf '\n  %s%s⚠  Existing MDMesh data found: %s device(s), %s user(s).%s\n' "$c_red" "$c_bold" "$dc" "$uc" "$c_reset"
      printf '  What should the installer do with it?\n'
      printf '    %s[K]eep%s  — deploy new code + run migrations; devices, users and configs untouched %s(default)%s\n' "$c_bold" "$c_reset" "$c_bold" "$c_reset"
      printf '    %s[E]rase%s — drop the database and start from an empty seed. The old data is backed up to %s/backups first.\n' "$c_bold" "$c_reset" "$BASE_DIR"
      printf '  Choice %s[K/e]%s: ' "$c_bold" "$c_reset"
      read -r _r   # answer: replace-data
      case "$_r" in
        e|E|erase|ERASE)
          # Destructive path needs a second, typed confirmation (same convention as `gh repo delete`).
          printf '  %sType ERASE to confirm dropping %s device(s) and %s user(s):%s ' "$c_red" "$dc" "$uc" "$c_reset"
          read -r _c   # answer: replace-data
          if [ "$_c" = "ERASE" ]; then REPLACE_DATA=yes; else info "Not confirmed — keeping existing data."; REPLACE_DATA=no; fi ;;
        *) REPLACE_DATA=no ;;
      esac
    fi
  fi
  if [ "$REPLACE_DATA" = yes ]; then
    info "The database is replaced once it is backed up, after the builds — $dc device(s), $uc user(s) go"
  else
    SEED=no
    ok "Keeping existing data — $dc device(s), $uc user(s) preserved (code + migrations only)"
    # Configuration names must keep the rule this release's migration enforces: checked before the server stops.
    names=$(mdm_config_names_check server/src/main/resources/liquibase/configuration-names-check.sql) || case $? in
      1) printf '  %s✗ %s%s\n' "$c_red" "$names" "$c_reset"
         # Without the kept password, the Database step gave the role a new one the running server lacks.
         if [ "$DB_PASSWORD_KEPT" = 1 ]; then
           printf '  %sThe server was not stopped or changed: rename them on Configurations, then re-run.%s\n' "$c_yel" "$c_reset"
         else
           printf '  %sRename them with SQL (docs/UPGRADING.md), then re-run: the running server may not reach its database.%s\n' "$c_yel" "$c_reset"
         fi
         exit 1 ;;
      *) printf '  %s⚠ Couldn'\''t check configuration names (%s). The server checks them when it starts.%s\n' \
           "$c_yel" "${names:-no answer}" "$c_reset" ;;
    esac
  fi
fi

step "Building the server"
# clean: an upgrade builds in the previous checkout, and classes a release deletes must not stay in target/.
run "Maven package (JDK 17, ~1-2 min)" bash -c \
  'cp server/build.properties.example server/build.properties 2>/dev/null || true; mvn -q -B -DskipTests -pl server -am clean package'

step "Fetching the agent APK from GitHub Releases"
# The agent APK is a release artifact, not a repo file. Pull the latest release's signed APK (+ manifest)
# and host it at /files/agent.apk, and bake its signing checksum + package into the console build so the
# provisioning QR matches the hosted APK. Anonymous once the repo is public; honours GITHUB_TOKEN if set.
# Graceful: if the check fails (no release yet, private, unreachable), the install continues with the agent an earlier
# run verified (the supervisor keeps serving it), or on a first run with the console's debug defaults.
# The APK is trusted only through the release's signed manifest, as the supervisor does: manifest.json must verify with
# minisign against release/minisign.pub before its checksum and sha256 are read, and the APK must match that sha256.
# Anything less (no signature, a bad one, no minisign, a failed download, a mismatch) is refused, with its own message.
# GITHUB_REPO and GITHUB_TOKEN (also the updater's settings, written to supervisor.env below) are kept across re-runs, like
# the ROOT.xml settings: a variable set in the environment wins, even set to "" (GITHUB_TOKEN= removes the token,
# GITHUB_REPO= goes back to the clone's origin); otherwise the value in the current supervisor.env; otherwise the default
# (the clone's origin; no token). Erase keeps them as well: they configure this host's updater, not the data.
# GITHUB_REPO_FROM in that file records where the repo came from: "origin" (the default) is derived from the clone again
# on every run, so a clone moved to a fork follows it; "setting" (it was passed) is kept until a new value is passed. A
# file from before GITHUB_REPO_FROM existed counts as "origin" when its repo is the origin's, else as "setting".
# The file is parsed, never sourced (sup_old_param), and what it holds is checked like a passed value (repo_ok, token_ok):
# one that fails is ignored, with a note that does not print it.
# Before v0.3.2 the file was $BASE_DIR/supervisor.env, in $SVC_USER's tree: it is read as that account (svc_cat), and if
# it cannot read it yet (root-owned, as those versions wrote it; see readable_after_heal), after heal_trees.
SUP_ENV="$SUP_ENV_DIR/supervisor.env"; SUP_ENV_LEGACY="$BASE_DIR/supervisor.env"
_repo_in_env=${GITHUB_REPO+x}; _token_in_env=${GITHUB_TOKEN+x}; _env_repo=${GITHUB_REPO-}
_sup_old=; _sup_old_deferred=0
if [ -f "$SUP_ENV" ]; then
  _sup_old=$(head -c 65536 -- "$SUP_ENV") || _fail "Could not read $SUP_ENV"
elif [ -e "$SUP_ENV_LEGACY" ] || [ -L "$SUP_ENV_LEGACY" ]; then
  if ! _sup_old=$(svc_cat "$SUP_ENV_LEGACY" 2>>"$LOGFILE"); then
    _sup_old=
    if readable_after_heal "$BASE_DIR" supervisor.env; then _sup_old_deferred=1
    else info "Could not read $SUP_ENV_LEGACY as $SVC_USER (not a regular file?): the updater settings start from their defaults"; fi
  fi
fi
# sup_old_param KEY: KEY's value in _sup_old, as systemd reads an EnvironmentFile (mdm_envfile_param). A value that runs
# on past its line, or holds escapes, comes back as it stands and fails repo_ok/token_ok.
sup_old_param() { mdm_envfile_param "$1" <<< "$_sup_old"; }
# origin_repo: owner/name of the clone's origin, or empty (no origin, no git, or not a GitHub owner/name).
origin_repo() {
  local o
  o=$(git -C "$REPO" remote get-url origin 2>/dev/null | sed -E 's#^(ssh://)?(git@|https?://)[^/:]+[/:]##; s#/+$##; s#\.git$##' || true)
  if repo_ok "$o"; then printf '%s' "$o"; fi
}
# resolve_sup_settings: GITHUB_REPO, GITHUB_REPO_FROM and GITHUB_TOKEN by the rules above, from _sup_old as it stands.
resolve_sup_settings() {
  local stored from
  _origin=$(origin_repo); GITHUB_REPO=""; GITHUB_REPO_FROM=setting
  if [ -n "$_repo_in_env" ]; then GITHUB_REPO=$_env_repo
  else
    stored=$(sup_old_param GITHUB_REPO); from=$(sup_old_param GITHUB_REPO_FROM)
    if [ -n "$stored" ] && ! repo_ok "$stored"; then
      info "Ignoring the GITHUB_REPO in the existing supervisor.env: it is not owner/name"; stored=
    fi
    if [ "$from" = origin ] || { [ "$from" != setting ] && [ "$stored" = "$_origin" ]; }; then stored=; fi
    GITHUB_REPO=$stored
  fi
  [ -n "$GITHUB_REPO" ] || { GITHUB_REPO=$_origin; GITHUB_REPO_FROM=origin; }
  if [ -z "$_token_in_env" ]; then
    GITHUB_TOKEN=$(sup_old_param GITHUB_TOKEN)
    if ! token_ok "$GITHUB_TOKEN"; then
      info "Ignoring the GITHUB_TOKEN in the existing supervisor.env: it is not a GitHub token (letters, digits and _)"; GITHUB_TOKEN=
    fi
  fi
  return 0
}
resolve_sup_settings
if [ "$_sup_old_deferred" = 1 ] && { [ -z "$_repo_in_env" ] || [ -z "$_token_in_env" ]; }; then
  info "The existing $SUP_ENV_LEGACY (v0.3.1 or older) is root-owned: its GITHUB_REPO and GITHUB_TOKEN are kept, but read"
  info "  only once this run has handed the tree back, so this release fetch goes without them (pass them once more if needed)"
fi
AGENT_APK=""; AGENT_CK=""
# The manifest, its signature and the APK are fetched into one private directory (mktemp -d). The deploy step removes it
# once the APK is hosted; this EXIT trap removes it on every other way the run ends (_fail, an error under set -e, a
# signal). It adds an EXIT trap only: the ERR trap above is unchanged and still reports an abort first.
AGENT_FETCH_DIR=""
agent_fetch_cleanup() { if [ -n "$AGENT_FETCH_DIR" ]; then rm -rf -- "$AGENT_FETCH_DIR"; AGENT_FETCH_DIR=""; fi; }
trap agent_fetch_cleanup EXIT
# fetch_agent_apk: sets AGENT_APK (and AGENT_CK) when the APK of the checkout's release (the latest's when that isn't
# published) verifies (install/lib/release.sh). Otherwise, no GITHUB_REPO included, it says why in one line, leaves
# AGENT_APK empty, and sets AGENT_CK to the agent an earlier run verified when the supervisor kept that release's signed
# manifest (the checkout's release, else the installed one; checked again, and read as $SVC_USER with svc_cat): a failed
# check doesn't make it wrong, and the supervisor keeps serving that agent at /files/agent.apk. Always returns 0, so
# set -e still stops the run on anything else.
fetch_agent_apk() {
  local problem="" v
  AGENT_CK=""; MDM_RELEASE_NOTE=""
  # A failure here is caught here: the release check must never stop the install.
  if [ -z "$GITHUB_REPO" ]; then
    problem="No GitHub repo detected (set GITHUB_REPO=owner/name), so the release fetch was skipped"
  elif ! AGENT_FETCH_DIR=$(mktemp -d); then
    AGENT_FETCH_DIR=""; problem="Could not create a temporary directory for the release files"
  elif mdm_fetch_release_apk "$GITHUB_REPO" "$REPO/release/minisign.pub" "$AGENT_FETCH_DIR" "$LOGFILE" "$(mdm_repo_version "$REPO")"; then
    AGENT_CK=$MDM_AGENT_CK; AGENT_APK="$AGENT_FETCH_DIR/agent.apk"
  else
    problem=$MDM_RELEASE_PROBLEM
  fi
  if [ -n "$problem" ]; then
    for v in "$CLONE_VERSION" "$INSTALLED_VERSION"; do
      AGENT_CK=$(mdm_kept_agent_ck "$BASE_DIR/supervisor/apk" "$v" "$REPO/release/minisign.pub" svc_cat) && break
    done
    if [ -n "$AGENT_CK" ]; then info "${problem} — the console keeps the agent an earlier run verified (signing checksum ${AGENT_CK})"
    else info "${problem} — console uses debug defaults: re-run the installer once the release check passes"; fi
  fi
  if [ -n "$MDM_RELEASE_NOTE" ]; then
    printf '  %s!%s %s. The updater uses it too: re-run with GITHUB_TOKEN=<new token>, or GITHUB_TOKEN= to remove it\n' \
      "$c_yel" "$c_reset" "$MDM_RELEASE_NOTE"
  fi
  return 0
}
fetch_agent_apk
if [ -n "$AGENT_APK" ]; then
  ok "release agent APK fetched: manifest signature verified, sha256 matches (checksum ${AGENT_CK})"
else
  agent_fetch_cleanup
fi
# The QR follows this install's own records only, never VITE_AGENT_* from the caller's environment.
if [ -n "${AGENT_CK:-}" ]; then
  export VITE_AGENT_PACKAGE="com.mdmesh.agent" VITE_AGENT_CHECKSUM="$AGENT_CK" VITE_AGENT_APK_URL="/files/agent.apk"
else
  unset VITE_AGENT_PACKAGE VITE_AGENT_CHECKSUM VITE_AGENT_APK_URL
fi

step "Building the admin console"
# The React console (web/) calls the API at the same origin (/rest), so once it's served from the same
# Tomcat as the server there's no proxy to configure. Build it to web/dist here; deploy overlays it below.
# VITE_AGENT_* (set above: the release's agent, or the one an earlier run verified) bake the QR's package/checksum/APK URL.
run "npm ci + vite build (web/)" bash -c 'cd web && npm ci --no-audit --no-fund && npm run build'

if [ "$DB_STATE" = seeded ]; then step "Backing up the database"; fi
# Stop the previous instance first: dropping a new ROOT.war into a running Tomcat triggers a hot redeploy against the old
# context parameters. The supervisor is stopped too, and then any other $SVC_USER process is killed: from here until the
# supervisor is started again below, root writes into $CATALINA and $BASE_DIR, which that account owns.
SERVER_WAS_UP=0; ! have_systemd || ! systemctl is-active --quiet "$SVC_UNIT" || SERVER_WAS_UP=1
stop_tomcat
stop_supervisor
kill_svc_user
refuse_svc_user_jobs stopped
# The dump comes before this run's first write into those trees (Erase and the migrations come after it), so a failed one
# leaves the install as this run found it. The server is started again only if it was running: an earlier run may have
# stopped halfway through the deploy. Everything that can fail here is in the condition, to get there.
if [ "$DB_STATE" = seeded ]; then
  BK_DIR="$BASE_DIR/backups"; BK="$BK_DIR/mdmesh-pre-upgrade-$(date +%Y%m%d-%H%M%S).dump"; _bk_tmp=
  # Dumped into a fresh mktemp file that is renamed over $BK (mv -fT replaces a link planted at that name instead of
  # writing through it; mktemp already made it mode 600). Temp dumps a killed run left behind are removed first, by
  # their own .mdmesh-tmp. names only (as in write_under).
  # Dumped as the mdmesh role, not as the postgres superuser (as_mdmesh_role in lib/runas.sh says why); root opens the
  # output file (a root-owned mktemp file).
  if ( base_guard backups ) && mkdir -p "$BK_DIR" && chmod 700 "$BK_DIR" && sync -- "$BASE_DIR" \
    && rm -f "$BK_DIR"/.mdmesh-pre-upgrade-*.dump.mdmesh-tmp.?????? \
    && _bk_tmp=$(mktemp "$BK_DIR/.${BK##*/}.mdmesh-tmp.XXXXXX") \
    && as_mdmesh_role "$DB_PASSWORD" pg_dump -Fc > "$_bk_tmp" 2>>"$LOGFILE" \
    && sync -- "$_bk_tmp" && mv -fT "$_bk_tmp" "$BK" && sync -- "$BK_DIR"; then
    ok "pg_dump written: $BK"
    printf '    '; mdm_restore_hint "$BK"
  else
    [ -z "$_bk_tmp" ] || rm -f "$_bk_tmp" || true   # must not end the run before the restart
    printf '  %s✗ The database backup failed — not upgrading without one. See %s%s\n' "$c_red" "$LOGFILE" "$c_reset"
    printf '  %sThis run changed none of the install'\''s files or data.%s ' "$c_yel" "$c_reset"
    if [ "$DB_PASSWORD_KEPT" != 1 ]; then
      printf 'The server stays stopped: its database role has a new password it lacks. Fix the cause and re-run.\n'
    elif ! unit_installed "$SVC_UNIT"; then printf 'The server is stopped. Fix the cause and re-run, or, if it was running before this run, start it as you did then.\n'
    elif [ "$SERVER_WAS_UP" = 0 ]; then printf '%s was not running before this run, so it stays stopped. Fix the cause and re-run.\n' "$SVC_UNIT"
    elif systemctl start "$SVC_UNIT" >> "$LOGFILE" 2>&1; then printf '%s is starting again (check: systemctl status %s). Fix the cause and re-run.\n' "$SVC_UNIT" "$SVC_UNIT"
    else printf '%s did not start again (journalctl -u %s). Fix the cause and re-run.\n' "$SVC_UNIT" "$SVC_UNIT"; fi
    printf '  The updater supervisor stays stopped until a re-run finishes.\n'
    exit 1
  fi
  if [ "$REPLACE_DATA" = yes ]; then
    info "Replacing the database — dropping $dc device(s), $uc user(s)"
    {
      as_postgres psql -X -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname='mdmesh' AND pid<>pg_backend_pid();"
      as_postgres psql -X -c "DROP DATABASE mdmesh;"
      as_postgres psql -X -c "CREATE DATABASE mdmesh OWNER mdmesh;"
    } >> "$LOGFILE" 2>&1
  fi
fi

step "Tomcat 9 + app deploy"
heal_trees
# What could not be read before the heal (root-owned leftovers of an interrupted run) is read now, the same way.
if [ "$_old_root_deferred" = 1 ]; then
  _old_xml=$(svc_cat "$_old_root" 2>>"$LOGFILE") || _fail "$_old_root_unreadable"
  adopt_old_secrets
fi
if [ "$_url_deferred" = 1 ]; then
  BASE_URL=$(old_root_param base.url)
  mdm_check_current_base_url BASE_URL \
    || _fail "No valid base URL in $_old_root. The server stays down until you re-run with BASE_URL set to your public address. $_url_docs"
  info "Keeping the base URL ${BASE_URL} (read from ROOT.xml after handing the tree back)"
fi
# The kept AGENT_ADDRESSES list could not be checked before the stop either; ROOT.xml isn't rewritten until it passes.
[ "$_old_root_deferred" = 0 ] \
  || mdm_check_agent_addresses "${AGENT_ADDRESSES-$(old_root_param agent.addresses)}" "$BASE_URL" \
  || _fail "The server stays down until you re-run with AGENT_ADDRESSES set to a valid list (empty for none)."
if [ "$_sup_old_deferred" = 1 ]; then
  _sup_old=$(svc_cat "$SUP_ENV_LEGACY" 2>>"$LOGFILE") \
    || { _sup_old=; info "Could not read $SUP_ENV_LEGACY as $SVC_USER: the updater settings start from their defaults"; }
  resolve_sup_settings
fi
if [ "$_port_deferred" = 1 ]; then
  HTTP_PORT=$(svc_cat "$CATALINA/conf/server.xml" 2>>"$LOGFILE" | connector_port) || true
  HTTP_PORT=${HTTP_PORT:-8080}
  check_port
  info "Keeping HTTP port ${HTTP_PORT} (read from server.xml after handing the tree back)"
  if [ "$(port_owner)" = foreign ]; then refuse_foreign_port; fi
fi
# Tomcat: the release fetched above (TC_STAGED) is laid over $CATALINA, never put in its place, so conf/, webapps/, logs/,
# bin/setenv.sh and any jar an operator added stay, and an older installer (a rollback) still finds bin/catalina.sh. It is
# copied beside the tree (same filesystem: each mv below is a rename) and synced to disk, then moved in: what $CATALINA
# lacks whole, top-level files over theirs, the conf/ files it lacks, bin/ and lib/ file by file, lib/ last and
# lib/catalina.jar (the version read above) last of all. A run killed midway reads the old version, and the next run redoes the swap.
# A tree without bin/catalina.sh never finished extracting: its conf/ files are replaced as well.
TC_FRESH=0   # 1 when conf/ comes from the copy: root's own, mode 600 (see the server.xml read)
tc_mv() { tc_guard "$1"; mv -fT "$TC_NEW/$1" "$CATALINA/$1" || _fail "Could not move Tomcat's $1 into $CATALINA"; }
tc_in() {   # tc_in NAME: $TC_NEW/NAME into $CATALINA
  local f
  if [ ! -e "$CATALINA/$1" ] || [ -f "$TC_NEW/$1" ]; then tc_mv "$1"
  elif [ "$1" = conf ] && [ "$TC_FRESH" = 0 ]; then   # only what conf/ lacks: the install's own files stay
    for f in "$TC_NEW/conf"/*; do [ -e "$CATALINA/conf/${f##*/}" ] || tc_mv "conf/${f##*/}"; done
  elif [ "$1" = conf ] || [ "$1" = bin ] || [ "$1" = lib ]; then
    for f in "$TC_NEW/$1"/*; do [ "${f##*/}" = catalina.jar ] || tc_mv "$1/${f##*/}"; done
    [ ! -e "$TC_NEW/$1/catalina.jar" ] || tc_mv "$1/catalina.jar"
  fi
}
if [ -n "$TC_STAGED" ]; then
  mkdir -p "$CATALINA"; tc_guard lib   # mode 700: umask 077
  { rm -rf "$CATALINA"/.tc-new.?????? && TC_NEW=$(mktemp -d "$CATALINA/.tc-new.XXXXXX") && cp -a "$TC_STAGED/." "$TC_NEW/" \
    && chmod -R go= "$TC_NEW" && sync -f "$TC_NEW"; } \
    || { rm -rf "$CATALINA"/.tc-new.??????; _fail "Could not copy Apache Tomcat $TOMCAT_VER into $CATALINA"; }
  [ -e "$CATALINA/conf/server.xml" ] && [ -e "$CATALINA/bin/catalina.sh" ] || TC_FRESH=1
  for _e in "$TC_NEW"/*; do [ "${_e##*/}" = lib ] || tc_in "${_e##*/}"; done
  tc_in lib
  ok "Apache Tomcat $TOMCAT_VER in $CATALINA"
else
  info "Apache Tomcat $TC_HAVE already in $CATALINA"
fi
rm -rf "$CATALINA"/.tc-new.??????; [ -L "$RUNTIME_DIR" ] || rm -rf "$RUNTIME_DIR"/apache-tomcat-*   # this run's copy, or a killed run's
# Point Tomcat's HTTP connector at the chosen port. Idempotent across re-runs: rewrite whatever numeric
# port currently sits on the HTTP/1.1 connector (leaves the shutdown/AJP ports untouched). The same pass adds the
# error-page valve without Tomcat's version (install/tomcat-server.sed, as in the Docker image; sed -z: the whole file).
# The file is read first, as $SVC_USER (svc_cat: root never opens a file in that account's tree), unless root unpacked
# this Tomcat just above (then the file is root's own, mode 600, and no $SVC_USER process has run since). tc_write then
# refuses a link there and replaces the file without following one.
if [ "$TC_FRESH" = 1 ]; then _server_xml=$(cat -- "$CATALINA/conf/server.xml")
else _server_xml=$(svc_cat "$CATALINA/conf/server.xml" 2>>"$LOGFILE"); fi \
  || _fail "Could not read $CATALINA/conf/server.xml as $SVC_USER: if it is a symbolic link, remove it; if root owns it (a run that stopped before handing the tree over), run chown -R $SVC_USER:$SVC_USER $CATALINA. Then re-run."
_server_xml=$(sed -E -z -e "s#(<Connector port=\")[0-9]+(\" protocol=\"HTTP/1.1\")#\1${HTTP_PORT}\2#g" \
  -f "$REPO/install/tomcat-server.sed" <<< "$_server_xml") || _fail "Could not edit $CATALINA/conf/server.xml (sed failed)."
tc_write conf/server.xml printf '%s\n' "$_server_xml"
info "HTTP port set to ${HTTP_PORT}"
# The sed leaves a file alone that already names an ErrorReportValve (in a comment too) or has no </Host>: say so.
# XML comments are dropped first, so a commented-out valve doesn't count (a here-string, not a pipe: see unit_installed).
if ! grep -Eq "showServerInfo[[:space:]]*=[[:space:]]*[\"']false[\"']" \
    <<< "$(sed -E -z 's/<!--([^-]|-[^-])*-->//g' <<< "$_server_xml")"; then
  printf '  %s!%s Tomcat'"'"'s error pages still show its version: %s has no ErrorReportValve with\n' \
    "$c_yel" "$c_reset" "$CATALINA/conf/server.xml"
  printf '    showServerInfo="false" and this run did not add one. Add it to your Host (install/tomcat-server.sed).\n'
fi
# bin/setenv.sh, as in the Docker image: catalina.sh adds its JVM flags (-XX:-UseBASE64Intrinsics) however Tomcat is
# started, the unit's CATALINA_OPTS or a catalina.sh run by hand. Written when there is none and rewritten when it is
# ours (mdm_setenv_state: it has MDM_SETENV_MARKER); an operator's own is left alone. The unit's CATALINA_OPTS still
# sets the flag then, unless that file replaces CATALINA_OPTS (catalina.sh sources it after reading the environment).
case "$(mdm_setenv_state "$CATALINA/bin/setenv.sh" svc_cat)" in
  absent|ours) tc_write bin/setenv.sh cat "$REPO/install/tomcat-setenv.sh" ;;
  *)
    printf '  %s!%s %s/bin/setenv.sh is your own, so it is left as it is. The server unit runs with\n' \
      "$c_yel" "$c_reset" "$CATALINA"
    printf '    -XX:-UseBASE64Intrinsics unless your file replaces CATALINA_OPTS, and a catalina.sh you start by hand\n'
    printf '    does not have it at all. Add this line at the end of your file:\n'
    printf '      %s\n' "$(tail -n 1 "$REPO/install/tomcat-setenv.sh")"
    printf '    or move your options to a "systemctl edit %s" drop-in and remove the file.\n' "$SVC_UNIT" ;;
esac
tc_guard webapps   # the glob below would otherwise empty a linked directory's target as root
rm -rf "$CATALINA"/webapps/*
# Deploy the server as an EXPLODED webapp (not ROOT.war) and overlay the built SPA into it, so a single
# Tomcat serves the console at / and the API at /rest on one origin. Exploding ourselves (no ROOT.war
# left behind) means Tomcat won't re-expand on restart and wipe the overlaid SPA files.
mkdir -p "$CATALINA/webapps/ROOT"
( cd "$CATALINA/webapps/ROOT" && "$JAVA_HOME/bin/jar" -xf "$REPO/server/target/launcher.war" )
cp -a "$REPO"/web/dist/. "$CATALINA/webapps/ROOT/"   # index.html + assets at / (server maps /rest,/files,/agent)
# SPA fallback (verified on Tomcat 9.0.124): !-f serves real files (assets) as-is; the negative lookahead
# leaves the API paths (/rest,/files,/agent,/update) alone; everything else → index.html so client-side routes
# survive a reload. /healthz and anything below it is left alone too, so it 404s here instead of returning the
# console's 200: native has no health route (that's Docker's edge), and a monitor pointed at it must see a failure.
# Paired with the RewriteValve declared in ROOT.xml above.
tc_write webapps/ROOT/WEB-INF/rewrite.config \
  printf 'RewriteCond %%{REQUEST_URI} !-f\nRewriteRule ^/(?!rest|files|agent|update|healthz(?:/|$))(.*)$ /index.html\n'
# $BASE_DIR is the service user's tree too: every root write there goes through base_guard/base_write (see tc_guard).
base_guard files; base_guard plugins
mkdir -p "$BASE_DIR/files" "$BASE_DIR/plugins"   # tc_write creates conf/Catalina/localhost after checking for links
# The email templates, one guarded write per file: a link planted anywhere under emails/ stops the install.
while IFS= read -r -d '' _email; do
  base_write "${_email#"$REPO/install/"}" cat "$_email"
done < <(find "$REPO/install/emails" -type f -print0)
# Host the release agent APK the QR points at (/files/agent.apk), if we fetched one above.
[ -n "$AGENT_APK" ] && { base_write files/agent.apk cat "$AGENT_APK"; ok "agent APK hosted at /files/agent.apk"; }
agent_fetch_cleanup   # the fetched release files are no longer needed (the EXIT trap covers every other path)
# Legacy launcher device routes: off unless 1, kept across re-runs like the settings below.
X_LEGACY_DEVICE_API=$(root_param LEGACY_DEVICE_API legacy.device.api 0)
# Swagger (/rest/swagger.{json,yaml}): off unless 1; auth-filtered even when on. Kept across re-runs.
X_SWAGGER_ENABLED=$(root_param SWAGGER_ENABLED swagger.enabled 0)
# SMTP (password-recovery email): the Docker .env's variables. Read here, after the deferred ROOT.xml read above.
X_SMTP_HOST=$(root_param SMTP_HOST smtp.host "")
X_SMTP_PORT=$(root_param SMTP_PORT smtp.port 25)
X_SMTP_SSL=$(root_param SMTP_SSL smtp.ssl false)
X_SMTP_STARTTLS=$(root_param SMTP_STARTTLS smtp.starttls false)
X_SMTP_USERNAME=$(root_param SMTP_USERNAME smtp.username "")
X_SMTP_PASSWORD=$(root_param SMTP_PASSWORD smtp.password "")
X_SMTP_FROM=$(root_param SMTP_FROM smtp.from "mdm@localhost")
# The reverse proxies on other hosts whose X-Forwarded-For the server believes (the sign-in limit, the IP allowlists, the
# audit log), comma-separated: env PROXY_ADDRESSES, else what ROOT.xml has (an admin may have added it by hand). A proxy
# on this host needs no entry. Unlisted, a proxy on another host is limited as one client at sign-in.
X_PROXY_ADDRESSES=$(root_param PROXY_ADDRESSES proxy.addresses "")
# The addresses devices may use besides BASE_URL (AGENT_ADDRESSES), comma-separated; empty: BASE_URL only.
X_AGENT_ADDRESSES=$(root_param AGENT_ADDRESSES agent.addresses "")
# ROOT.xml carries the DB password, hash.secret and jwt.secretkey: tc_write makes it mode 600.
tc_write conf/Catalina/localhost/ROOT.xml cat <<XML
<?xml version="1.0" encoding="UTF-8"?>
<Context>
    <!-- SPA fallback: serve index.html for client-side routes so a reload on /devices etc. works.
         Rules live in webapps/ROOT/WEB-INF/rewrite.config (written below). -->
    <Valve className="org.apache.catalina.valves.rewrite.RewriteValve"/>
    <!-- The session cookie is SameSite=Lax: a cross-site page cannot send a POST, PUT or DELETE with it. -->
    <CookieProcessor className="org.apache.tomcat.util.http.Rfc6265CookieProcessor" sameSiteCookies="lax"/>
    <Parameter name="JDBC.driver"   value="org.postgresql.Driver"/>
    <Parameter name="JDBC.url"      value="jdbc:postgresql://127.0.0.1:5432/mdmesh"/>
    <Parameter name="JDBC.username" value="mdmesh"/>
    <Parameter name="JDBC.password" value="${DB_PASSWORD}"/>
    <Parameter name="base.directory"  value="${BASE_DIR}"/>
    <Parameter name="files.directory" value="${BASE_DIR}/files"/>
    <Parameter name="base.url"        value="${BASE_URL}"/>
    <Parameter name="usage.scenario"    value="private"/>
    <Parameter name="secure.enrollment" value="0"/>
    <Parameter name="legacy.device.api" value="${X_LEGACY_DEVICE_API}"/>
    <Parameter name="agent.addresses"   value="${X_AGENT_ADDRESSES}"/>
    <Parameter name="hash.secret"       value="${HASH_SECRET}"/>
    <Parameter name="jwt.secretkey"     value="${JWT_SECRET}"/>
    <Parameter name="plugins.files.directory" value="${BASE_DIR}/plugins"/>
    <Parameter name="plugin.devicelog.persistence.config.class" value="com.hmdm.plugins.devicelog.persistence.postgres.DeviceLogPostgresPersistenceConfiguration"/>
    <Parameter name="role.orgadmin.id" value="2"/>
    <!-- Swagger (/rest/swagger.{json,yaml}): off unless 1; auth-filtered even when on. -->
    <Parameter name="swagger.enabled" value="${X_SWAGGER_ENABLED}"/>
    <Parameter name="initialization.completion.signal.file" value="${BASE_DIR}/initialized.txt"/>
    <Parameter name="aapt.command" value="aapt"/>
    <Parameter name="mqtt.server.uri" value=""/>
    <Parameter name="mqtt.auth" value="0"/>
    <Parameter name="device.fast.search.chars" value="5"/>
    <!-- Loopback updater supervisor; /update/* is passed through by UpdateProxyServlet so the
         console's Updates + staged-rollout views are same-origin (no proxy config needed). -->
    <Parameter name="supervisor.base" value="http://127.0.0.1:9000"/>
    <!-- SMTP (password recovery): env SMTP_HOST/PORT/SSL/STARTTLS/USERNAME/PASSWORD/FROM, as in the Docker .env.
         Re-runs keep these values unless the variable is set. An empty smtp.host turns email off. -->
    <Parameter name="smtp.host" value="${X_SMTP_HOST}"/>
    <Parameter name="smtp.port" value="${X_SMTP_PORT}"/>
    <Parameter name="smtp.ssl" value="${X_SMTP_SSL}"/>
    <Parameter name="smtp.starttls" value="${X_SMTP_STARTTLS}"/>
    <Parameter name="smtp.username" value="${X_SMTP_USERNAME}"/>
    <Parameter name="smtp.password" value="${X_SMTP_PASSWORD}"/>
    <Parameter name="smtp.from" value="${X_SMTP_FROM}"/>
    <Parameter name="email.recovery.subj" value="${BASE_DIR}/emails/_LANGUAGE_/recovery_subj.txt"/>
    <Parameter name="email.recovery.body" value="${BASE_DIR}/emails/_LANGUAGE_/recovery_body.txt"/>
    <!-- Reverse proxies on other hosts whose X-Forwarded-For is believed, comma-separated (env PROXY_ADDRESSES; re-runs
         keep it). A proxy on this host needs no entry. docs/OPERATIONS.md, Sign-in limits. -->
    <Parameter name="proxy.addresses" value="${X_PROXY_ADDRESSES}"/>
</Context>
XML
# Tomcat runs unprivileged (like the Docker image). Create the service account and hand it the trees it
# must write: the whole Tomcat base (logs/work/temp/conf/webapps) and the app dir (uploads, plugins, marker).
if ! id -u "$SVC_USER" >/dev/null 2>&1; then
  useradd --system --home-dir "$BASE_DIR" --shell /usr/sbin/nologin "$SVC_USER"
  info "created service user $SVC_USER"
fi
# chown -R follows no links, but it would chown a hard link's target: relies on fs.protected_hardlinks=1 (the default).
chown -R "$SVC_USER:$SVC_USER" "$CATALINA" "$BASE_DIR"
ok "server + console deployed (console at /, API at /rest); ROOT.xml written; owned by $SVC_USER"

step "Updater supervisor (release polling + verified agent-APK mirror)"
# The same supervisor the Docker stack runs, as a systemd unit on loopback :9000. It polls GitHub
# Releases, minisign-verifies the manifest, keeps /files/agent.apk fresh (verified releases only)
# and powers Settings→Updates + staged agent rollouts in the console (via the /update/* passthrough
# servlet). APPLY_SUPPORTED=0: native installs update server/console by re-running this installer,
# so the self-apply/rollback routes are disabled — the console shows the manual steps instead.
# It runs as $SVC_USER, like Tomcat: it has no job that needs root here, and its code and state live in $SVC_USER's
# tree. So $SUP_DIR is handed to $SVC_USER after the writes below (on a fresh install base_write creates it as root;
# on an upgrade it may hold root-owned apk/, auto.json or recovery.token from when the supervisor ran as root).
SUP_DIR="$BASE_DIR/supervisor"
for _f in server.js lib.js recovery.html; do base_write "supervisor/$_f" cat "$REPO/supervisor/$_f"; done
base_write supervisor/minisign.pub cat "$REPO/release/minisign.pub"
# chown -R follows no links, but it would chown a hard link's target: relies on fs.protected_hardlinks=1 (the default).
chown -R "$SVC_USER:$SVC_USER" "$SUP_DIR"
# The running version: the checkout's latest release tag (source installs track the repo), read at the start of the run
# (CLONE_VERSION). The supervisor compares it against GitHub's latest to decide "update available". Same rule as
# setup.sh (install/lib/version.sh). It is written here, before the run ends, because the supervisor starts here; the
# install's record of what it runs is installed-version, written once the run has succeeded (the end of this script).
CURRENT_VERSION=$CLONE_VERSION
# Settings go to $SUP_ENV_DIR (root-owned; see its definition). Versions before v0.3.2 kept them in $SUP_ENV_LEGACY, which
# is removed once the new file is in place (so a run killed in between still finds the settings in one of them).
# GITHUB_REPO / GITHUB_TOKEN: settled in the release-fetch step above. Never print the token itself.
if [ -z "$_token_in_env" ] && [ -n "$GITHUB_TOKEN" ]; then info "Keeping the GitHub token from the existing settings (GITHUB_TOKEN= removes it)"; fi
if [ "$GITHUB_REPO_FROM" = setting ] && [ -n "$_origin" ] && [ "${GITHUB_REPO,,}" != "${_origin,,}" ]; then   # GitHub ignores case
  # Worth seeing: release/minisign.pub in this clone must be the key that repo signs its releases with.
  printf '  %s!%s Updater repository: %s%s%s (the GITHUB_REPO setting; this clone'"'"'s origin is %s: GITHUB_REPO= follows the origin)\n' \
    "$c_yel" "$c_reset" "$c_bold" "$GITHUB_REPO" "$c_reset" "$_origin"
else
  _from_txt="the clone's origin"; [ "$GITHUB_REPO_FROM" = origin ] || _from_txt="the GITHUB_REPO setting"
  info "Updater repository: ${GITHUB_REPO:-none (the clone has no GitHub origin; set GITHUB_REPO=owner/name)}${GITHUB_REPO:+ ($_from_txt)}"
fi
write_under "$SUP_ENV_DIR" supervisor.env cat <<ENV
SUPERVISOR_PORT=9000
SUPERVISOR_BIND=127.0.0.1
GITHUB_REPO=${GITHUB_REPO}
# origin: GITHUB_REPO is the clone's origin, derived again on every run; setting: it was passed, and is kept.
GITHUB_REPO_FROM=${GITHUB_REPO_FROM}
GITHUB_TOKEN=${GITHUB_TOKEN}
UPDATE_CHANNEL=stable
POLL_INTERVAL_HOURS=6
CURRENT_VERSION=${CURRENT_VERSION:-0.0.0}
MANIFEST_PUBKEY=${SUP_DIR}/minisign.pub
APK_CACHE_DIR=${SUP_DIR}/apk
AUTO_FILE=${SUP_DIR}/auto.json
RECOVERY_TOKEN_FILE=${SUP_DIR}/recovery.token
PUBLISH_APK_TO=${BASE_DIR}/files/agent.apk
SERVER_BASE=http://127.0.0.1:${HTTP_PORT}
APPLY_SUPPORTED=0
ENV
rm -f "$SUP_ENV_LEGACY"
NODE_BIN=$(command -v node)
# Node installed under a private home (nvm in /root, say) is not executable by $SVC_USER, and the unit would only
# restart-loop quietly (systemctl restart still reports success for Type=simple), so say so here.
( cd / && setpriv --reuid="$SVC_USER" --regid="$SVC_USER" --init-groups "$NODE_BIN" -e '' ) >> "$LOGFILE" 2>&1 \
  || info "the $SVC_USER user cannot run $NODE_BIN, so the supervisor will not start: install Node system-wide and re-run"
if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  cat > "/etc/systemd/system/${SUP_UNIT}.service" <<UNIT
[Unit]
Description=MDMesh updater supervisor (release polling + verified agent-APK mirror)
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=${SVC_USER}
Group=${SVC_USER}
EnvironmentFile=${SUP_ENV_DIR}/supervisor.env
ExecStart=${NODE_BIN} ${SUP_DIR}/server.js
Restart=always
RestartSec=5
NoNewPrivileges=true
ProtectSystem=full
ReadWritePaths=${BASE_DIR}

[Install]
WantedBy=multi-user.target
UNIT
  systemctl daemon-reload >> "$LOGFILE" 2>&1
  # enable + RESTART (not enable --now, which is a no-op on an already-running unit): re-runs
  # rewrite supervisor.env — notably CURRENT_VERSION — and a stale process would keep reporting
  # the pre-upgrade version, leaving the console's "update available" banner stuck forever.
  systemctl enable "$SUP_UNIT" >> "$LOGFILE" 2>&1
  systemctl restart "$SUP_UNIT" >> "$LOGFILE" 2>&1 \
    && ok "supervisor running v${CURRENT_VERSION:-0.0.0} as $SVC_USER (systemd unit ${SUP_UNIT}, loopback :9000)" \
    || info "supervisor unit failed to start — check: journalctl -u ${SUP_UNIT}"
else
  # No ready-made command: one that sources supervisor.env would have root's shell evaluate that file.
  info "no systemd — start the supervisor yourself, as $SVC_USER (never as root): $NODE_BIN ${SUP_DIR}/server.js, with the"
  info "  KEY=VALUE settings of ${SUP_ENV_DIR}/supervisor.env in its environment"
fi

step "Starting the server"
# Runs on the same pinned JDK 17 (JAVA_HOME exported above), matching the Docker tomcat:9.0-jdk17 image.
# -XX:-UseBASE64Intrinsics: CVE-2026-114938 (OpenJDK), the AVX-512 Base64 decoder of JDK 17.0.6 to 17.0.21 on x86_64.
# bin/setenv.sh (install/tomcat-setenv.sh, written above) adds it as well, so it is on the java command line twice, which
# is harmless. catalina.sh puts CATALINA_OPTS after JAVA_OPTS (an operator's drop-in), so it holds whatever that sets.
# The unit is rewritten on every run, so an update applies it.
export CATALINA_OPTS="-XX:-UseBASE64Intrinsics --add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.lang.reflect=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED --add-opens java.base/java.text=ALL-UNNAMED --add-opens java.desktop/java.awt.font=ALL-UNNAMED"
# Port check (the preflight above already rejected foreign holders; this catches anything that bound since).
case "$(port_owner)" in
  unit)   info "port ${HTTP_PORT} is held by our own ${SVC_UNIT} unit — restarting it"; stop_tomcat ;;
  legacy) info "port ${HTTP_PORT} is held by a Tomcat from a previous install run — stopping it"; stop_tomcat ;;
esac
[ "$(port_owner)" = free ] || refuse_foreign_port
rm -f "$BASE_DIR/initialized.txt"   # Initializer only writes the completion marker when it is absent
if have_systemd; then
  cat > "/etc/systemd/system/${SVC_UNIT}.service" <<UNIT
[Unit]
Description=MDMesh server (Tomcat 9)
After=network-online.target postgresql.service
Wants=network-online.target

[Service]
Type=simple
User=${SVC_USER}
Group=${SVC_USER}
Environment=JAVA_HOME=${JAVA_HOME}
Environment=CATALINA_HOME=${CATALINA}
Environment=CATALINA_BASE=${CATALINA}
Environment=CATALINA_PID=${CATALINA}/tomcat.pid
Environment="CATALINA_OPTS=${CATALINA_OPTS}"
ExecStart=${CATALINA}/bin/catalina.sh run
SuccessExitStatus=143
TimeoutStopSec=45
KillMode=mixed
Restart=on-failure
RestartSec=5
NoNewPrivileges=true
ProtectSystem=full
ReadWritePaths=${CATALINA} ${BASE_DIR}

[Install]
WantedBy=multi-user.target
UNIT
  systemctl daemon-reload >> "$LOGFILE" 2>&1
  systemctl enable "$SVC_UNIT" >> "$LOGFILE" 2>&1
  systemctl restart "$SVC_UNIT" >> "$LOGFILE" 2>&1 || _fail "systemctl restart ${SVC_UNIT} (see: journalctl -u ${SVC_UNIT})"
  ok "Tomcat started as $SVC_USER (systemd unit ${SVC_UNIT}; enabled at boot)"
else
  # No systemd (container/chroot): fall back to catalina.sh under the service user.
  # Without fd 9: a ./setup.sh that ran this holds the install's update lock on it, and Tomcat, a daemon, would keep
  # it for as long as it runs. Without fd 3, the terminal, for the same reason.
  # Its failure is caught here: with fd 3 closed for it, the ERR trap could not show it.
  as_svc_user "$CATALINA/bin/catalina.sh" start 9<&- 3>&- >> "$LOGFILE" 2>&1 || _fail "Tomcat did not start (catalina.sh start)"
  ok "Tomcat started as $SVC_USER (no systemd — not supervised)"
fi

# Readiness = the server's own completion signal. Initializer writes $BASE_DIR/initialized.txt only after
# the Guice injector — every Liquibase module, plugins included — has finished, and only if the file is
# absent, so we delete the previous run's marker before starting Tomcat and wait for a fresh one. Waiting
# on the `users` table alone was a race: the main change log creates it early while plugin change logs
# (e.g. the `plugins` table the seed updates) are still running. The users check stays as a sanity bound.
# Under the systemd unit Tomcat's stdout goes to the journal (there is no catalina.out); read the latest line
# from whichever exists so the live status line below has something to show.
last_log_line() {
  if have_systemd && systemctl is-active --quiet "$SVC_UNIT" 2>/dev/null; then journalctl -u "$SVC_UNIT" -n 1 -o cat --no-pager 2>/dev/null
  else as_svc_user tail -n 1 -- "$CATALINA/logs/catalina.out" 2>/dev/null; fi   # $SVC_USER's tree: never read as root
}
INIT_MARKER="$BASE_DIR/initialized.txt"
schema_ready() {
  [ -f "$INIT_MARKER" ] || return 1
  PGPASSWORD="$DB_PASSWORD" psql -h 127.0.0.1 -U mdmesh -d mdmesh -tAc "SELECT to_regclass('public.users')" 2>/dev/null | grep -q '^users$'
}
# Wait up to ~5 min for first boot (Liquibase) to complete. On a TTY, show the latest Tomcat log line live.
_migrate_wait() {
  local frames='⣾⣽⣻⢿⡿⣟⣯⣷' fi=0 cols width last clip i
  if [ "$TTY" != 1 ]; then
    printf '  %s·%s Running first-boot database migration…\n' "$c_dim" "$c_reset"
    for i in $(seq 1 150); do schema_ready && return 0; sleep 2; done
    return 1
  fi
  cols=$(tput cols 2>/dev/null || echo 100); [ "$cols" -ge 20 ] 2>/dev/null || cols=100
  width=$(( cols - 30 )); [ "$width" -ge 12 ] || width=12
  for i in $(seq 1 150); do
    schema_ready && { printf '\r\033[K'; return 0; }
    last=$(last_log_line | tr -d '\r'); clip=${last:0:$width}
    fi=$(( (fi + 1) % 8 ))
    printf '\r\033[K  %s%s%s migrating database %s%s%s' "$c_cyn" "${frames:$fi:1}" "$c_reset" "$c_dim" "$clip" "$c_reset"
    sleep 2
  done
  printf '\r\033[K'; return 1
}
if ! _migrate_wait; then
  printf '  %s✗ the server did not finish initializing within 5 minutes%s\n' "$c_red" "$c_reset"
  printf '  %sLiquibase or server startup likely failed — last Tomcat log lines:%s\n' "$c_yel" "$c_reset"
  hr
  if unit_installed "$SVC_UNIT"; then journalctl -u "$SVC_UNIT" -n 30 -o cat --no-pager 2>/dev/null
  else as_svc_user tail -n 30 -- "$CATALINA/logs/catalina.out" 2>/dev/null; fi | sed "s/^/    ${c_dim}/;s/$/${c_reset}/"
  printf '    %s(full logs: journalctl -u %s  /  %s/logs/)%s\n' "$c_dim" "$SVC_UNIT" "$CATALINA" "$c_reset"; hr
  exit 1
fi
# The marker carries "OK" or the initialization error text — refuse to seed on an errored boot. It is read as $SVC_USER
# (svc_cat): $BASE_DIR is that account's tree, and root would print any root-only file a link planted there points at.
if ! grep -q '^OK' < <(svc_cat "$INIT_MARKER" 2>/dev/null); then
  printf '  %s✗ the server reported an initialization error:%s\n' "$c_red" "$c_reset"
  hr; head -c 2000 < <(svc_cat "$INIT_MARKER" 2>/dev/null) | sed "s/^/    ${c_dim}/;s/$/${c_reset}/"; echo; hr; exit 1
fi
ok "database schema ready"

if [ "$SEED" = yes ]; then
  step "Seeding settings + admin account"
  HOST=$(printf '%s' "$BASE_URL" | sed -E 's#https?://##; s#/.*##')
  # mdm_seed is strict and checks its own postcondition; a half-seed must never look like success.
  if mdm_seed "admin@${HOST}" install/sql/hmdm_init.en.sql "$ADMIN_PASSWORD" "$RESET_TOKEN" 2>>"$LOGFILE"; then
    ok "admin account seeded"
  else
    printf '  %s✗ seeding failed — the install is NOT usable yet. Details: %s%s\n' "$c_red" "$LOGFILE" "$c_reset"
    tail -n 15 "$LOGFILE" | sed "s/^/    ${c_dim}/;s/$/${c_reset}/"; exit 1
  fi
else
  step "Preserving existing data"
  info "Skipped seeding — your configurations, devices and admin login are untouched"
fi

# Shared post-seed repairs (install/sql/post_seed.sql, same file setup.sh pipes in Docker) — run on
# EVERY install/upgrade, deliberately OUTSIDE the seed gate so upgrades of older installs get them
# too (each repair is in that file). Idempotent; no-op on an empty database.
if mdm_post_seed install/sql/post_seed.sql 2>>"$LOGFILE"; then
  ok "post-seed repairs applied"
else
  printf '  %s✗ post-seed repairs failed. Details: %s%s\n' "$c_red" "$LOGFILE" "$c_reset"
  tail -n 15 "$LOGFILE" | sed "s/^/    ${c_dim}/;s/$/${c_reset}/"; exit 1
fi

# Runtimes an earlier run fetched that this one no longer uses (an older pin, or the host now has its own).
for _rt in "$RUNTIME_DIR"/node-v* "$RUNTIME_DIR"/jdk-*; do
  [ -d "$_rt" ] || continue
  case "$_rt" in "$JAVA_HOME"|"${NODE_BIN%/bin/node}") continue ;; esac
  rm -rf "$_rt"; info "removed the unused runtime $_rt"
done
rm -rf "$RUNTIME_DIR"/.fetch.??????   # a failed download's leftovers

# The install's record of the release it runs (mdm_installed_version reads it), written as the run's last step: a run
# that stops or fails before here leaves the release it started from, which is what the next run updates from. Empty
# when the clone has no release tag. Root-only, in root's directory (see SUP_ENV_DIR).
write_under "$SUP_ENV_DIR" installed-version printf '%s\n' "$CLONE_VERSION"

trap - ERR
if [ "$UPDATING" = 1 ]; then printf '\n  %s%s✓ MDMesh updated (native)%s\n\n' "$c_grn" "$c_bold" "$c_reset"
else printf '\n  %s%s✓ MDMesh installed (native)%s\n\n' "$c_grn" "$c_bold" "$c_reset"; fi
printf '  %sConsole%s        %s\n' "$c_dim" "$c_reset" "${BASE_URL}"
printf '  %sREST API%s       %s/rest\n' "$c_dim" "$c_reset" "${BASE_URL}"
if [ "$SEED" = yes ]; then
  printf '  %sLogin%s          %sadmin%s / %s%s%s   %s(temporary — set your own on first login)%s\n' \
    "$c_dim" "$c_reset" "$c_bold" "$c_reset" "$c_bold" "${ADMIN_PASSWORD}" "$c_reset" "$c_dim" "$c_reset"
  printf '                 %sSave that password now — it is not stored anywhere in clear text.%s\n' "$c_yel" "$c_reset"
else
  printf '  %sLogin%s          %syour existing admin credentials (unchanged)%s\n' "$c_dim" "$c_reset" "$c_dim" "$c_reset"
fi
printf '  %sTomcat%s         %s (plain HTTP on :%s — front it with your TLS reverse proxy)\n' "$c_dim" "$c_reset" "$CATALINA" "$HTTP_PORT"
printf '  %sReachable%s      :%s listens on every network interface unless you bound it: firewall it, or bind it to loopback, so only your proxy reaches it (docs/OPERATIONS.md#device-public-address)\n' "$c_dim" "$c_reset" "$HTTP_PORT"
printf '  %sLocal URL%s      http://localhost:%s/\n' "$c_dim" "$c_reset" "$HTTP_PORT"
# An https base URL makes the session cookie Secure, so the console can't sign in over plain http://<ip>:<port>.
# Chrome and Firefox keep a Secure cookie on http://localhost; Safari doesn't.
[ "$UPDATING" = 1 ] || case "$BASE_URL" in https://*)
  printf '  %sFirst sign-in%s  before your https proxy is up, in Chrome or Firefox: ssh -L 8080:localhost:%s <this server>, then open http://localhost:8080/ (Safari signs in only at your https address)\n' "$c_dim" "$c_reset" "$HTTP_PORT" ;;
esac
printf '  %sUpdater%s        Settings -> Updates in the console (supervisor on loopback :9000; recovery page: curl 127.0.0.1:9000)\n' "$c_dim" "$c_reset"
printf '  %sWebSockets%s     your TLS proxy MUST forward WebSocket upgrades for /agent/ws (instant commands; otherwise ~10 min polling)\n' "$c_dim" "$c_reset"
if [ -n "$X_PROXY_ADDRESSES" ]; then
  printf '  %sProxies%s        %s (proxy.addresses; set PROXY_ADDRESSES to change it)\n' "$c_dim" "$c_reset" "$X_PROXY_ADDRESSES"
else
  printf '  %sProxies%s        none listed: a TLS proxy on another host must be, or all its clients share one sign-in limit (PROXY_ADDRESSES=<its IP> on a re-run)\n' "$c_dim" "$c_reset"
fi
printf '\n  %sService: systemctl status %s   ·   logs: journalctl -u %s -f  /  %s/logs/%s\n' "$c_dim" "$SVC_UNIT" "$SVC_UNIT" "$CATALINA" "$c_reset"
printf '  %sInstall log: %s%s\n\n' "$c_dim" "$LOGFILE" "$c_reset"
