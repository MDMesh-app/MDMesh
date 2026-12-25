#!/usr/bin/env bash
# T2 native rig, host side: container lifecycle, the reusable check step and the continuity checks. Sourced by
# tests/native/run.sh; reads its globals (REPO, HERE, OUT, NAME, DISTRO, ...). Every docker command here acts only on
# names this run created (mdmesh-t2-<distro>-<scenario>-<rand>[...]).

T2_HTTP_PORT=${T2_HTTP_PORT:-9090}
# The public URL the installer is given. A name, not the container's IP: the killed scenario starts one container per
# kill point from a snapshot, and each gets a new IP. The rig itself talks to http://<container ip>:<port>.
T2_BASE_URL=${T2_BASE_URL:-http://mdm.t2.test:${T2_HTTP_PORT}}

log()  { printf '[t2 %s %s] %s\n' "$(date +%H:%M:%S)" "${LOG_TAG:-}" "$*" | tee -a "$OUT/t2.log" >&2; }
die()  { log "FATAL: $*"; exit 1; }

# --- results ---------------------------------------------------------------------------------------------------------
# check NAME GOT WANT: one line PASS/FAIL into the log and CHECK_FAILS.
CHECK_FAILS=0
check() {
  if [ "$2" = "$3" ]; then log "  PASS $1"
  else log "  FAIL $1 (got '$2', want '$3')"; CHECK_FAILS=$((CHECK_FAILS + 1)); fi
}
# on_screen LABEL ERE: "yes" when what the run LABEL showed the user ($OUT/LABEL.out, its stdout and stderr) matches ERE.
on_screen() { if grep -qE -- "$2" "$OUT/$1.out" 2>/dev/null; then echo yes; else echo no; fi; }
# apk_fetch_check LABEL: the run LABEL fetched and verified the release APK ($OUT/LABEL.out). GitHub stopping the fetch
# is not the change's doing and gives a WARN SKIP instead of a FAIL: its anonymous rate limit on the release lookup, or
# its asset CDN answering HTTP 618 (it refused the signed download URL's token, for a few percent of downloads from
# Actions runners), which only curl's error in that run's part of the guest's install log shows ($OUT/LABEL.install-log,
# saved by run_install / run_update). Any other failure is a FAIL.
apk_fetch_check() {
  local label=$1 cdn
  if grep -q 'release agent APK fetched' "$OUT/$label.out"; then
    check "$label fetched and verified the release APK" yes yes; return
  fi
  if grep -q 'rate limit' "$OUT/$label.out"; then
    log "  WARN SKIP $label fetched and verified the release APK: GitHub's rate limit stopped the lookup ($(grep -m1 'rate limit' "$OUT/$label.out" | sed 's/^ *//'))"
    return
  fi
  cdn=$(grep -m1 'returned error: 618$' "$OUT/$label.install-log" 2>/dev/null || true)
  if [ -n "$cdn" ]; then
    log "  WARN SKIP $label fetched and verified the release APK: GitHub's asset CDN refused the download (CDN 618 jwt; $cdn)"
  else
    check "$label fetched and verified the release APK" "no: $(grep -m1 -E 'No published release|Could not|not trusted|refused the release' "$OUT/$label.out" | sed 's/^ *//')" yes
  fi
}
result() {   # result POINT VERDICT DETAIL — one row of $OUT/results.tsv
  printf '%s\t%s\t%s\t%s\t%s\n' "$DISTRO" "$SCENARIO" "$1" "$2" "$3" >> "$OUT/results.tsv"
}

# --- image + containers ----------------------------------------------------------------------------------------------
# Pinned workaround downloads (tests/native/Dockerfile, layer 3), for installers from before they fetched Node 24 / JDK 17
# themselves (v0.3.2 and older).
NODE_URL=https://nodejs.org/dist/v22.23.3/node-v22.23.3-linux-x64.tar.xz
NODE_SHA256=df450af89261115ef9f9e3830c3eeb2cc9213b63c720b1af623cb5dcbe2e02de
JDK17_URL=https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_linux_hotspot_17.0.21.1_2.tar.gz
JDK17_SHA256=0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4

# distro_setup DISTRO: BASE_IMAGE, and the workaround build args. Only an upgrade from an installer without fetch_runtime
# gets them (its from-ref install needs them); a fresh run, a newer from-ref and T2_STRICT=1 get the stock baseline.
distro_setup() {
  BUILD_ARGS=()
  case "$1" in
    debian-12)    BASE_IMAGE=debian:12 ;;
    debian-13)    BASE_IMAGE=debian:13 ;;
    ubuntu-24.04) BASE_IMAGE=ubuntu:24.04 ;;
    *) die "unknown distro '$1' (debian-12, debian-13, ubuntu-24.04)" ;;
  esac
  if [ "${T2_STRICT:-0}" = 1 ] || [ -z "$FROM_SHA" ]; then return 0; fi
  case "$(git -C "$REPO" show "$FROM_SHA:install/install-native.sh")" in *$'\n''fetch_runtime() {'*) return 0 ;; esac
  case "$1" in
    debian-12|ubuntu-24.04) BUILD_ARGS+=(--build-arg "T2_NODE_URL=$NODE_URL" --build-arg "T2_NODE_SHA256=$NODE_SHA256") ;;
    debian-13)              BUILD_ARGS+=(--build-arg "T2_JDK17_URL=$JDK17_URL" --build-arg "T2_JDK17_SHA256=$JDK17_SHA256") ;;
  esac
}

