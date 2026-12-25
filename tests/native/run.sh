#!/usr/bin/env bash
# T2 native rig: install and upgrade MDMesh NATIVELY (DEPLOY.md Option C, no Docker for MDMesh itself) inside a
# throwaway systemd container that looks like a fresh VPS, with the documented commands, then check the result.
#
# Usage: tests/native/run.sh <distro> <scenario>
#   distro:   debian-12 | debian-13 | ubuntu-24.04
#   scenario: fresh    the code under test (T2_TO_REF) on a clean host
#             upgrade  T2_FROM_REF (the last release) installed with GITHUB_REPO (and a dummy GITHUB_TOKEN put in its
#                      supervisor.env, which GitHub refuses), then T2_TO_REF over it (`git pull` + the same command,
#                      without HTTP_PORT, BASE_URL, GITHUB_REPO or GITHUB_TOKEN:
#                      the upgrade must keep the port, the base URL and the updater settings the install has). First
#                      offline, when it moves Tomcat: it must stop, changing nothing. So must a failing pg_dump, with
#                      Keep and with Erase. Then a half Tomcat swap is redone, and last an Erase dumps, then replaces
#             killed   the same upgrade, SIGKILLed at each kill point (tests/native/lib/guest.sh), then re-run: it must
#                      converge, keep the same settings and pass every check (the re-run also leaves HTTP_PORT and
#                      BASE_URL out). Killed before the first write, the old release must still start; killed in the
#                      deploy, a re-run whose dump fails must leave the server stopped
#             update   the code under test installed, then `sudo ./setup.sh --update --native` over it as a user runs
#                      it, without -y (stdin closed: a question stops it): it must ask nothing, say it is an update and
#                      keep the port, the base URL, the data, the settings for new devices and the updater settings.
#                      The release it finds is the code under test as v99.0.0, from a local origin, signed with a
#                      throwaway key (guest.sh update-release)
#                      Before it, the same update while another updater holds the install's update lock must stop and
#                      change nothing
#             update-resumed  the same update after one that stopped halfway: the clone already on v99.0.0 (as an older
#                      setup.sh's --update leaves it) and "no" answered to the installer's question, which must leave
#                      the install as it was and say so. The update then names the release the install runs, not the
#                      clone's ("A → 99.0.0", never "99.0.0 → 99.0.0"). Its v99.0.0 carries the rig's release key
#                      (a clone on it verifies the release with its own key), so its agent APK is not verified
#             rollback the code under test, then T2_FROM_REF's installer over it: it must keep data, settings, Tomcat
#             nosystemd  the code under test on a host without systemd, first with PostgreSQL stopped (nothing starts
#                      it there), then read-only, then with template1 busy: each install must stop and say why on
#                      screen. Then the install and a re-run: the installer starts Tomcat itself, and Tomcat must not
#                      keep the update lock it holds or the run's screen output
#
# Environment (optional unless said):
#   T2_FROM_REF   the release to upgrade from (required by upgrade, killed and rollback). CI passes the latest release.
#   T2_TO_REF     the code under test (default HEAD)
#   T2_KILL_POINTS  comma-separated kill points for `killed` (default: all; `bash tests/native/lib/guest.sh kill-points`)
#   T2_OUT        where logs and results go (default ${TMPDIR:-/tmp}/mdmesh-t2); each run writes <T2_OUT>/<container name>/
#   T2_CACHE=1    share Maven/npm download caches between runs (named Docker volumes mdmesh-t2-cache-m2/-npm)
#   T2_M2_REPO    a dedicated host directory holding a Maven repository (the rig rewrites it: never a real ~/.m2):
#                 copied (not mounted) into the first container as root's ~/.m2/repository before any install, and
#                 replaced by the guest's repository after a converged install, which also writes <dir>.t2-saved
#                 (CI keeps the directory with actions/cache, so a warm guest rarely needs Maven Central).
#                 Best-effort both ways (tests/native/lib/host.sh)
#   T2_M2_SAVE=0  with T2_M2_REPO: seed, but never save (CI: the directory came from an exact cache hit)
#   T2_STRICT=1   build an upgrade's image without the workarounds its from-ref installer needs
#                 (see tests/native/Dockerfile, layer 3)
#   T2_HTTP_PORT  the port given to the installer (default 9090); T2_BASE_URL its public URL (default http://mdm.t2.test:<port>)
#   T2_ORIGIN_URL the clone's origin (default the real repo: the installer reads releases and the agent APK from it)
#   T2_MEMORY     the container's memory limit (default 6g); T2_MIN_FREE_GB free space required to start (default 8)
#   T2_STEP_TIMEOUT  seconds one installer run may take (default 3600)
#   MDMESH_TEST_UBUNTU_MIRROR  an Ubuntu archive mirror the ubuntu-24.04 guest's apt uses instead of archive.ubuntu.com
#                 and security.ubuntu.com (default none). Of several, separated by spaces, the fastest when the image
#                 is built (tests/lib/pick-ubuntu-mirror.sh)
#
# Needs: docker (cgroup v2 host), git, curl, python3, md5sum. Every container and image it creates is named
# mdmesh-t2-<distro>-<scenario>-<random>[...] and removed on exit, whatever happens; nothing else is touched (but
# T2_M2_REPO, when set), and no host path is mounted into a container.
set -euo pipefail
unset CDPATH
HERE=$(cd -P -- "$(dirname -- "$0")" && pwd)
REPO=$(cd -P -- "$HERE/../.." && pwd)