build_image() {
  local mirror
  mirror=$("$REPO/tests/lib/pick-ubuntu-mirror.sh" "$BASE_IMAGE" 2> >(tee -a "$OUT/t2.log" >&2))
  # shellcheck disable=SC2153  # IMAGE is run.sh's
  log "building $IMAGE from $BASE_IMAGE${BUILD_ARGS[*]:+ (with workarounds)}"
  docker build -q -t "$IMAGE" --build-arg "BASE_IMAGE=$BASE_IMAGE" --build-arg "T2_UBUNTU_MIRROR=$mirror" \
    "${BUILD_ARGS[@]}" "$HERE" >> "$OUT/t2.log" 2>&1 \
    || die "image build failed (see $OUT/t2.log)"
}

# Free space guard for the Docker root (each container needs a few GB: JDK, Postgres, Maven and npm caches, the build).
disk_guard() {
  local root free
  root=$(docker info --format '{{.DockerRootDir}}' 2>/dev/null) || return 0
  free=$(df -Pk "$root" 2>/dev/null | awk 'NR==2 {print int($4/1048576)}') || return 0
  [ -z "$free" ] || [ "$free" -ge "${T2_MIN_FREE_GB:-8}" ] \
    || die "only ${free} GB free under $root (T2_MIN_FREE_GB=${T2_MIN_FREE_GB:-8}); not starting a container"
}

# start_container NAME IMAGE [nosystemd]: a privileged systemd container with its own network namespace (Docker's default
# bridge). Privileged + a private cgroup namespace is what systemd as PID 1 needs on cgroup v2; no host path is mounted.
# The optional cache volumes (T2_CACHE=1) are named Docker volumes, never host directories. nosystemd: the same
# container without an init system (a container or chroot host), still privileged, as root on a VPS is.
start_container() {
  local name=$1 image=$2 nosd=${3:-} i
  local -a extra=() cmd=()
  if [ "${T2_CACHE:-0}" = 1 ]; then
    extra+=(-v mdmesh-t2-cache-m2:/root/.m2 -v mdmesh-t2-cache-npm:/root/.npm)
  fi
  if [ -n "$nosd" ]; then extra+=(--init --entrypoint /bin/sleep); cmd=(infinity); fi
  disk_guard
  CONTAINERS+=("$name")
  docker run -d --name "$name" --hostname "t2-${DISTRO}" --label mdmesh-t2=1 \
    --privileged --cgroupns=private --tmpfs /run --tmpfs /run/lock \
    --memory "${T2_MEMORY:-6g}" "${extra[@]}" "$image" "${cmd[@]}" > /dev/null
  CTR=$name
  for i in $(seq 1 60); do
    [ -z "$nosd" ] || break
    case "$(docker exec "$CTR" systemctl is-system-running 2>/dev/null || true)" in
      running|degraded) break ;;
    esac
    sleep 2
  done
  [ "$i" -lt 60 ] || die "systemd in $CTR did not come up"
  IP=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$CTR")
  [ -n "$IP" ] || die "no IP for $CTR"
  API="http://$IP:$T2_HTTP_PORT"
  docker exec "$CTR" mkdir -p /t2/out
  docker cp "$HERE/lib/guest.sh" "$CTR:/t2/guest.sh" > /dev/null
  log "container $CTR up ($IP; $(docker exec "$CTR" sh -c '. /etc/os-release; echo "$PRETTY_NAME"'))"
  m2_seed
}

# --- Maven repository seed (T2_M2_REPO) ------------------------------------------------------------------------------
# GitHub's runners share IPs that Maven Central rate-limits (HTTP 429), for longer than Maven's own back-off (both of
# its transports already retry a 429) waits. With T2_M2_REPO=<host dir>, the run's first container gets that
# directory's contents as root's local Maven repository before any install (the installers run mvn as root, through
# sudo), and after a converged install (the end of a passing fresh/upgrade/update run, or the killed scenario's first
# converged kill point) the guest's repository replaces the directory's contents, and the marker <dir>.t2-saved is
# written, for the next run (CI keeps the directory with actions/cache, so a warm guest rarely needs Maven Central).
# Copied with `docker cp`, never mounted; the kill-point containers inherit it from the snapshot. Both directions are
# best-effort: a seed that fails leaves the guest to download everything, and a save that fails leaves the directory
# as it was, without the marker. T2_M2_SAVE=0 seeds but never saves (CI: the directory came from an exact cache hit).
M2_GUEST=/root/.m2/repository
M2_SEEDED=""; M2_SAVED=""
m2_seed() {
  [ -n "${T2_M2_REPO:-}" ] && [ -z "$M2_SEEDED" ] || return 0
  M2_SEEDED=1
  local dir=${T2_M2_REPO%/}
  # A local save interrupted between its two renames left the repository only as the old sibling: take it back.
  if [ ! -e "$dir" ] && [ -d "$dir.t2-old" ]; then mv "$dir.t2-old" "$dir" || true; fi
  if mkdir -p "$dir" && docker exec "$CTR" mkdir -p "$M2_GUEST" \
     && docker cp "$dir/." "$CTR:$M2_GUEST/" >> "$OUT/t2.log" 2>&1; then
    log "Maven repository seeded from $dir ($(du -sh "$dir" | cut -f1))"
    return 0
  fi
  # Never build on a half-copied repository: clear it, and let Maven download what it needs.
  docker exec "$CTR" rm -rf "$M2_GUEST" >> "$OUT/t2.log" 2>&1 \
    || die "could not seed the Maven repository from $dir, nor clear the partial copy in $CTR"
  log "WARN could not seed the Maven repository from $dir (see $OUT/t2.log): the guest downloads everything"
}

# m2_rm DIR...: remove the rig's own scratch copies, which may hold directories docker cp made read-only.
m2_rm() {
  chmod -R u+rwX "$@" >> "$OUT/t2.log" 2>&1 || true
  rm -rf "$@"
}

# m2_save_or_warn: what the scenarios call; a save that fails is a WARN, never a failed run.
m2_save_or_warn() { m2_save || log "WARN the Maven repository was not saved; $T2_M2_REPO is left as it was"; }