usage() { sed -n '/^# Usage:/,/^# Needs:/p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }
DISTRO=${1:-}; SCENARIO=${2:-}
if [ -z "$DISTRO" ] || [ -z "$SCENARIO" ]; then usage; fi
case "$SCENARIO" in fresh|upgrade|killed|update|update-resumed|rollback|nosystemd) ;; *) usage ;; esac

T2_FROM_REF=${T2_FROM_REF:-}
T2_TO_REF=${T2_TO_REF:-HEAD}
T2_ORIGIN_URL=${T2_ORIGIN_URL:-https://github.com/MDMesh-app/MDMesh.git}
RAND=$(python3 -c 'import secrets; print(secrets.token_hex(3))')
NAME="mdmesh-t2-$DISTRO-$SCENARIO-$RAND"
IMAGE="mdmesh-t2-$DISTRO:$SCENARIO-$RAND"
SNAPSHOT="mdmesh-t2-$DISTRO:$SCENARIO-$RAND-snapshot"
OUT="${T2_OUT:-${TMPDIR:-/tmp}/mdmesh-t2}/$NAME"
mkdir -p "$OUT"
: > "$OUT/results.tsv"
WORK=$(mktemp -d)
CONTAINERS=(); IMAGES=(); CTR=""; COLLECTED=""
ADMIN_PW=$(python3 -c 'import secrets; print(secrets.token_hex(16))')   # what the "admin" sets at first login
LOG_TAG="$DISTRO/$SCENARIO"

# shellcheck source=tests/native/lib/host.sh
. "$HERE/lib/host.sh"

cleanup() {
  local rc=$? c i
  trap - EXIT INT TERM
  if [ "$rc" -ne 0 ] && [ -n "$CTR" ] && [ "$COLLECTED" != "$CTR" ] && docker inspect "$CTR" > /dev/null 2>&1; then
    collect "failure-$CTR" || true
  fi
  for c in "${CONTAINERS[@]}"; do remove_container "$c"; done
  for i in "${IMAGES[@]}"; do docker rmi "$i" > /dev/null 2>&1 || true; done   # by exact tag only
  rm -rf "$WORK"
  log "cleaned up: removed ${#CONTAINERS[@]} container(s) and ${#IMAGES[@]} image tag(s) of this run; results in $OUT"
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

command -v docker > /dev/null || die "docker is required"
for c in git curl python3 md5sum; do command -v "$c" > /dev/null || die "$c is required"; done
TO_SHA=$(git -C "$REPO" rev-parse --verify "$T2_TO_REF^{commit}") || die "T2_TO_REF=$T2_TO_REF is not a commit here"
FROM_SHA=""
if [ "$SCENARIO" = upgrade ] || [ "$SCENARIO" = killed ] || [ "$SCENARIO" = rollback ]; then
  [ -n "$T2_FROM_REF" ] || die "set T2_FROM_REF to the release to start from (the latest: gh release view --json tagName)"
  FROM_SHA=$(git -C "$REPO" rev-parse --verify "$T2_FROM_REF^{commit}") \
    || die "T2_FROM_REF=$T2_FROM_REF is not a commit here (fetch the release tags: git fetch --tags origin)"
fi
T0=$(date +%s)
minutes() { echo "$(( ($(date +%s) - $1 + 30) / 60 ))"; }
log "run $NAME: $SCENARIO on $DISTRO; to=$T2_TO_REF (${TO_SHA:0:12})${FROM_SHA:+ from=$T2_FROM_REF (${FROM_SHA:0:12})}; logs in $OUT"

distro_setup "$DISTRO"
IMAGES+=("$IMAGE")
build_image
make_bundle "$FROM_SHA" "$TO_SHA"

# install_and_sign_in LABEL REF: the documented install of REF on the current container, the admin's first sign-in,
# then the check step. Fatal when the install itself fails (nothing after it would mean anything).
install_and_sign_in() {
  local label=$1 ref=$2 temp
  run_install "$label" \
    || die "the $label install failed: $(grep -m1 '✗' "$OUT/$label.out" | sed 's/^ *//') (see $OUT/$label.out)"
  # Counted before the check step's e2e enrolls devices of its own.
  [ "$label" != fresh ] || check "a fresh install has no devices" "$(guest counts | sed -n 's/.* devices=\([0-9]*\) .*/\1/p')" 0
  temp=$(guest admin-temp-password "/t2/out/$label.out")
  [ -n "$temp" ] || die "the $label install printed no temporary admin password (see $OUT/$label.out)"
  first_login "$temp" || die "the admin's first sign-in failed"
  check_install "$label" "$ref"
}

# Updater settings an upgrade (and a killed upgrade's re-run) must keep. The repo is the origin's in other letter case
# (GitHub ignores case, so release fetches still work, and it differs from the origin the installer would follow). The
# token is a dummy in GitHub's characters, put into supervisor.env after the install (guest.sh set-token says why):
# GitHub refuses it (401), and the installer must say so and fetch the release without it.
origin_repo=$(printf '%s' "$T2_ORIGIN_URL" | sed -E 's#(git@|https?://)[^/:]+[/:]##; s#\.git$##')
SET_REPO=${origin_repo,,}; [ "$SET_REPO" != "$origin_repo" ] || SET_REPO=${origin_repo^^}
SET_TOKEN="t2_dummy_token_$RAND"
SET_PROXY="192.0.2.10,192.0.2.11"   # proxy.addresses, added to ROOT.xml by hand as docs/OPERATIONS.md says

# install_with_settings LABEL REF: install_and_sign_in with GITHUB_REPO=SET_REPO, then SET_TOKEN in its supervisor.env;
# the settings are recorded in $OUT/settings.before.
install_with_settings() {
  INSTALL_GITHUB_REPO=$SET_REPO install_and_sign_in "$1" "$2"
  guest set-token "$SET_TOKEN"
  guest set-proxy "$SET_PROXY"
  guest settings > "$OUT/settings.before"
  log "  settings: $(tr '\n' ' ' < "$OUT/settings.before")"
  check "the $1 install wrote GITHUB_REPO" "$(sed -n 's/^GITHUB_REPO=//p' "$OUT/settings.before")" "$SET_REPO"
  check "the $1 install wrote base.url" "$(sed -n 's/^base.url=//p' "$OUT/settings.before")" "$T2_BASE_URL"
  check "proxy.addresses set in ROOT.xml" "$(sed -n 's/^proxy.addresses=//p' "$OUT/settings.before")" "$SET_PROXY"
  check "GITHUB_TOKEN set in supervisor.env" "$(sed -n 's/^GITHUB_TOKEN=//p' "$OUT/settings.before")" \
    "$(printf '%s' "$SET_TOKEN" | sha256sum | cut -c1-16)"
}

# settings_kept LABEL: after the run LABEL, base.url, proxy.addresses, GITHUB_REPO and GITHUB_TOKEN are what they were
# before, the repo is marked as a setting, supervisor.env is root-only in /etc/mdmesh, and that run fetched the release
# APK (without the refused token, which it reported when it had read it in time; apk_fetch_check in lib/host.sh, which
# skips the fetch check with a WARN when GitHub's rate limit or its asset CDN stopped it).
settings_kept() {
  local label=$1 k
  guest settings > "$OUT/$label.settings"
  for k in base.url proxy.addresses GITHUB_REPO GITHUB_TOKEN; do
    check "$k kept by $label" "$(sed -n "s/^$k=//p" "$OUT/$label.settings")" "$(sed -n "s/^$k=//p" "$OUT/settings.before")"
  done
  check "GITHUB_REPO_FROM=setting after $label" "$(sed -n 's/^GITHUB_REPO_FROM=//p' "$OUT/$label.settings")" setting
  check "supervisor.env in /etc/mdmesh, root-only, after $label" "$(sed -n 's/^supervisor.env=//p' "$OUT/$label.settings")" "root:root 600"
  check "installed-version in /etc/mdmesh, root-only, after $label" "$(sed -n 's/^installed-version=//p' "$OUT/$label.settings")" "root:root 600"
  if [ "${rel_key:-}" = rig-key ] && [ "$label" = update ]; then
    log "  SKIP $label fetched and verified the release APK: the release carries the rig's key, not the one GitHub's APK is signed with"
  else
    apk_fetch_check "$label"
  fi
  if grep -q 'GitHub refused GITHUB_TOKEN' "$OUT/$label.out"; then log "  INFO $label reported the refused token"; fi
}

case "$SCENARIO" in
  fresh)
    start_container "$NAME" "$IMAGE"
    prepare_checkout "$TO_SHA"
    # A new http:// base URL stops the install, saying why, unless MDMESH_ALLOW_HTTP=1 (the rig's default, below).
    if [ "${T2_BASE_URL%%://*}" = http ]; then
      rc=0; ALLOW_HTTP=0 run_install http-refused || rc=$?
      check "a new http:// base URL without MDMESH_ALLOW_HTTP=1 stops the install" "$([ "$rc" = 0 ] && echo went-on || echo stopped)" stopped
      check "it says why on screen" "$(grep -qF "Android 9 and later phones can't enroll" "$OUT/http-refused.out" && echo yes || echo no)" yes
    fi
    install_and_sign_in fresh "$TO_SHA"
    check "a fresh install creates new devices, in its first configuration" "$(guest new-devices)" "true 1"
    verdict=$([ "$CHECK_FAILS" -eq 0 ] && echo PASS || echo FAIL)
    result - "$verdict" "e2e ${E2E_RESULT}; $(minutes "$T0") min"
    ;;

  nosystemd)
    # The installer starts Tomcat with catalina.sh, a daemon: one that kept the run's update lock (fd 9) would refuse
    # every later ./setup.sh for as long as it runs. No admin sign-in or e2e here: check_install reads the units.
    start_container "$NAME" "$IMAGE" nosystemd
    prepare_checkout "$TO_SHA"
    # apt installs PostgreSQL, and nothing starts it: the install must stop at its Database step and say why on screen.
    rc=0; run_install pg-stopped || rc=$?
    check "the install with PostgreSQL stopped exits non-zero" "$([ "$rc" -ne 0 ] && echo yes || echo "no (rc=$rc)")" yes
    check "it says on screen that PostgreSQL isn't running" "$(on_screen pg-stopped "PostgreSQL isn't running: start it with pg_ctlcluster [0-9]+ main start, then re-run")" yes
    guest pg-start > "$OUT/pg-start.out" 2>&1 || die "could not start PostgreSQL (see $OUT/pg-start.out)"
    # A command that fails inside a step whose output goes to the install log (the role's CREATE USER, refused here)
    # must still show the abort and the error on screen.
    guest pg-read-only on
    rc=0; run_install pg-read-only || rc=$?
    guest pg-read-only off
    check "the install with PostgreSQL read-only exits non-zero" "$([ "$rc" -ne 0 ] && echo yes || echo "no (rc=$rc)")" yes
    check "it shows the abort on screen" "$(on_screen pg-read-only '✗ install aborted')" yes
    check "and the error from the log" "$(on_screen pg-read-only 'read-only transaction')" yes
    # The same inside a function (as_postgres): CREATE DATABASE, refused while a session holds template1.
    guest pg-hold-template on || die "could not hold template1"
    rc=0; run_install pg-template-busy || rc=$?
    guest pg-hold-template off
    check "the install with template1 busy exits non-zero" "$([ "$rc" -ne 0 ] && echo yes || echo "no (rc=$rc)")" yes
    check "it shows the abort on screen" "$(on_screen pg-template-busy '✗ install aborted')" yes
    check "and the error from the log" "$(on_screen pg-template-busy 'being accessed by other users')" yes
    for label in install rerun; do   # the re-run keeps the port and the base URL the install has
      omit=$([ "$label" = rerun ] && echo 1 || echo 0)
      # The re-run without MDMESH_ALLOW_HTTP=1 too: the install's own http:// base URL is kept.
      rc=0; OMIT_PORT=$omit OMIT_BASE_URL=$omit ALLOW_HTTP=$((1 - omit)) run_install "$label" || rc=$?
      check "the $label exits 0" "$rc" 0
      check "Tomcat answers after the $label" "$(wait_api 120 || true; http_code /rest/public/name)" 200
      check_update_lock "after the $label"
      check "no process keeps the $label's screen output open (Tomcat started without fd 3)" "$(guest out-holders "/t2/out/$label.out")" 0
    done
    result - "$([ "$CHECK_FAILS" -eq 0 ] && echo PASS || echo FAIL)" "$(minutes "$T0") min"
    ;;

  upgrade)
    start_container "$NAME" "$IMAGE"
    prepare_checkout "$FROM_SHA"
    install_with_settings "install-$T2_FROM_REF" "$FROM_SHA"
    before_e2e=$E2E_RESULT
    [ "$CHECK_FAILS" -eq 0 ] || die "the $T2_FROM_REF install failed its checks; not upgrading it"
    continuity_before
    plant_extras
    guest checkout "$TO_SHA" | while IFS= read -r l; do log "$l"; done
    # When the upgrade moves Tomcat: offline, it stops first; afterwards, a half-done swap (the release's jars back) heals.
    tc_moves=$([ "$(tomcat_pin "$FROM_SHA")" = "$(tomcat_pin "$TO_SHA")" ] || echo 1)
    if [ -n "$tc_moves" ]; then
      guest old-jars save
      guest block-apache on; rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 run_install offline || rc=$?; guest block-apache off
      check "offline, the upgrade stops before the database step and says so" \
        "$rc $(grep -c '▸ Database' "$OUT/offline.out") $(grep -c '✗ Downloading apache-tomcat-' "$OUT/offline.out")" "1 0 1"
      check "offline, the old release still answers and signs in" "$(http_code /rest/public/name) $(admin_login_ok)" "200 OK:False"
    fi
    # Two configurations whose names differ only in case and a space: the upgrade stops before it builds or stops
    # anything, listing them, and the old release still answers; with one deleted, it goes on. A release that has the
    # names' unique index refuses the second one: then the upgrade below goes on over the index, and checks it is there.
    dup=$(guest dup-config)
    if [ "$dup" != indexed ]; then
      rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 run_install names || rc=$?
      check "duplicate configuration names stop the upgrade before the build, listing them" \
        "$rc $(grep -c '▸ Building the server' "$OUT/names.out") $(grep -c "#$dup \"" "$OUT/names.out")" "1 0 1"
      check "with duplicate names, the old release still answers and signs in" "$(http_code /rest/public/name) $(admin_login_ok)" "200 OK:False"
      check "with duplicate names, the old server's database password still works" "$(guest db-login)" "ok"
      guest dup-config "$dup"
    fi
    # A failed database dump, with Keep and with Erase: the run stops before it writes or drops anything, and starts the
    # old server again.
    was=$(guest release-state); dumps=$(guest dumps)
    guest fail-dump on
    for replace in no yes; do
      rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 REPLACE_DATA=$replace run_install "dump-fails-$replace" || rc=$?
      check "a failed dump (REPLACE_DATA=$replace) stops the run, with nothing deployed or dropped" \
        "$rc $(grep -cE 'server \+ console deployed|Replacing the database' "$OUT/dump-fails-$replace.out" || true)" "1 0"
      check "it says so, and that the server is starting again" \
        "$(on_screen "dump-fails-$replace" 'backup failed') $(on_screen "dump-fails-$replace" 'mdmesh-server is starting again')" "yes yes"
      check "it leaves no dump, whole or half-written" "$(guest dumps)" "$dumps"
      wait_api 120 || true
      check "after it (REPLACE_DATA=$replace), the old release answers and signs in" "$(http_code /rest/public/name) $(admin_login_ok)" "200 OK:False"
      check "after it (REPLACE_DATA=$replace), the enrolled device checks in" "$(checkin_status)" OK
      check "after it (REPLACE_DATA=$replace), ROOT.xml, the trees and the version record are the old release's" "$(guest release-state)" "$was"
    done
    guest fail-dump off
    # Without HTTP_PORT, BASE_URL, GITHUB_REPO and GITHUB_TOKEN: the install is on T2_HTTP_PORT (not 8080), and the
    # upgrade must keep it, the base URL in ROOT.xml and the updater settings (-y never prompts).
    # Without MDMESH_ALLOW_HTTP=1 too: the install's own http:// base URL is kept.
    rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 ALLOW_HTTP=0 run_install upgrade || rc=$?
    check "the upgrade's installer exits 0" "$rc" 0
    check "the upgraded database keeps configuration names unique (its index)" "$(guest dup-config)" indexed
    settings_kept upgrade
    continuity_after upgrade
    check_install upgrade "$TO_SHA"
    extras_kept upgrade
    if [ -n "$tc_moves" ]; then guest old-jars restore; rerun half-swap "a half-done Tomcat swap"; fi
    # A version the service user can't read (a swap killed before the chown) or a missing file: the release is laid over
    # again. With bin/catalina.sh there, conf/ keeps its files; without it, the extraction never finished: conf/ is replaced.
    guest tc-break jar; rerun unreadable-jar "a swap killed before the chown"
    guest tc-break webxml; rerun webxml "losing conf/web.xml"
    check "conf/web.xml is back" "$(guest tc-files)" "bin/catalina.sh,conf/context.xml,conf/web.xml"
    extras_kept webxml
    guest tc-break conf; rerun partial-conf "losing bin/catalina.sh, conf/web.xml and conf/context.xml"
    check "the missing Tomcat files are back" "$(guest tc-files)" "bin/catalina.sh,conf/context.xml,conf/web.xml"
    # Erase, last: the data is dumped before it is dropped, and the install starts from an empty seed.
    rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 REPLACE_DATA=yes run_install erase || rc=$?
    check "the run with Erase exits 0" "$rc" 0
    check "Erase dumps first, then replaces the database" \
      "$(grep -oE 'pg_dump written|Replacing the database' "$OUT/erase.out" | paste -sd, -)" "pg_dump written,Replacing the database"
    check "Erase's dump holds the erased device" "$(guest dump-has "$DEV_ID")" yes
    check "after Erase, no device is left" "$(guest counts | grep -o 'devices=.*')" "devices=0 users=1"
    wait_api 120 || true
    first_login "$(guest admin-temp-password /t2/out/erase.out)" || true
    verdict=$([ "$CHECK_FAILS" -eq 0 ] && echo PASS || echo FAIL)
    result - "$verdict" "before: e2e $before_e2e; after: e2e ${E2E_RESULT}; $(minutes "$T0") min"
    ;;

  update|update-resumed)
    # The clone ends one commit past the code under test (the rig's release key), on its release; --update moves it to
    # v99.0.0, a separate commit holding the code under test, as a squash merge of it would be. (update-resumed: an
    # earlier update moved it there already and stopped at the installer's question.)
    start_container "$NAME" "$IMAGE"
    prepare_checkout "$TO_SHA"
    install_with_settings install "$TO_SHA"
    [ "$CHECK_FAILS" -eq 0 ] || die "the install failed its checks; not updating it"
    continuity_before
    # update-resumed: the clone is put ON the release, so the release must carry the key it is signed with (the rig's).
    rel_key=''; [ "$SCENARIO" != update-resumed ] || rel_key=rig-key
    guest update-release "$TO_SHA" 99.0.0 ${rel_key:+"$rel_key"} > "$OUT/update-release.out" 2>&1 \
      || die "could not make the v99.0.0 release: $(tail -n 1 "$OUT/update-release.out")"
    while IFS= read -r l; do log "$l"; done < "$OUT/update-release.out"
    rel_sha=$(sed -n 's/^release //p' "$OUT/update-release.out")
    # The release the install runs: what the installer records (installed-version), the code under test's release.
    from=$(git -C "$REPO" describe --tags --abbrev=0 --match 'v[0-9]*' "$TO_SHA" 2>/dev/null | sed 's/^v//' || true)
    check "the install records the release it runs" "$(docker exec "$CTR" cat /etc/mdmesh/installed-version)" "$from"
    if [ "$SCENARIO" = update-resumed ]; then
      [ -n "$from" ] || die "update-resumed needs the code under test on a release tag (fetch the tags: git fetch --tags origin)"
      guest move-clone 99.0.0 | while IFS= read -r l; do log "$l"; done
      rc=0; guest decline /t2/out/decline.out > "$OUT/decline.result" 2>&1 || rc=$?
      docker cp "$CTR:/t2/out/decline.out" "$OUT/decline.out" > /dev/null 2>&1 || true
      check "answering no stops the install" "$rc" 1
      check "answering no says the install is unchanged and the clone moved" \
        "$(grep -cF "The install is unchanged: this host still runs v${from}. This clone is on v99.0.0, newer than the install." "$OUT/decline.out" || true)" 1
      check "answering no leaves the record" "$(docker exec "$CTR" cat /etc/mdmesh/installed-version)" "$from"
    fi
    # While another updater holds the install's update lock, the update stops at once (75), says so and changes nothing:
    # the clone, the record and the running server stay as they are.
    install_state() { docker exec "$CTR" sh -c 'cat /etc/mdmesh/installed-version; systemctl show -p MainPID --value mdmesh-server; \
      runuser -u t2user -- git -C /home/t2user/MDMesh rev-parse HEAD' | paste -sd' '; }
    was=$(install_state)
    rc=0; run_update update-locked update-locked || rc=$?
    check "an update while another updater holds the lock stops (75) and says so" \
      "$rc $(grep -cF 'Another update, Roll back or ./setup.sh is running in this install; nothing was changed.' "$OUT/update-locked.out" || true)" "75 1"
    check "an update while another updater holds the lock changes nothing (record, server, clone)" "$(install_state)" "$was"
    # The update keeps the settings for new devices as the operator left them: only a fresh install chooses them.
    new_devices=$(guest new-devices)
    guest new-devices false NULL > /dev/null
    rc=0; run_update update || rc=$?
    check "the update exits 0" "$rc" 0
    check "the update keeps new devices off, with no configuration for them" "$(guest new-devices)" "false none"
    guest new-devices "${new_devices% *}" "${new_devices#* }" > /dev/null   # back, for the e2e suite's codes
    check "the update asks nothing" \
      "$(grep -cE 'Type "yes"|Public base URL|HTTP port \[|Choice \[|Type ERASE' "$OUT/update.out" || true)" 0
    check "the update says it is one, from ${from:-?} to 99.0.0" \
      "$(grep -cF "MDMesh · native update, ${from:-?} → 99.0.0" "$OUT/update.out" || true)" 1
    check "the update ends as one" "$(grep -cF '✓ MDMesh updated (native)' "$OUT/update.out" || true)" 1
    check "the update records 99.0.0" "$(docker exec "$CTR" cat /etc/mdmesh/installed-version)" 99.0.0
    check "the clone is on v99.0.0" "$(docker exec -u t2user "$CTR" git -C /home/t2user/MDMesh rev-parse HEAD)" "$rel_sha"
    # (With the rig's key, the release differs from the code under test in release/minisign.pub alone.)
    check "v99.0.0 holds the code under test" \
      "$(docker exec -u t2user "$CTR" git -C /home/t2user/MDMesh diff --name-only "$TO_SHA" HEAD | paste -sd,)" \
      "${rel_key:+release/minisign.pub}"
    settings_kept update
    continuity_after update
    check_install update "$TO_SHA"
    verdict=$([ "$CHECK_FAILS" -eq 0 ] && echo PASS || echo FAIL)
    result - "$verdict" "e2e ${E2E_RESULT}; $(minutes "$T0") min"
    ;;

  rollback)
    start_container "$NAME" "$IMAGE"
    prepare_checkout "$TO_SHA"
    install_with_settings install "$TO_SHA"
    [ "$CHECK_FAILS" -eq 0 ] || die "the install failed its checks; not rolling it back"
    continuity_before
    plant_extras
    guest checkout "$FROM_SHA" | while IFS= read -r l; do log "$l"; done
    rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 run_install rollback || rc=$?
    check "the $T2_FROM_REF installer exits 0" "$rc" 0
    settings_kept rollback
    continuity_after rollback
    extras_kept rollback
    check "the $T2_FROM_REF installer keeps the error-page valve" "$(guest error-valves)" 1
    check_tomcat
    check_install rollback "$FROM_SHA"
    result - "$([ "$CHECK_FAILS" -eq 0 ] && echo PASS || echo FAIL)" "e2e ${E2E_RESULT}; $(minutes "$T0") min"
    ;;

  killed)
    # One install of the release, snapshotted with its services stopped (as at a clean shutdown); each kill point then
    # starts from that snapshot: the host boots back into the release, and the upgrade is killed and re-run there.
    start_container "$NAME" "$IMAGE"
    prepare_checkout "$FROM_SHA"
    install_with_settings "install-$T2_FROM_REF" "$FROM_SHA"
    [ "$CHECK_FAILS" -eq 0 ] || die "the $T2_FROM_REF install failed its checks; not upgrading it"
    continuity_before
    # The release the install reports: what the upgrade's installer reads as the one it updates from, read with the
    # installer's own reader (install/lib/envfile.sh) from a copy of /etc/mdmesh/supervisor.env (a release has no
    # installed-version record yet). Empty before v0.3.2, which kept that file elsewhere. A killed upgrade must keep it.
    mkdir -p "$WORK/from-etc"
    docker cp "$CTR:/etc/mdmesh/supervisor.env" "$WORK/from-etc/supervisor.env" 2>> "$WORK/rig-stderr.log" || true
    # shellcheck disable=SC2016  # the inner shell's positionals
    from_ver=$(bash -c '. "$1"; mdm_installed_version "$2"' _ "$REPO/install/lib/envfile.sh" "$WORK/from-etc")
    to_ver=$(git -C "$REPO" describe --tags --abbrev=0 --match 'v[0-9]*' "$TO_SHA" 2>> "$WORK/rig-stderr.log" | sed 's/^v//') || to_ver=''
    if [ -n "$from_ver" ] && [ "$from_ver" = "$to_ver" ]; then
      log "  note: $T2_FROM_REF and the code under test are both $from_ver: the host-line check can't tell the releases apart"
    fi
    docker exec "$CTR" systemctl stop mdmesh-supervisor mdmesh-server postgresql
    IMAGES+=("$SNAPSHOT")
    docker commit "$CTR" "$SNAPSHOT" > /dev/null
    remove_container "$CTR"
    log "snapshot $SNAPSHOT taken ($T2_FROM_REF installed, device enrolled)"

    IFS=',' read -r -a points <<< "${T2_KILL_POINTS:-$(bash "$HERE/lib/guest.sh" kill-points | paste -sd, -)}"
    failed=0
    for point in "${points[@]}"; do
      LOG_TAG="$DISTRO/killed/$point"; t0=$(date +%s); fails0=$CHECK_FAILS; verdict=""; note=""
      start_container "$NAME-$point" "$SNAPSHOT"
      wait_api 300 || true
      check "the snapshot boots back into $T2_FROM_REF" "$(http_code /rest/public/name)" 200
      guest checkout "$TO_SHA" | while IFS= read -r l; do log "$l"; done
      was=$(guest release-state)
      rc=0; run_install "kill-$point" "$point" || rc=$?
      if [ "$rc" -eq 3 ]; then
        verdict="NOT-REACHED"; note="$(tail -n 1 "$OUT/kill-$point.result")"
      elif [ "$rc" -ne 0 ]; then
        verdict="RIG-ERROR"; note="kill step rc=$rc"
      else
        guest state > "$OUT/kill-$point.state" 2>&1 || true
        note="killed at: $(sed -n 's/.*last installer line: *//p' "$OUT/kill-$point.result" | head -n 1)"
        # The installer records the release it started from right after its confirmation, before its first change and
        # so before every kill point (the first, db-role, is well after it); the final write comes after the last. So
        # at every point the record must be there and name it, even after the run rewrote supervisor.env. Without the
        # early write it is absent here at every point, and this fails. That covers the early write only when
        # T2_FROM_REF is a release without the record (v0.5.1 or older; CI pins one killed job to v0.5.1): from a
        # release that writes it, the record is already there before the run starts.
        rec=$(docker exec "$CTR" sh -c 'if [ -e /etc/mdmesh/installed-version ]; then cat /etc/mdmesh/installed-version; else echo absent; fi') || rec=error
        check "the killed upgrade still records the release it started from" "$rec" "$from_ver"
        # Until the deploy rewrites ROOT.xml, the old server's next connection (a restart, a reboot) must still get in: the
        # role keeps the password ROOT.xml has. Before the installer kept it, this failed from db-role to mid-deploy.
        check "after the kill, ROOT.xml's database password still opens a connection" "$(guest db-login)" ok
        case "$point" in stopping-server|backup|dumped)   # nothing written yet: the old release starts as it was
          docker exec "$CTR" systemctl start mdmesh-server || true
          wait_api 300 || true
          check "after the kill, the old release starts, answers and signs in" "$(http_code /rest/public/name) $(admin_login_ok)" "200 OK:False"
          check "after the kill, ROOT.xml, the trees and the version record are the old release's" "$(guest release-state)" "$was" ;;
        mid-deploy)   # half-written: a re-run whose dump fails must not start that server
          guest fail-dump on
          rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 run_install "dump-fails-$point" || rc=$?
          guest fail-dump off
          check "a re-run whose dump fails leaves the half-deployed server stopped" \
            "$rc $(docker exec "$CTR" systemctl is-active mdmesh-server || true)" "1 inactive"
          check "it says why" "$(on_screen "dump-fails-$point" 'mdmesh-server was not running before this run')" yes ;;
        esac
        rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 run_install "rerun-$point" || rc=$?   # the re-run must find the port and URL itself
        if [ "$rc" -ne 0 ]; then
          note="$note; re-run FAILED (rc=$rc): $(grep -v '^[[:space:]]*$' "$OUT/rerun-$point.out" | grep -m1 '✗' | sed 's/^ *//')"
          collect "rerun-failed-$point"; COLLECTED=$CTR
          rc=0; OMIT_PORT=1 OMIT_BASE_URL=1 run_install "rerun2-$point" || rc=$?
          note="$note; a second re-run $([ "$rc" -eq 0 ] && echo succeeded || echo "failed too (rc=$rc)")"
          verdict="NOT-CONVERGED"
          CHECK_FAILS=$((CHECK_FAILS + 1))
        fi
        # ... and the re-run (with -y: not an update) says the host still runs it. (This one tells a regression apart
        # only when the release and the code under test have different versions; the record check above always does.)
        if [ -n "$from_ver" ]; then
          check "the re-run after the kill says the host runs v$from_ver" \
            "$(grep -cF "This host runs v${from_ver};" "$OUT/rerun-$point.out" || true)" 1
        fi
        continuity_after "rerun-$point"
        settings_kept "rerun-$point"
        check_install "rerun-$point" "$TO_SHA"
        if [ -z "$verdict" ]; then
          verdict=$([ "$CHECK_FAILS" -eq "$fails0" ] && echo CONVERGED || echo NOT-CONVERGED)
        fi
        [ "$CHECK_FAILS" -eq "$fails0" ] || note="$note; $((CHECK_FAILS - fails0)) check(s) failed after the re-run"
      fi
      [ "$verdict" = CONVERGED ] || failed=$((failed + 1))
      if [ "$verdict" != CONVERGED ] && [ "$COLLECTED" != "$CTR" ]; then collect "$point-$CTR"; fi
      COLLECTED=$CTR
      result "$point" "$verdict" "$note; $(minutes "$t0") min"
      log "kill point $point: $verdict ($(minutes "$t0") min)"
      if [ "$verdict" = CONVERGED ]; then m2_save_or_warn; fi
      remove_container "$CTR"; CTR=""
    done
    LOG_TAG="$DISTRO/$SCENARIO"
    ;;
esac

if [ "$SCENARIO" != killed ] && [ "$CHECK_FAILS" -eq 0 ]; then m2_save_or_warn; fi
log "results ($(minutes "$T0") min):"
{ column -t -s $'\t' "$OUT/results.tsv" 2>/dev/null || cat "$OUT/results.tsv"; } | while IFS= read -r l; do log "  $l"; done
if [ "$SCENARIO" = killed ]; then
  [ "$failed" -eq 0 ] || die "$failed kill point(s) did not converge"
else
  [ "$CHECK_FAILS" -eq 0 ] || die "$CHECK_FAILS check(s) failed"
fi
log "OK"