# m2_save: once per run, from the current container, after a converged install. The guest's repository is copied into
# a fresh sibling directory and made writable for this user (docker cp keeps the guest's modes, and the cleanup, the
# next save and actions/cache's restore all write in it). Then it is cleaned of what is no cache (records of failed
# lookups, which Maven would not retry, and the temp files of downloads a kill cut short: *.part and *.part.lock from
# Maven 3.8's resolver, <file>.<number>.tmp from Maven 3.9's), checked to hold jars, and only then swapped in.
# Returns non-zero, with $T2_M2_REPO and no marker, on any failure; callers treat that as a WARN, never a failed run.
m2_save() {
  [ -n "${T2_M2_REPO:-}" ] && [ -z "$M2_SAVED" ] && [ -n "$CTR" ] || return 0
  M2_SAVED=1
  local dir=${T2_M2_REPO%/} new old
  new="$dir.t2-new"; old="$dir.t2-old"   # siblings, on the same filesystem: the swap is two renames
  rm -f "$dir.t2-saved"
  if [ "${T2_M2_SAVE:-1}" = 0 ]; then log "Maven repository not saved (T2_M2_SAVE=0)"; return 0; fi
  if ! m2_rm "$new" "$old"; then log "WARN could not remove $new or $old"; return 1; fi
  if ! { mkdir -p "$new" \
         && docker cp "$CTR:$M2_GUEST/." "$new/" >> "$OUT/t2.log" 2>&1 \
         && chmod -R u+rwX "$new" >> "$OUT/t2.log" 2>&1 \
         && find "$new" -type f \( -name '*.lastUpdated' -o -name resolver-status.properties \
              -o -name '*.part' -o -name '*.part.lock' -o -regextype posix-extended -regex '.*\.[0-9]+\.tmp' \) \
              -delete >> "$OUT/t2.log" 2>&1; }; then
    m2_rm "$new" || true
    log "WARN could not copy the Maven repository out of $CTR and clean it (see $OUT/t2.log)"
    return 1
  fi
  if [ -z "$(find "$new" -type f -name '*.jar' -print -quit)" ]; then
    m2_rm "$new" || true
    log "WARN the Maven repository in $CTR holds no jars: did the build use another one?"
    return 1
  fi
  if [ -e "$dir" ] && ! mv "$dir" "$old"; then m2_rm "$new" || true; return 1; fi
  if ! mv "$new" "$dir"; then
    [ ! -e "$old" ] || mv "$old" "$dir" || true
    m2_rm "$new" || true
    return 1
  fi
  m2_rm "$old" || true
  touch "$dir.t2-saved" || return 1
  log "Maven repository saved to $dir ($(du -sh "$dir" | cut -f1))"
}

remove_container() {
  local name=$1
  docker rm -f "$name" > /dev/null 2>&1 || true
}

guest() { docker exec -e T2_BASE_URL="$T2_BASE_URL" -e T2_HTTP_PORT="$T2_HTTP_PORT" "$CTR" bash /t2/guest.sh "$@"; }

# collect LABEL: the guest's logs, journals and state into $OUT/<LABEL>/.
collect() {
  local d="$OUT/$1"
  mkdir -p "$d"
  docker exec "$CTR" bash /t2/guest.sh collect "/t2/collect" > /dev/null 2>&1 || true
  docker cp "$CTR:/t2/collect/." "$d/" > /dev/null 2>&1 || true
  docker exec "$CTR" rm -rf /t2/collect > /dev/null 2>&1 || true
  log "logs of $CTR saved to $d"
}

# --- the repo, as a user gets it -------------------------------------------------------------------------------------
# make_bundle FROM_SHA TO_SHA: a git bundle with the two refs under test and the tags reachable from them (so
# `git describe`, which the installers use to read the version, sees what a clone of the real repo sees).
make_bundle() {
  local from=$1 to=$2 src="$WORK/src.git" t
  local -a refs=("$to:refs/heads/main")
  [ -z "$from" ] || refs+=("$from:refs/heads/t2-from")
  while IFS= read -r t; do refs+=("refs/tags/$t:refs/tags/$t"); done < <(
    { git -C "$REPO" tag --merged "$to"; [ -z "$from" ] || git -C "$REPO" tag --merged "$from"; } | sort -u)
  git -c init.defaultBranch=main init -q --bare "$src"
  git -C "$src" symbolic-ref HEAD refs/heads/main
  git -C "$REPO" -c core.hooksPath=/dev/null push -q --no-verify "$src" "${refs[@]}" 2>> "$OUT/t2.log"
  git -C "$src" bundle create -q "$WORK/repo.bundle" --all 2>> "$OUT/t2.log"
  log "bundle: $(du -h "$WORK/repo.bundle" | cut -f1), main=${to:0:12}${from:+, from=${from:0:12}}"
}

prepare_checkout() {   # prepare_checkout SHA
  docker cp "$WORK/repo.bundle" "$CTR:/t2/repo.bundle" > /dev/null
  docker exec "$CTR" chmod 644 /t2/repo.bundle
  guest clone "$T2_ORIGIN_URL"
  guest checkout "$1" | while IFS= read -r l; do log "$l"; done
}

# run_install LABEL [KILL_POINT]: the documented install command in the guest; its output lands in $OUT/LABEL.out.
# Returns the installer's exit code (0 after a kill: the kill point itself succeeded). With OMIT_PORT=1 / OMIT_BASE_URL=1
# the command leaves HTTP_PORT / BASE_URL out, as a re-run or upgrade may: the installer must keep the port and the base
# URL the install has. INSTALL_GITHUB_REPO / INSTALL_GITHUB_TOKEN, when set, are passed as GITHUB_REPO / GITHUB_TOKEN.
# REPLACE_DATA (yes: Erase), when set, is passed as it is. MDMESH_ALLOW_HTTP=1 is passed too (the rig's base URL is
# http://), except with ALLOW_HTTP=0.
run_install() {
  local label=$1 point=${2:-} rc=0 t0 port=$T2_HTTP_PORT url=$T2_BASE_URL shown=""
  local -a gh=()
  [ "${OMIT_PORT:-0}" != 1 ] || port=""
  [ "${OMIT_BASE_URL:-0}" != 1 ] || url=""
  [ "${ALLOW_HTTP:-1}" != 1 ] || shown+="MDMESH_ALLOW_HTTP=1 "
  if [ -n "${INSTALL_GITHUB_REPO+x}" ]; then gh+=(-e "T2_GITHUB_REPO=$INSTALL_GITHUB_REPO"); shown+="GITHUB_REPO=$INSTALL_GITHUB_REPO "; fi
  if [ -n "${INSTALL_GITHUB_TOKEN+x}" ]; then gh+=(-e "T2_GITHUB_TOKEN=$INSTALL_GITHUB_TOKEN"); shown+="GITHUB_TOKEN=… "; fi
  [ -z "${REPLACE_DATA:-}" ] || shown+="REPLACE_DATA=$REPLACE_DATA "
  t0=$(date +%s)
  log "install [$label]${point:+ (kill at $point)}: sudo ${url:+BASE_URL=$url }${port:+HTTP_PORT=$port }${shown}./setup.sh --native -y"
  # Bounded: a hung install must end in a failure with logs, not run into the CI job timeout.
  timeout "${T2_STEP_TIMEOUT:-3600}" docker exec -e T2_BASE_URL="$url" -e T2_HTTP_PORT="$port" \
    -e T2_ALLOW_HTTP="${ALLOW_HTTP:-1}" -e T2_REPLACE_DATA="${REPLACE_DATA:-}" "${gh[@]}" "$CTR" \
    bash /t2/guest.sh install "/t2/out/$label.out" ${point:+"$point"} > "$OUT/$label.result" 2>&1 || rc=$?
  [ "$rc" -ne 124 ] || echo "T2 install timed out after ${T2_STEP_TIMEOUT:-3600}s" >> "$OUT/$label.result"
  docker cp "$CTR:/t2/out/$label.out" "$OUT/$label.out" > /dev/null 2>&1 || true
  guest install-log > "$OUT/$label.install-log" 2>/dev/null || true   # before the next run marks the log
  while IFS= read -r l; do log "  $l"; done < "$OUT/$label.result"
  log "install [$label] rc=$rc in $(( ($(date +%s) - t0) / 60 ))m$(( ($(date +%s) - t0) % 60 ))s"
  return "$rc"
}

# run_update LABEL [SUB]: the documented update in the guest (guest.sh update, or SUB: update-locked, with run.sh's
# SET_REPO, the updater setting the install has); its output lands in $OUT/LABEL.out. Returns its exit code.
run_update() {
  local label=$1 sub=${2:-update} rc=0 t0
  t0=$(date +%s)
  log "update [$label]: sudo ./setup.sh --update --native (no -y, stdin closed)${2:+ ($sub)}"
  timeout "${T2_STEP_TIMEOUT:-3600}" docker exec "$CTR" bash /t2/guest.sh "$sub" "/t2/out/$label.out" "$SET_REPO" \
    > "$OUT/$label.result" 2>&1 || rc=$?
  [ "$rc" -ne 124 ] || echo "T2 update timed out after ${T2_STEP_TIMEOUT:-3600}s" >> "$OUT/$label.result"
  docker cp "$CTR:/t2/out/$label.out" "$OUT/$label.out" > /dev/null 2>&1 || true
  guest install-log > "$OUT/$label.install-log" 2>/dev/null || true   # before the next run marks the log
  while IFS= read -r l; do log "  $l"; done < "$OUT/$label.result"
  log "update [$label] rc=$rc in $(( ($(date +%s) - t0) / 60 ))m$(( ($(date +%s) - t0) % 60 ))s"
  return "$rc"
}

# --- API helpers (curl + python3 on the host, like scripts/agent-v1-e2e.sh) ------------------------------------------
md5u() { printf '%s' "$1" | md5sum | awk '{print toupper($1)}'; }
# api METHOD PATH [JSON] [extra curl args...]: the JSON reply (empty on a transport error).
api() {
  local m=$1 p=$2 body=${3:-}
  shift 3 2>/dev/null || shift $#
  if [ -n "$body" ]; then
    printf '%s' "$body" | curl -s -m 30 -X "$m" -H 'Content-Type: application/json' --data-binary @- "$@" "$API$p" || true
  else
    curl -s -m 30 -X "$m" "$@" "$API$p" || true
  fi
}
jq_py() { python3 -c "import sys,json
try: d=json.load(sys.stdin)
except Exception: print('(not json)'); sys.exit(0)
print($1)"; }

http_code() { curl -s -o /dev/null -m 15 -w '%{http_code}' "$API$1" || true; }

wait_api() {   # wait_api SECONDS: until /rest/public/name answers 200
  local i
  for i in $(seq 1 "$1"); do [ "$(http_code /rest/public/name)" = 200 ] && return 0; sleep 1; done
  return 1
}

# first_login TEMP_PW: what the admin does on first sign-in: log in with the temporary password the installer printed,
# then set ADMIN_PW with the reset token the login returns (the console's Set Password call; scripts/dev-seed.sh does
# the same).
first_login() {
  local temp=$1 token
  token=$(api POST /rest/public/auth/login "{\"login\":\"admin\",\"password\":\"$(md5u "$temp")\"}" \
          | jq_py "(d.get('data') or {}).get('passwordResetToken') or '' if d.get('status')=='OK' and (d.get('data') or {}).get('passwordReset') else ''")
  check "first login with the printed temporary password asks for a new one" "$([ -n "$token" ] && echo yes || echo no)" yes
  [ -n "$token" ] || return 1
  check "admin password set through the first-login reset" \
    "$(api POST /rest/public/passwordReset/reset "{\"passwordResetToken\":\"$token\",\"newPassword\":\"$(md5u "$ADMIN_PW")\"}" | jq_py "d.get('status')")" OK
}

admin_login_ok() {
  api POST /rest/public/auth/login "{\"login\":\"admin\",\"password\":\"$(md5u "$ADMIN_PW")\"}" \
    | jq_py "str(d.get('status'))+':'+str((d.get('data') or {}).get('passwordReset'))"
}

# check_update_lock [WHEN]: the update lock (supervisor/updater.sh) is the checkout owner's, though setup.sh ran as root
# and made it, and no process keeps it once the run is over (a daemon the run started with it would refuse every later
# ./setup.sh).
check_update_lock() {
  check "the update lock is the checkout owner's, 644, and free${1:+ $1}" "$(guest update-lock)" "t2user:t2user 644 free"
}

# --- the reusable check step -----------------------------------------------------------------------------------------
# check_install LABEL REF: everything an install or upgrade must leave behind, on the version REF.
#   - the server unit (and the supervisor unit, when the version installs one) is active;
#   - what Tomcat serves is the checkout's own build (so a stale deploy cannot pass as the new version);
#   - initialized.txt (the server's own completion marker) says OK; /rest/public/name answers 200;
#   - scripts/agent-v1-e2e.sh OF THAT VERSION passes against the container (FAIL=0).
check_install() {
  local label=$1 ref=$2 u e2e res
  log "checks [$label] on $(git -C "$REPO" describe --tags --always "$ref" 2>/dev/null || echo "$ref")"
  wait_api 120 || true
  while IFS='=' read -r u res; do check "systemctl is-active $u" "$res" active; done < <(guest units)
  check "mdmesh-server unit installed" "$(guest units | grep -c '^mdmesh-server=')" 1
  check "Tomcat on port $T2_HTTP_PORT (server.xml connector, listening)" "$(guest port)" "$T2_HTTP_PORT listening"
  check "Tomcat serves this checkout's build (server WAR + console)" "$(guest deployed)" match
  check "initialized.txt says OK" "$(guest initialized | head -n 1 | cut -c1-2)" OK
  # CVE-2026-114938 (OpenJDK): a version whose installer sets -XX:-UseBASE64Intrinsics runs the server with it.
  # Not `grep -q`: its early exit would SIGPIPE git show and, under pipefail, skip the check.
  if git -C "$REPO" show "$ref:install/install-native.sh" 2>/dev/null | grep -- '-XX:-UseBASE64Intrinsics' > /dev/null; then
    check "server JVM runs with -XX:-UseBASE64Intrinsics" "$(guest base64-flag)" "false {command line}"
  fi
  # The code under test runs its image's Tomcat, and the rewrite rule works (a rollback checks the Tomcat it leaves itself).
  if [ "$ref" = "$TO_SHA" ]; then
    check_tomcat
    check "rewrite rule: a console deep link 200, /healthz 404" "$(http_code /devices) $(http_code /healthz)" "200 404"
    check "Tomcat's error pages leave out its version (one valve in server.xml)" \
      "$(guest error-valves) $("$REPO/scripts/tomcat-error-pages.sh" "$API" || true)" "1 ok"
  fi
  check "GET /rest/public/name" "$(http_code /rest/public/name)" 200
  if git -C "$REPO" cat-file -e "$ref:supervisor/updater.sh" 2>/dev/null; then check_update_lock; fi
  check "admin can sign in (status:passwordReset)" "$(admin_login_ok)" "OK:False"
  e2e="$WORK/e2e-$label.sh"
  if git -C "$REPO" show "$ref:scripts/agent-v1-e2e.sh" > "$e2e" 2>/dev/null; then
    ADMIN_PW="$ADMIN_PW" bash "$e2e" "$API" > "$OUT/$label.e2e.log" 2>&1 || true
    res=$(sed -n 's/^===== RESULT: \(PASS=[0-9]* FAIL=[0-9]*\) =====$/\1/p' "$OUT/$label.e2e.log")
    log "  e2e (that version's scripts/agent-v1-e2e.sh): ${res:-no RESULT line}"
    check "agent-v1-e2e FAIL=0" "$(printf '%s' "$res" | sed -n 's/.*FAIL=\([0-9]*\).*/\1/p')" 0
    E2E_RESULT="$res"
  else
    log "  SKIP e2e: $ref has no scripts/agent-v1-e2e.sh"
    # shellcheck disable=SC2034  # read by run.sh
    E2E_RESULT="skipped (none in $ref)"
  fi
}

# tomcat_tag REF: the Tomcat version of REF's server image; tomcat_pin REF: the one REF's native installer pins.
tomcat_tag() { "$REPO/scripts/tomcat-pin.sh" "$1" | cut -d' ' -f1; }
tomcat_pin() { "$REPO/scripts/tomcat-pin.sh" "$1" | cut -d' ' -f2; }
check_tomcat() {
  check "Tomcat $(tomcat_tag "$TO_SHA"), the service user's, temp/ work/ webapps/ROOT only, no copy left" \
    "$(guest tomcat)" "$(tomcat_tag "$TO_SHA") mdmesh temp,webapps/ROOT,work"
}
# rerun LABEL WHAT: the installer again over the install, keeping its port and base URL: it exits 0 and passes the checks.
rerun() {
  local rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 run_install "$1" || rc=$?
  check "the run after $2 exits 0" "$rc" 0; check_install "$1" "$TO_SHA"
}
plant_extras() { guest plant-extras; guest extras > "$OUT/extras.before"; }
extras_kept() { check "an operator's Tomcat files kept by $1 (owner, md5)" "$(guest extras)" "$(cat "$OUT/extras.before")"; }

# --- continuity across an upgrade ------------------------------------------------------------------------------------
# continuity_before: enroll a device through /agent/v1 (as scripts/agent-v1-e2e.sh does) and record its credentials,
# the secrets the installer must carry over and the data counts. Written to $OUT/continuity.before.
continuity_before() {
  local cj tok enr
  cj=$(mktemp)
  log "continuity: enrolling a device before the upgrade"
  api POST /rest/public/auth/login "{\"login\":\"admin\",\"password\":\"$(md5u "$ADMIN_PW")\"}" -c "$cj" > /dev/null
  tok=$(api POST /rest/private/agent/v1/token "" -b "$cj" | jq_py "d['data']['token']")
  rm -f "$cj"
  enr=$(api POST /rest/public/agent/v1/enroll "{\"enrollToken\":\"$tok\",\"agent\":{\"version\":\"0.1.0\",\"package\":\"com.mdmesh.agent\"},\"device\":{\"androidSdkInt\":34,\"isDeviceOwner\":true},\"capabilities\":{\"policy\":[\"wifi\"],\"appManagement\":[],\"remoteControl\":{\"tier\":\"none\"},\"oem\":{\"vendor\":\"t2\",\"knox\":false}}}")
  DEV_ID=$(printf '%s' "$enr" | jq_py "d['data']['deviceId']")
  DEV_SECRET=$(printf '%s' "$enr" | jq_py "d['data']['deviceSecret']")
  check "continuity device enrolled" "$(printf '%s' "$enr" | jq_py "d.get('status')")" OK
  check "continuity device checks in (before)" "$(checkin_status)" OK
  {
    echo "DEV_ID=$DEV_ID"; echo "DEV_SECRET=$DEV_SECRET"
    guest secrets; guest counts
  } > "$OUT/continuity.before"
  log "  recorded: $(grep -v '^DEV_SECRET' "$OUT/continuity.before" | tr '\n' ' ')"
}

checkin_status() {
  api POST /rest/public/agent/v1/checkin "{\"deviceId\":\"$DEV_ID\",\"capabilities\":{\"policy\":[\"wifi\"]}}" \
    -H "Authorization: Bearer $DEV_SECRET" | jq_py "str(d.get('status'))+('' if d.get('status')=='OK' else ':'+str(d.get('message')))"
}

# continuity_after LABEL: the same device checks in with its ORIGINAL secret; secrets and counts are unchanged; admin
# still signs in. Must run BEFORE that version's e2e suite (it enrolls a device and creates/deletes a configuration).
continuity_after() {
  local label=$1 k v now
  log "continuity [$label]"
  wait_api 120 || true
  DEV_ID=$(sed -n 's/^DEV_ID=//p' "$OUT/continuity.before"); DEV_SECRET=$(sed -n 's/^DEV_SECRET=//p' "$OUT/continuity.before")
  check "device enrolled before the upgrade checks in with its original secret" "$(checkin_status)" OK
  check "admin still signs in with its password (status:passwordReset)" "$(admin_login_ok)" "OK:False"
  now=$( { guest secrets; guest counts; } )
  printf '%s\n' "$now" > "$OUT/$label.continuity.after"
  for k in hash.secret jwt.secretkey; do
    v=$(sed -n "s/^$k=//p" "$OUT/continuity.before")
    if [ "$v" = none ]; then
      log "  INFO $k: none before (that version did not write one); now $(printf '%s\n' "$now" | sed -n "s/^$k=//p")"
    else
      check "$k unchanged" "$(printf '%s\n' "$now" | sed -n "s/^$k=//p")" "$v"
    fi
  done
  check "configuration/device/user counts unchanged" "$(printf '%s\n' "$now" | grep '^configurations=')" \
    "$(grep '^configurations=' "$OUT/continuity.before")"
}
