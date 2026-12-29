#!/usr/bin/env bash
# MDMesh setup wizard. Generates secrets, writes .env, brings up the Docker stack, and seeds a
# functional admin with a generated password. Re-runnable: an existing .env is reused as-is (so
# secrets stay stable) and a database that already holds data is never re-seeded — a re-run just
# rebuilds/redeploys code and applies idempotent repairs.
#
# Usage: ./setup.sh            # interactive Docker setup (re-run safe: reuses .env, keeps data)
#        ./setup.sh --reset    # regenerate .env + secrets from scratch. ONLY safe with a fresh
#                              # database: the pgdata volume keeps the ORIGINAL DB password, so a
#                              # new DB_PASSWORD locks the server out of its own data. Run
#                              # `docker compose down -v` first if you really want a clean slate.
#        ./setup.sh --native   # hand off to the native (non-Docker) installer
#        ./setup.sh --allow-downgrade  # registry IMAGE_OWNER only: build and run a checkout older than the running
#                              # release, or one with no readable release tag (both refused by default); with
#                              # --update (also --native), go to the newest release from a newer clone
#        ./setup.sh --update   # move this clone to the newest signed release (fetches the tags, verifies the
#                              # release's signed manifest, checks out its tag), then run as usual; with
#                              # --native, the native installer. Combine with the other options.
#        ./setup.sh --tunnel | --domain | --proxy   # a new .env's hosting mode, without the question (as MDMESH_MODE)
#
# A fresh setup's questions can be answered in advance with environment variables (MDMESH_MODE, MDMESH_HOST,
# MDMESH_TUNNEL_TOKEN, MDMESH_ACME_EMAIL, MDMESH_BIND or MDMESH_TRUSTED_PROXIES) or an answers file (MDMESH_ANSWERS);
# MDMESH_NONINTERACTIVE=1 never asks, MDMESH_DRY_RUN=1 only checks the answers and prints the plan. See
# install/options.json and DEPLOY.md.
set -euo pipefail
# An exported CDPATH makes cd (here and in every child, e.g. `bash -c 'cd web && …'`) resolve a relative path against
# CDPATH's directories, not the current one — silently building or reading from a same-named directory elsewhere. Unset
# it for this script and its children.
unset CDPATH
# The script's directory without running dirname: no program may start before the answers are loaded (the tunnel token
# would be in its environment).
case "$0" in */*) cd -P -- "${0%/*}" ;; esac

say()  { printf '\033[1;36m%s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m%s\033[0m\n' "$*"; }
err()  { printf '\033[1;31m%s\033[0m\n' "$*" >&2; }
# Shared DB provisioning (seed gate, seed, post-seed repairs, password hashing) — one copy for all
# three installers. See install/lib/db.sh for the rules and why they are what they are.
# shellcheck source=install/lib/db.sh
. ./install/lib/db.sh
# shellcheck source=install/lib/version.sh
. ./install/lib/version.sh
# shellcheck source=install/lib/url.sh
. ./install/lib/url.sh
# shellcheck source=install/lib/release.sh
. ./install/lib/release.sh
# shellcheck source=install/lib/answers.sh
. ./install/lib/answers.sh
# The hosting modes, in one table (install/lib/modes.sh).
# shellcheck source=install/lib/modes.sh
. ./install/lib/modes.sh
# On your own domain, a re-run stops rather than close the edge's ports 80/443 (install/lib/ports.sh).
# shellcheck source=install/lib/ports.sh
. ./install/lib/ports.sh
# The versions an install's hosting mode allows: the updater's own rule (supervisor/mode-guard.sh), for --update.
# shellcheck source=supervisor/mode-guard.sh
. ./supervisor/mode-guard.sh
# What the updaters share: update_lock (one of the one-click update, Roll back and setup.sh at a time) and set_env.
# shellcheck source=supervisor/updater.sh
. ./supervisor/updater.sh
# One stack per Docker project name: never another directory's (install/lib/stack.sh).
# shellcheck source=install/lib/stack.sh
. ./install/lib/stack.sh
# mdm_load_env: reads .env as sourcing it would, without running it (install/lib/dotenv.sh).
# shellcheck source=install/lib/dotenv.sh
. ./install/lib/dotenv.sh
# mdm_apt: apt-get, non-interactive, waiting for another apt run's lock (install/lib/apt.sh).
# shellcheck source=install/lib/apt.sh
. ./install/lib/apt.sh
rand() { mdm_rand; }
# psql in the stack's postgres container, as the mdmesh role (install/lib/db.sh mdm_psql runs it).
# shellcheck disable=SC2034  # PSQL is consumed by install/lib/db.sh
PSQL=(docker compose exec -T postgres psql -U mdmesh -d mdmesh)
# setenv KEY VALUE [KEY VALUE...]: update each KEY in .env in place (or append it), all in one write — persists values
# discovered after .env was written (GITHUB_REPO autodetection, the release QR build args) so compose substitution + the
# supervisor container keep seeing them on later runs. The updaters' own writer (supervisor/updater.sh).
setenv() { ENV_FILE=.env set_env "$@"; }

RESET=0; ALLOW_DOWNGRADE=0; UPDATE=0
NATIVE=0; NATIVE_ARGS=(); PASS_ARGS=(); MODE_FLAG=''
for a in "$@"; do
  [ "$a" = --update ] || PASS_ARGS+=("$a")
  case "$a" in
    --update) UPDATE=1 ;;
    --native) NATIVE=1 ;;
    --reset)  RESET=1 ;;
    # --update's check (both modes; the release's setup.sh gets it too) and the Docker build's. Never passed to the
    # native installer, which has no apply to protect.
    --allow-downgrade) ALLOW_DOWNGRADE=1 ;;
    --tunnel|--domain|--proxy)   # Docker path only: a new .env's hosting mode
      [ -z "$MODE_FLAG" ] || [ "$MODE_FLAG" = "${a#--}" ] || { err "--${MODE_FLAG} and $a name different hosting modes: give one."; exit 2; }
      MODE_FLAG=${a#--} ;;
    *)        NATIVE_ARGS+=("$a") ;;   # forwarded to the native installer (-y, -v)
  esac
done
# Answers given in advance (install/lib/answers.sh, install/options.json): the file is read and checked here, before
# --update or --native hand over, so MDMESH_DRY_RUN from it counts for them too, and the tunnel token is out of the
# environment before any other program runs.
mdm_answers_load
if [ -n "$MODE_FLAG" ] && [ "$NATIVE" = 1 ]; then
  err "--$MODE_FLAG is a hosting mode of the Docker install; the native one runs behind your own proxy as it is (DEPLOY.md, Native)."; exit 2
fi
mdm_mode_from_flag "$MODE_FLAG"

# --update: move this clone to the newest signed release, then run the release's own setup.sh with the other options.
# The release tags (vX.Y.Z; pre-releases are skipped) are listed with git ls-remote, newest first. A release is trusted
# only through its signed manifest, checked as the quick start checks it (quickstart.sh's verification functions, with
# this clone's release/minisign.pub): the signature, the version (the tag), and the commit, which must be the one the tag
# points to; the clone is then checked out at that commit (a detached HEAD), so the code that runs is the signed one.
# Manifests from before 0.5.0 record no commit and are refused. A newest tag whose release has no published manifest yet
# (HTTP 404: still publishing, or failed) is skipped, saying so; with an install, the walk stops below the release this
# clone is on (going back is the downgrade check's business); it always stops after the 5 newest tags. Any other download failure (a timeout, DNS, TLS, a 5xx; each retried twice) stops the update:
# that is GitHub out of reach, not a release missing. A manifest that is there but does not verify stops it too.
# MDMESH_DRY_RUN=1 does all the checking, then stops before anything is fetched or checked out. Updates come from
# --update, never from `git pull`.
_upd_dir=''; _upd_installed=''
_upd_clean() { [ -z "$_upd_dir" ] || { rm -f -- "$_upd_dir/manifest.json" "$_upd_dir/manifest.json.minisig"; rmdir -- "$_upd_dir" 2>/dev/null || true; }; }
_upd_stop() {
  _upd_clean; err "$@"
  if [ -n "$_upd_installed" ]; then err "Nothing else was changed (it installed${_upd_installed} above)."; else err "Nothing was changed."; fi
  exit 1
}
# _upd_get URL FILE: downloads URL to FILE. 0 when done, 4 on HTTP 404 (not published), 1 on anything else (a timeout,
# DNS, TLS, a 5xx: retried twice, with short timeouts), with the reason in _upd_why.
# The HTTP code decides first: a curl set to fail on HTTP errors (`fail` in a .curlrc) exits 22 on a 404 too. (No -q:
# a proxy set in .curlrc must still be used.)
_upd_get() {
  local code rc n
  for n in 1 2 3; do
    rc=0; code=$(curl -sSL --connect-timeout 10 -m 30 -o "$2" -w '%{http_code}' "$1" 2>/dev/null) || rc=$?
    case "$rc" in
      126|127) _upd_stop "--update could not run curl (exit $rc). Reinstall it (Debian/Ubuntu: apt-get install curl), then re-run." ;;
      # A TLS set-up problem on this host, not GitHub out of reach: not retried.
      77) _upd_stop "curl has no CA certificates to check GitHub's (curl exit 77). Install them (Debian/Ubuntu: apt-get install ca-certificates), then re-run." ;;
      60) _upd_stop "curl does not trust GitHub's TLS certificate (curl exit 60): this host's CA certificates are missing or out of date (Debian/Ubuntu: apt-get install ca-certificates), or a proxy intercepts TLS." ;;
    esac
    case "$code" in
      200) [ "$rc" != 0 ] || return 0; _upd_why="curl error $rc after HTTP 200" ;;
      404) return 4 ;;
      408|429|5??) _upd_why="HTTP $code" ;;
      000|'')
        case "$rc" in
          6) _upd_why="DNS lookup failed" ;;
          7) _upd_why="connection refused" ;;
          28) _upd_why="timed out" ;;
          35) _upd_why="TLS handshake failed" ;;
          *) _upd_why="curl error $rc" ;;
        esac ;;
      *) _upd_why="HTTP $code"; return 1 ;;
    esac
    [ "$n" = 3 ] || sleep "$n"
  done
  return 1
}
# _upd_has_install: this host runs an install from this clone: a Docker .env, or a native install, with or without
# --native. /opt/mdmesh-tc itself is visible to any user (its contents are not: mode 700). (tests/setup-update checks
# the path below is exactly this.)
_upd_has_install() { [ -f .env ] || [ -d /opt/mdmesh-tc ]; }
# update_tools [installed]: what --update runs, checked before it does anything: git, curl, awk, sort, and openssl 3.0+ or minisign
# to check the release signature (with quickstart.sh's functions, loaded here). As root with --native on an apt system,
# missing ones are installed, as the native installer installs its packages anyway; otherwise it stops, naming them and
# how to install them.
update_tools() {
  local missing='' pkgs='' c n=0 sudo=''
  for c in git curl awk sort; do
    command -v "$c" >/dev/null 2>&1 && continue
    missing="$missing, $c"; n=$((n + 1))
    case "$c" in
      curl) pkgs="$pkgs curl ca-certificates" ;;   # without recommends curl comes without CA certificates (exit 77)
      awk) pkgs="$pkgs mawk" ;;
      sort) pkgs="$pkgs coreutils" ;;
      *) pkgs="$pkgs $c" ;;
    esac
  done
  # quickstart.sh's own verification functions (scripts/release-manifest-check.sh runs them the same way).
  # shellcheck source=/dev/null
  . <(sed -n '/^# >>> release verification >>>$/,/^# <<< release verification <<<$/p' quickstart.sh)
  command -v mdm_verify_manifest >/dev/null || _upd_stop "quickstart.sh in this clone has no release verification functions."
  if ! mdm_openssl_can_verify 2>/dev/null && ! command -v minisign >/dev/null 2>&1; then
    missing="$missing, openssl 3.0+ or minisign"; n=$((n + 1))
    # An openssl that is there but can't check minisign signatures (1.1.1, or no BLAKE2b): installing it again would
    # change nothing, minisign does the job.
    if command -v openssl >/dev/null 2>&1; then pkgs="$pkgs minisign"; else pkgs="$pkgs openssl"; fi
  fi
  [ -n "$missing" ] || return 0
  if [ "${1:-}" != installed ] && [ "$NATIVE" = 1 ] && [ "$EUID" = 0 ] && [ "${MDMESH_DRY_RUN:-0}" != 1 ] \
     && command -v apt-get >/dev/null 2>&1; then
    say "Installing what --update needs:${pkgs}."
    # A source that fails to refresh (a broken third-party repository) is no reason to stop; apt still locked is.
    mdm_apt update -q || { [ $? != "$MDM_APT_LOCKED" ] || _upd_stop "Could not refresh the package lists."; warn "(some apt sources failed to refresh — continuing)"; }
    # shellcheck disable=SC2086  # one package per word
    mdm_apt install -y -q $pkgs || _upd_stop "Could not install${pkgs} (apt-get above)."
    _upd_installed=$pkgs
    update_tools installed; return 0
  fi
  [ "$EUID" = 0 ] || sudo='sudo '
  if [ "$n" = 1 ]; then n=it; else n=them; fi
  _upd_stop "--update needs ${missing#, }, which this host lacks. Install $n first (Debian/Ubuntu: ${sudo}apt-get install${pkgs}), then re-run."
}
update_to_release() {
  local repo gerr refs list ver t sha tag='' tgt='' skipped='' cur curver rc mcommit dry=${MDMESH_DRY_RUN:-0} have=0 walked=0 f
  # --native changes this host's install, which needs root: stop before anything is looked up or checked out, rather
  # than move the clone and leave the install behind it.
  if [ "$NATIVE" = 1 ] && [ "$EUID" != 0 ] && [ "$dry" != 1 ]; then
    _upd_stop "--update --native updates this host's native install, which needs root: run sudo ./setup.sh --update --native"
  fi
  update_tools
  gerr=$(git rev-parse --is-inside-work-tree 2>&1) || _upd_stop "--update needs a git clone of MDMesh, and git refuses this directory: ${gerr}"
  if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
    _upd_stop "This clone has local changes (see git status). --update checks out a release tag, which would mix them in or fail: commit or stash them (git stash), then re-run."
  fi
  repo=${GITHUB_REPO:-$(git remote get-url origin 2>/dev/null | sed -E 's#(git@|https?://)[^/:]+[/:]##; s#\.git$##' || true)}
  case "$repo" in
    */*/*|*[!${_MDM_ALNUM}._/-]*|''|/*|*/) _upd_stop "--update can't tell the GitHub repo of this clone (origin: $(git remote get-url origin 2>/dev/null || echo none)): set GITHUB_REPO=owner/name." ;;
    */*) ;;
    *) _upd_stop "--update can't tell the GitHub repo of this clone: set GITHUB_REPO=owner/name." ;;
  esac
  say "Looking up the release tags of origin…"
  refs=$(git ls-remote --tags origin 2>&1) || _upd_stop "Could not list origin's tags (git ls-remote --tags origin): ${refs}"
  # "X.Y.Z vX.Y.Z <commit>" per release tag (an annotated tag's ^{} line names its commit), newest first. POSIX awk
  # only: mawk, Debian 12's and Ubuntu's default, has no {n} intervals.
  list=$(printf '%s\n' "$refs" | awk -F'\t' '
    $2 ~ /^refs\/tags\/v[0-9]+\.[0-9]+\.[0-9]+(\^\{\})?$/ && length($1) == 40 && $1 ~ /^[0-9a-f]+$/ {
      t = $2; sub(/^refs\/tags\//, "", t); p = sub(/\^\{\}$/, "", t); if (p || !(t in c)) c[t] = $1 }
    END { for (t in c) print substr(t, 2), t, c[t] }' | sort -t. -k1,1nr -k2,2nr -k3,3nr)
  [ -n "$list" ] || _upd_stop "origin has no release tag (vX.Y.Z)."
  # With an install, the release this clone is on (or the nearest one before it); a fresh clone has nothing to protect.
  curver=''; if _upd_has_install; then curver=$(mdm_repo_version .); fi
  _upd_dir=$(mktemp -d) || _upd_stop "Could not make a temporary directory."
  while read -r ver t sha; do
    if [ -n "$skipped" ]; then
      [ "$walked" -lt 5 ] || _upd_stop "None of the 5 newest release tags has a published release yet (skipped:${skipped}). Try again later."
      if [ -n "$curver" ] && mdm_version_gt "$curver" "$ver"; then
        _upd_stop "No release newer than this clone's v${curver} is published yet (skipped:${skipped}). Try again later."
      fi
    fi
    walked=$((walked + 1))
    rm -f -- "$_upd_dir/manifest.json" "$_upd_dir/manifest.json.minisig"
    for f in manifest.json manifest.json.minisig; do
      rc=0; _upd_get "https://github.com/${repo}/releases/download/${t}/${f}" "$_upd_dir/$f" || rc=$?
      [ "$rc" != 1 ] || _upd_stop "Could not reach GitHub for the ${f} of ${t} (${_upd_why}). Check this host's network and re-run."
      [ "$rc" = 0 ] || break
    done
    if [ "$rc" = 4 ]; then
      warn "${t}: no published release yet (HTTP 404 for its ${f}; it may still be publishing, or it failed). Trying the next."
      skipped="$skipped $t"; continue
    fi
    say "Verifying release ${t} of ${repo}…"
    rc=0; mdm_verify_manifest "$(sed -n 2p release/minisign.pub)" "$_upd_dir/manifest.json" "$_upd_dir/manifest.json.minisig" || rc=$?
    [ "$rc" != 2 ] || _upd_stop "Checking the release signature needs OpenSSL 3.0+ or minisign. Install minisign and re-run."
    [ "$rc" = 0 ] || _upd_stop "The manifest of ${t} is not signed by the release key in release/minisign.pub (reason above)."
    [ "$(mdm_manifest_field "$_upd_dir/manifest.json" version '[0-9A-Za-z.+-]+' || true)" = "$ver" ] \
      || _upd_stop "The signed manifest at ${t} is not that release's (its version differs)."
    mcommit=$(mdm_manifest_field "$_upd_dir/manifest.json" commit '[0123456789abcdef]{40}' || true)
    [ -n "$mcommit" ] || _upd_stop "The signed manifest of ${t} records no commit (releases before 0.5.0 don't), so --update can't tie the tag to signed code. --update needs a release from 0.5.0 on: wait for one, or check out a release tag yourself (git checkout vX.Y.Z) and run ./setup.sh."
    [ "$mcommit" = "$sha" ] || _upd_stop "${t} points to ${sha}, but its signed manifest names commit ${mcommit}."
    tag=$t; tgt=$sha
    break
  done <<< "$list"
  [ -n "$tag" ] || _upd_stop "No release tag of origin has a published, signed manifest (skipped:${skipped}). A release may still be publishing: try again later."
  [ -z "$skipped" ] || warn "Using ${tag}, the newest release that is published."
  _upd_clean
  cur=$(git rev-parse HEAD)
  git cat-file -e "${tgt}^{commit}" 2>/dev/null && have=1
  if [ "$dry" = 1 ]; then
    if [ "$cur" = "$tgt" ]; then say "Dry run (MDMESH_DRY_RUN=1): this clone is already on ${tag}, which verifies. A run would run its ./setup.sh ${PASS_ARGS[*]}"
    else
      update_mode_check "$tag"
      [ "$have" = 0 ] || update_downgrade_check "$cur" "$tgt" "$tag"
      say "Dry run (MDMESH_DRY_RUN=1): ${tag} verifies. A run would fetch it, check it out and run its ./setup.sh ${PASS_ARGS[*]}"
      [ "$have" = 1 ] || echo "(Whether that goes back from this checkout is checked once the tag is fetched.)"
    fi
    exit 0
  fi
  if [ "$cur" = "$tgt" ]; then say "This clone is already on ${tag}, the newest signed release."; return 0; fi
  update_mode_check "$tag"   # before anything is fetched: it needs only the tag and .env
  git fetch -q --no-tags origin "refs/tags/${tag}:refs/tags/${tag}" \
    || _upd_stop "Could not fetch ${tag} from origin (above). If this clone has a different ${tag}, remove it (git tag -d ${tag}) and re-run."
  [ "$(git rev-parse --verify -q "${tag}^{commit}")" = "$tgt" ] || _upd_stop "${tag} in this clone is not the commit origin and the signed manifest name."
  update_downgrade_check "$cur" "$tgt" "$tag"
  git -c advice.detachedHead=false checkout -q --detach "$tgt" || _upd_stop "git checkout ${tag} failed (above)."
  say "Checked out ${tag} (signed release, verified)."
}
# update_mode_check TAG: the updater's rule (supervisor/mode-guard.sh, mode_problem) for TAG, --allow-downgrade or not:
# behind your own proxy, or with TRUSTED_PROXIES still saying host, never a release before 0.6.0, whose setup.sh and
# edge don't know them.
update_mode_check() {
  local why
  [ -r .env ] || return 0
  why=$(ENV_FILE=./.env mode_problem "${1#v}")
  [ -z "$why" ] || _upd_stop "${why} (--allow-downgrade doesn't change this.)"
}
# update_downgrade_check CUR TGT TAG: stop when CUR has commits TAG doesn't and is not on an older release (main ahead
# of the release, a commit on top of it, a newer local tag), and this clone runs an install: checking out TAG would run
# older code over it. CUR's release is the nearest release tag (mdm_repo_version); one older than TAG is an upgrade even
# when TAG doesn't hold CUR's commits: a release branch squash-merged into TAG holds them under other hashes. A clone
# with no readable release counts as newer. --allow-downgrade allows it.
update_downgrade_check() {
  local v
  git merge-base --is-ancestor "$1" "$2" && return 0
  v=$(mdm_repo_version .)
  if [ -n "$v" ] && mdm_version_gt "${3#v}" "$v"; then return 0; fi
  [ "$ALLOW_DOWNGRADE" != 1 ] || return 0
  _upd_has_install || return 0
  _upd_stop "This clone is at $(git describe --tags --always 2>/dev/null || echo "$1"), which has commits the newest release $3 doesn't (for example main, ahead of the release). Checking out $3 would run older code over this install. Wait for the next release and run --update then, or re-run with --allow-downgrade to go to $3 now."
}
# Docker mode takes no other flag: a typo (--alow-downgrade) must not be silently ignored, nor, with --update, found
# only after the clone has moved. (With --native the native installer checks the rest.)
if [ "$NATIVE" != 1 ] && [ "${#NATIVE_ARGS[@]}" -gt 0 ]; then
  err "Unknown option: ${NATIVE_ARGS[0]}"
  sed -n '/^# Usage:/,/^set -euo pipefail/p' "$(basename "$0")" | sed '$d; s/^# \{0,1\}//' >&2
  exit 2
fi
# One updater at a time in this install (supervisor/updater.sh): a one-click update or Roll back running alongside
# would lose .env changes, or run on the compose files --update checks out. Every run but a dry one; the release's
# setup.sh that --update execs keeps the lock (fd 9).
if [ "${MDMESH_DRY_RUN:-0}" != 1 ]; then
  command -v flock >/dev/null || { err "setup.sh needs flock (util-linux): install it, then re-run. Nothing was changed."; exit 1; }
  update_lock . || exit
fi
if [ "$UPDATE" = 1 ]; then
  update_to_release
  # The release's own setup.sh, read afresh from the checked-out tag. The tunnel token, kept out of the environment of
  # everything --update ran, goes to it alone (it takes it out again at once).
  if [ -n "${MDMESH_TUNNEL_TOKEN+x}" ]; then export MDMESH_TUNNEL_TOKEN; fi
  # Over an install it is told this is an update: the native installer then asks nothing and keeps the base URL, the
  # port and the data (install-native.sh, MDMESH_UPDATING). Which release it updates from is the install's own record,
  # which the installer reads: this clone's tag says nothing about it (the clone may have moved before this run).
  if _upd_has_install; then export MDMESH_UPDATING=1
  else unset MDMESH_UPDATING; fi
  exec ./setup.sh "${PASS_ARGS[@]}"
fi

# Hand off to the native (non-Docker) installer, passing the remaining flags through so
# `./setup.sh --native -y` really is unattended.
# The native installer has no tunnel: the token is not passed on. It keeps the lock (fd 9) while it runs, and starts
# Tomcat without it.
if [ "$NATIVE" = 1 ]; then unset MDMESH_TUNNEL_TOKEN; exec ./install/install-native.sh "${NATIVE_ARGS[@]}"; fi

# Answers given in advance (install/lib/answers.sh, install/options.json), all checked here, before anything else.
# Only a fresh .env asks questions: a re-run reuses its .env, and then they are not used. (The file was read above.)
mdm_answer mode MODE mode MDMESH_MODE
mdm_answer host HOST hostname MDMESH_HOST
mdm_answer tunnel-token TUNNEL_TOKEN tunnel-token MDMESH_TUNNEL_TOKEN
mdm_answer acme-email ACME_EMAIL email MDMESH_ACME_EMAIL
mdm_answer bind PROXY_BIND bind MDMESH_BIND
mdm_answer trusted-proxies PROXY_TRUSTED proxies MDMESH_TRUSTED_PROXIES
REUSE_ENV=0
if [ -f .env ] && [ "$RESET" != 1 ]; then REUSE_ENV=1; fi
if [ "$REUSE_ENV" = 1 ] && mdm_any_answered; then
  warn "The MDMESH_* answers are not used: an .env exists here, and a re-run reuses it (--reset starts over)."
fi
if [ "$REUSE_ENV" = 0 ]; then
  # The rules that span the answers, only for a new .env: a re-run doesn't use them.
  mdm_mode_check_answers
  mdm_need mode; mdm_need host
  if mdm_given mode && [ "$MODE" = 1 ]; then mdm_need tunnel-token; fi
fi
if [ "${MDMESH_DRY_RUN:-0}" = 1 ]; then
  say "== MDMesh setup: dry run (MDMESH_DRY_RUN=1) =="
  echo "The answers check out. Nothing on this host was checked or changed. What a run would do:"
  if [ "$REUSE_ENV" = 1 ]; then
    echo "Reuse the .env here (no questions), then build the images from this checkout and start them with Docker."
    exit 0
  fi
  mdm_plan_line mode ''
  mdm_plan_line host ''
  mdm_mode_plan
  echo "Then: write a new .env here$(if mdm_given host; then echo " with the base URL https://${HOST}"; fi), build the images from this checkout and start them with Docker."
  exit 0
fi

command -v docker >/dev/null || { err "Docker is required (or run ./setup.sh --native)."; exit 1; }
if ! docker compose version >/dev/null 2>&1; then
  if command -v docker-compose >/dev/null; then
    err "Found legacy 'docker-compose' (v1). MDMesh needs the Docker Compose v2 plugin ('docker compose')."
    err "Install the 'docker-compose-plugin' package, or run ./setup.sh --native."
  else
    err "Docker Compose v2 is required ('docker compose'). Install the 'docker-compose-plugin' package,"
    err "or run ./setup.sh --native."
  fi
  exit 1
fi
# compose would read the files COMPOSE_ENV_FILES names instead of this install's .env.
if [ -n "${COMPOSE_ENV_FILES+x}" ]; then
  warn "Ignoring COMPOSE_ENV_FILES (${COMPOSE_ENV_FILES}): this install's compose reads its own .env."
  unset COMPOSE_ENV_FILES
fi
command -v openssl >/dev/null || { err "openssl is required."; exit 1; }

say "== MDMesh setup =="
echo

# The checkout's latest release tag (install/lib/version.sh, same rule as the native installer); empty when there is no
# git or no tag. Read up front so a fresh .env already records it (CURRENT_VERSION and the locally built image tags);
# every run then refreshes CURRENT_VERSION from it below.
REPO_VERSION=$(mdm_repo_version .)

# What this run builds is what it reports (see "The running version" below), so on a registry owner, where apply.sh may
# have moved the stack to a newer release than this checkout, refuse to build unless --allow-downgrade:
# - a checkout older than the running release <running> (the .env CURRENT_VERSION, or SERVER_VERSION for an older .env
#   without it; apply.sh writes both; empty on a fresh .env) would roll the code back;
# - a checkout with no readable release tag (source tarball, no git, tags not fetched, or a nearest tag that is not
#   release-shaped, such as v0.3.1+build.5; see mdm_repo_version) is code of unknown version that would run under
#   apply's release tags.
# Called before anything is prompted for or written: right after an existing .env is read, or before a fresh one is
# asked for. Also derives APPLY_SUPPORTED from IMAGE_OWNER (persisted below).
version_preflight() {  # version_preflight <running>
  if [ "${IMAGE_OWNER:-local}" = "local" ]; then APPLY_SUPPORTED=0; else APPLY_SUPPORTED=1; fi
  [ "$APPLY_SUPPORTED" = 1 ] && [ "$ALLOW_DOWNGRADE" != 1 ] || return 0
  if [ -z "$REPO_VERSION" ]; then
    err "Refusing to build: IMAGE_OWNER=${IMAGE_OWNER} gets its updates from apply, and setup.sh can't tell which version this checkout is (no readable release tag vX.Y.Z or vX.Y.Z-pre) — build from a tagged git checkout, or re-run with --allow-downgrade to build it anyway."
    exit 1
  fi
  if mdm_version_gt "$1" "$REPO_VERSION"; then
    err "Refusing to build older code over this stack: running $1, checkout is ${REPO_VERSION} — run ./setup.sh --update, or re-run with --allow-downgrade."
    err "(--allow-downgrade builds and runs this checkout's code against the current database.)"
    exit 1
  fi
}

# _bk_stop REASON: stop the update before the install changes, saying why, what state that leaves, and the ways on.
_bk_stop() {
  err "$1"
  err "The install was not changed: it is still on ${_running:-the release it was}. This clone is on ${REPO_VERSION:-this checkout}: once that"
  err "is fixed, run ./setup.sh again to update, or go back to the code the install is on (git checkout -)."
  err "If the stack is stopped (scripts/pg-upgrade-18.sh leaves it so), it stays stopped until ./setup.sh gets through."
  exit 1
}
# An install from before 0.7.0 keeps its database in PostgreSQL 14 (volume pgdata); this release's compose file runs 18
# (pgdata18), whose entrypoint refuses to start next to it. scripts/pg-upgrade-18.sh moves it, and its --check says
# whether that is still due (10). Asked over an existing .env before this run writes, starts or backs up anything, and
# the run stops when the move is due. A check that can't tell stops the run too, saying why, unless the project has no
# pgdata volume at all (nothing to move): going on would recreate postgres as 18 next to data it refuses to start on.
# project_volume NAME: this project's compose volume NAME, when it exists (fails when Docker can't list volumes).
project_volume() {
  docker volume ls -q --filter "label=com.docker.compose.project=${COMPOSE_PROJECT_NAME:-mdmesh}" \
    --filter "label=com.docker.compose.volume=$1"
}
pg18_preflight() {
  local out rc=0 vol
  say "Checking the database's PostgreSQL version…"
  out=$(bash scripts/pg-upgrade-18.sh --check 2>&1) || rc=$?
  [ "$rc" != 0 ] || return 0
  if [ "$rc" = 10 ]; then
    err "This install's database is still PostgreSQL 14 (volume ${COMPOSE_PROJECT_NAME:-mdmesh}_pgdata), and this release runs PostgreSQL 18."
    _bk_stop "Move it once with scripts/pg-upgrade-18.sh: it stops the stack, copies the database to 18 and checks it, and keeps the 14 volume (docs/UPGRADING.md, PostgreSQL 18)."
  fi
  [ -z "$out" ] || printf '%s\n' "$out" >&2
  vol=$(project_volume pgdata) || vol=unknown
  if [ -n "$vol" ]; then
    _bk_stop "Could not check whether this install's database still has to move from PostgreSQL 14 to 18 (scripts/pg-upgrade-18.sh --check, above; docs/UPGRADING.md, PostgreSQL 18)."
  fi
  warn "Could not check the database's PostgreSQL version (above), but this install has no pgdata volume: nothing to move."
}
# Ensure postgres is running and ready, without starting a stopped pre-0.7.0 PostgreSQL 14 container (one with its data
# on /var/lib/postgresql/data): starting 14 on pgdata once more would put the moved pgdata18 out of date, and any check
# or dump would read the old database. Compose makes the container anew from this release's compose file instead (which
# starts on the moved database only).
_pg_started=0
ensure_postgres_running() {  # ensure_postgres_running <purpose>
  local ctr mounts='' keep=--no-recreate purpose=${1:-the update}
  [ "$_pg_started" != 1 ] || return 0
  if [ -z "$(docker compose ${COMPOSE_ARGS[@]+"${COMPOSE_ARGS[@]}"} ps -q --status running postgres)" ]; then
    ctr=$(docker compose ${COMPOSE_ARGS[@]+"${COMPOSE_ARGS[@]}"} ps -aq postgres) \
      || _bk_stop "postgres isn't running, and Docker could not say which container it has (above)."
    # shellcheck disable=SC2086  # one id per line
    [ -z "$ctr" ] || mounts=$(docker inspect -f '{{range .Mounts}}{{println .Destination}}{{end}}' $ctr) \
      || _bk_stop "postgres isn't running, and its container could not be read (above)."
    if grep -qx /var/lib/postgresql/data <<< "$mounts"; then keep=''; fi
    # shellcheck disable=SC2086  # $keep: one option or none
    docker compose ${COMPOSE_ARGS[@]+"${COMPOSE_ARGS[@]}"} up -d $keep --wait postgres \
      || _bk_stop "postgres isn't running, and it could not be started for ${purpose} (above)."
  fi
  _pg_started=1
}
has_existing_db() {
  local v vol=''
  for v in pgdata18 pgdata; do
    vol=$(project_volume "$v" 2>/dev/null) || continue
    [ -z "$vol" ] || return 0
  done
  [ -n "$(docker compose ${COMPOSE_ARGS[@]+"${COMPOSE_ARGS[@]}"} ps -aq postgres 2>/dev/null)" ]
}
# Configuration names must keep the rule this release's migration enforces (unique within a customer): checked early
# while the old stack still runs, and re-checked after the build once postgres is running if the early check couldn't
# reach it (for example when scripts/pg-upgrade-18.sh left the stack stopped). Duplicate names stop via _bk_stop before
# any pre-update backup, .env version pin rewrite, or stack start.
_config_names_checked=0
check_config_names() {  # check_config_names early|final
  local sql=server/src/main/resources/liquibase/configuration-names-check.sql names rc=0 phase=${1:-final}
  if [ ! -r "$sql" ]; then
    _config_names_checked=1
    warn "Couldn't check configuration names before the update (${sql} not readable). The server checks them when it starts: see docs/UPGRADING.md if it doesn't."
    return 0
  fi
  names=$(mdm_config_names_check "$sql") || rc=$?
  case "$rc" in
    0) _config_names_checked=1 ;;
    1) _bk_stop "$names" ;;
    *)
      if [ "$phase" = early ]; then
        warn "Couldn't check configuration names yet (${names:-no answer}) — will check once postgres starts before updating."
      else
        _config_names_checked=1
        warn "Couldn't check configuration names before the update (${names:-no answer}). The server checks them when it starts: see docs/UPGRADING.md if it doesn't."
      fi ;;
  esac
}
# A re-run that changes the version (--update, whichever release's script handed over, or a checkout by hand) migrates
# the database on the server's first start, so it is dumped first, after the new images are built and before .env names
# the new version or the stack changes (a failed build takes no dump, and the dump is seconds old at the recreate):
# with OPERATIONS.md's command ("Backups and restore", whose restore is the way back), into backups/ (mode 700, the
# dump 600), kept until removed by hand: a count limit could drop the one pre-update dump after a few retries. Written
# to a temporary file, renamed once complete. No database volume yet: nothing to keep. A stopped postgres is started for
# it (via ensure_postgres_running above). When the dump can't be taken, the run stops, saying why.
# The volume is pgdata18, or pgdata alone on an install from before 0.7.0 (whose move pg18_preflight asked for first).
backup_before_update() {  # backup_before_update <running version>
  local vol='' v size free file tmp='' from=${1:-unknown}
  for v in pgdata18 pgdata; do
    [ -n "$vol" ] || vol=$(project_volume "$v") || _bk_stop "Could not list Docker's volumes (above)."
  done
  [ -n "$vol" ] || { warn "No database volume for project ${COMPOSE_PROJECT_NAME:-mdmesh} was found, so none was backed up."; return 0; }
  ensure_postgres_running "the backup"
  if [ "$_config_names_checked" != 1 ]; then check_config_names final; fi
  say "Backing up the database before moving to ${REPO_VERSION} (a large one takes a while)…"
  if ! { mkdir -p -m 700 backups && rm -f -- backups/.pre-update.* \
         && size=$(mdm_psql -c 'SELECT pg_database_size(current_database())') \
         && free=$(df -B1 --output=avail backups | tail -n 1 | tr -d ' '); }; then
    _bk_stop "Could not read the database's size, or the free space in backups/ (above)."
  fi
  if [ "$free" -le "$size" ]; then
    _bk_stop "backups/ has $((free >> 20)) MiB free, and the database takes $((size >> 20)) MiB: free some space, or make backups a link to a directory on a larger disk."
  fi
  file="backups/pre-update-$(date -u +%Y%m%dT%H%M%SZ)-from-${from//[!0-9A-Za-z.+-]/_}.dump"
  if ! tmp=$(mktemp backups/.pre-update.XXXXXX) || ! docker compose exec -T postgres pg_dump -U "${DB_USER:-mdmesh}" -Fc "${DB_NAME:-mdmesh}" > "$tmp" \
     || [ ! -s "$tmp" ] || ! sync -- "$tmp" || ! mv -fT -- "$tmp" "$file"; then
    [ -z "$tmp" ] || rm -f -- "$tmp"
    _bk_stop "The database backup failed (above), and this run does not update without one."
  fi
  say "Backed up to $file. To go back to ${1:-the version it ran} with it: docs/OPERATIONS.md, Backups and restore."
}

# The agent signing checksum an earlier run verified and baked into the console (.env's, on a re-run only): a release
# check that fails this time keeps it (below).
PREV_AGENT_CK=""
if [ "$REUSE_ENV" = 1 ]; then
  # RE-RUN: reuse the existing .env verbatim — never regenerate secrets over a live deployment.
  # The pgdata volume keeps the ORIGINAL DB password (Postgres only reads POSTGRES_PASSWORD on
  # first init), so a fresh DB_PASSWORD would brick the stack; a fresh HASH_SECRET would likewise
  # invalidate every enrolled device's token. --reset opts out (see the header for when that's safe).
  say "Existing .env found — reusing it (secrets + hosting mode kept; use --reset to start over)."
  # It holds the secrets: owner-only, also when an older version or a hand edit left it looser. (Not ours to change when
  # another user owns it: say so instead.)
  if [ -O .env ]; then chmod go= .env
  elif [ -n "$(find -L .env -prune \( -perm -040 -o -perm -004 \) -print 2>/dev/null)" ]; then   # the file, not a link
    warn ".env is readable by other users, and owned by another one: run chmod 600 .env as its owner."
  fi
  if [ ! -r .env ]; then
    _envmode=$(stat -L -c %a .env 2>/dev/null || echo '?'); case "$_envmode" in *[!0-9]*) ;; *) _envmode=$(printf '%03d' "$_envmode") ;; esac
    if [ -O .env ]; then
      err "This user ($(id -un)) can't read .env (mode ${_envmode}), its own file: make it readable to you only with chmod 600 .env, then re-run."
    else
      err "This user ($(id -un)) can't read .env: it belongs to $(stat -L -c %U .env 2>/dev/null || echo another user), mode ${_envmode}."
      err "Run ./setup.sh as that user (or with sudo if root owns it)."
    fi
    exit 1
  fi
  unset VITE_AGENT_CHECKSUM; mdm_load_env .env; PREV_AGENT_CK=${VITE_AGENT_CHECKSUM:-}
  PSQL=(docker compose exec -T postgres psql -U "${DB_USER:-mdmesh}" -d "${DB_NAME:-mdmesh}")  # .env may name its own
  # This directory's own stack is expected; another directory's is never touched.
  mdm_stack_guard "${COMPOSE_PROJECT_NAME:-mdmesh}" 0
  # The version the install runs (an older .env has only SERVER_VERSION, which a one-click update pins by digest).
  _running=${CURRENT_VERSION:-${SERVER_VERSION:-}}; _running=${_running%%@*}
  version_preflight "$_running"
  pg18_preflight
  # Configuration names must keep the rule this release's migration enforces: checked while the old stack still runs.
  check_config_names early
  _env_base_url=${BASE_URL:-}
  mdm_check_current_base_url BASE_URL \
    || _bk_stop "BASE_URL in .env can't be used (why above). Enrolled devices keep the address they have: before you change it, read docs/UPGRADING.md (Unreleased or v0.7.0, the installers check BASE_URL's host)."
  [ "$BASE_URL" = "$_env_base_url" ] || setenv BASE_URL "$BASE_URL"   # the scheme was lower-cased: keep .env canonical
  HOST=${BASE_URL#*://}; HOST=${HOST%%/*}
  # The hosting mode stays the one .env has (install/lib/modes.sh); a mode given now doesn't change it.
  _asked_mode=''; if mdm_given mode; then _asked_mode=$MODE; fi
  MODE=$(mdm_mode_of_env)
  if [ -n "$_asked_mode" ] && [ "$_asked_mode" != "$MODE" ]; then
    warn "This install runs in $(mdm_mode_name "$MODE") mode, and a re-run keeps it: to move it to another, see docs/UPGRADING.md (Changing the hosting mode)."
  fi
  PROXY_BIND=${MDMESH_BIND:-$MDM_PROXY_BIND_DEFAULT}; ORIGIN_TLS=${MDMESH_ORIGIN_TLS:-0}
  # Moved out of the proxy mode with its `host` left: the edge drops it (docker/edge-peers.sh); say so here too.
  if [ "$MODE" != 3 ]; then
    case " $(printf '%s' "${TRUSTED_PROXIES:-}" | tr ',' ' ') " in
      *" host "*) warn "TRUSTED_PROXIES in .env says host, which only the proxy mode reads: the edge ignores it. Set TRUSTED_PROXIES= (docs/UPGRADING.md, Changing the hosting mode)." ;;
    esac
  fi
  mdm_mode_settings "$MODE" rerun
  mdm_ports_guard
else
  if [ "$RESET" = 1 ] && [ -f .env ]; then
    warn "--reset: regenerating .env. If the old database still exists it needs the OLD password —"
    warn "run 'docker compose down -v' first for a genuinely clean slate."
  fi
  # A new .env: no other install's containers or volumes may exist, or compose would take them over with new secrets.
  # --reset over this directory's own .env keeps its warning above instead.
  if [ "$RESET" = 1 ] && [ -f .env ]; then mdm_stack_guard mdmesh 0; else mdm_stack_guard mdmesh 1; fi
  version_preflight ""
  # --reset over an install: its database has to be on 18 as well (a new one has no volume yet: mdm_stack_guard).
  if [ -f .env ]; then pg18_preflight; fi
  mdm_mode_choose "Without Docker? Run sudo ./setup.sh --update --native (DEPLOY.md, Native)."

  DB_PASSWORD=$(rand)
  HASH_SECRET=$(rand)
  if [ -n "$REPO_VERSION" ]; then CURRENT_VERSION=$REPO_VERSION; fi   # else the heredoc's ${CURRENT_VERSION:-0.0.0}

  # Checked before .env is written, so a mistyped hostname leaves nothing behind.
  mdm_mode_questions

  # Owner-only from the start: written to a new mode-600 file (mktemp), then renamed over .env, so no other user can
  # read the secrets at any moment, and a --reset over a looser old .env does not keep its mode.
  # A failed write or an interrupt removes it (it holds the new secrets).
  _envtmp=''
  trap '[ -z "$_envtmp" ] || rm -f -- "$_envtmp"' EXIT; trap 'exit 130' INT; trap 'exit 143' TERM
  _envtmp=$(mktemp .env.new.XXXXXX)
  cat > "$_envtmp" <<EOF
DB_NAME=mdmesh
DB_USER=mdmesh
DB_PASSWORD=${DB_PASSWORD}
BASE_URL=${BASE_URL}
HASH_SECRET=${HASH_SECRET}
SECURE_ENROLLMENT=0
SITE_ADDRESS=${SITE_ADDRESS}
ACME_EMAIL=${ACME_EMAIL}
TUNNEL_TOKEN=${TUNNEL_TOKEN}
GITHUB_REPO=${GITHUB_REPO:-}
UPDATE_CHANNEL=stable
POLL_INTERVAL_HOURS=6
CURRENT_VERSION=${CURRENT_VERSION:-0.0.0}
GITHUB_TOKEN=
# Pull-based image coordinates (used when the supervisor applies an update). IMAGE_OWNER is the GHCR
# owner (lowercase); SERVER_VERSION/WEB_VERSION track the running release and are bumped by apply.sh.
IMAGE_OWNER=${IMAGE_OWNER:-local}
SERVER_VERSION=${CURRENT_VERSION:-0.0.0}
WEB_VERSION=${CURRENT_VERSION:-0.0.0}
SUPERVISOR_VERSION=${CURRENT_VERSION:-0.0.0}
AUTO_UPDATE=0
# Pin the compose identity so the supervisor drives the SAME stack the host launched.
COMPOSE_PROJECT_NAME=mdmesh
COMPOSE_FILE=${COMPOSE_FILE}
COMPOSE_PROFILES=${COMPOSE_PROFILES}
$(mdm_mode_env)
SMTP_HOST=
SMTP_PORT=25
SMTP_FROM=mdm@${HOST}
EOF
  # --reset as root (sudo) over someone's .env keeps it theirs, so their later re-runs can still read it.
  if [ "$EUID" = 0 ] && [ -f .env ]; then chown --reference=.env -- "$_envtmp"; fi
  mv -fT -- "$_envtmp" .env
  _envtmp=''; trap - INT TERM
  say "Wrote .env (secrets generated)."
fi

# Your own edge rules (site.d/*.caddy, install/lib/modes.sh): the directory and its absolute path in .env, on a new .env
# and on the first re-run of an install from before 0.6.0. A path already in .env is kept as it is.
if ! grep -q '^MDMESH_SITE_DIR=' .env; then
  mdm_site_dir
  # Not connected (it said why): left out of .env, so the next run tries again.
  if [ -n "$MDMESH_SITE_DIR" ]; then setenv MDMESH_SITE_DIR "$MDMESH_SITE_DIR"; export MDMESH_SITE_DIR; fi
fi

# The supervisor polls this repo's GitHub Releases (updater + the verified agent-APK mirror behind
# /files/agent.apk). Detect owner/repo from the git remote when not already configured — exactly
# like the native installer — and persist it so the supervisor container sees it.
if [ -z "${GITHUB_REPO:-}" ]; then
  GITHUB_REPO=$(git remote get-url origin 2>/dev/null | sed -E 's#(git@|https?://)[^/:]+[/:]##; s#\.git$##' || true)
  if [ -n "$GITHUB_REPO" ]; then setenv GITHUB_REPO "$GITHUB_REPO"; fi
fi

# Source builds (IMAGE_OWNER=local) cannot be updated by pulling images — keep the supervisor's one-click apply off
# (updates = ./setup.sh --update). A registry owner (IMAGE_OWNER=<ghcr owner>) keeps it on. version_preflight above
# derived APPLY_SUPPORTED from the IMAGE_OWNER compose sees: the loaded .env on a re-run (quotes stripped, key missing →
# unset) or the caller's env on a fresh .env (which the heredoc above wrote as ${IMAGE_OWNER:-local}) — same `:-local`
# default as docker-compose.yml.
# Persist AND export: a re-run has already exported the OLD .env value (set -a above), and compose gives the shell
# environment priority over .env, so `up` below would otherwise recreate the supervisor with the stale setting.
setenv APPLY_SUPPORTED "$APPLY_SUPPORTED"
export APPLY_SUPPORTED

# The running version. What this run builds is what it reports: the build below rebuilds every image from the
# checkout, so CURRENT_VERSION (which the supervisor compares with GitHub's latest release; a stale or placeholder 0.0.0
# shows a false "Update available") and the image tags SERVER/WEB/SUPERVISOR_VERSION (compose tags each `build:` result
# with them) all follow the checkout's latest release tag (install/lib/version.sh, the native installer's rule) on EVERY
# run, whoever owns the images. Without this an update (./setup.sh --update) builds new code into images named after an
# older version, and on a registry owner a re-run would build old code under apply.sh's newer release tag.
# version_preflight (above) has already refused an older checkout, or an untagged one, on a registry owner unless
# --allow-downgrade.
# No release tag to read (no git, no tags fetched, or the nearest tag is not release-shaped) → keep the .env values and
# warn (CURRENT_VERSION falls back to a release-shaped SERVER_VERSION, else 0.0.0); on a registry owner this is only
# reached with --allow-downgrade.
# Exported now: compose gives the shell environment priority over .env, so the build tags with them. Written to .env
# only just before `up` (_pins, below), so a failed build leaves .env naming the release that still runs.
_pins=()
if [ -n "$REPO_VERSION" ]; then
  CURRENT_VERSION=$REPO_VERSION
  SERVER_VERSION=$REPO_VERSION; WEB_VERSION=$REPO_VERSION; SUPERVISOR_VERSION=$REPO_VERSION
  _pins+=(SERVER_VERSION "$SERVER_VERSION" WEB_VERSION "$WEB_VERSION" SUPERVISOR_VERSION "$SUPERVISOR_VERSION")
  export SERVER_VERSION WEB_VERSION SUPERVISOR_VERSION
else
  # A one-click update pins the images by digest (SERVER_VERSION=<version>@sha256:…, supervisor/apply.sh). The build
  # tags what it builds with these values, and a digest can't be a build tag, so the kept values lose it.
  for _v in SERVER_VERSION WEB_VERSION SUPERVISOR_VERSION; do
    case "${!_v:-}" in *@*) printf -v "$_v" '%s' "${!_v%%@*}"; _pins+=("$_v" "${!_v}"); export "${_v?}" ;; esac
  done
  if [ -z "${CURRENT_VERSION:-}" ]; then
    if [ -n "$(mdm_version_core "${SERVER_VERSION:-}")" ]; then CURRENT_VERSION=$SERVER_VERSION; else CURRENT_VERSION=0.0.0; fi
  fi
  if [ "$APPLY_SUPPORTED" = 1 ]; then
    warn "--allow-downgrade: no release tag readable in this checkout — building this checkout's code under the kept tag ${CURRENT_VERSION} (SERVER_VERSION=${SERVER_VERSION:-latest})."
  else
    warn "Could not read a release tag from this checkout (git missing, tags not fetched, or the nearest tag is not a release version vX.Y.Z[-pre]) — keeping CURRENT_VERSION=${CURRENT_VERSION}."
  fi
fi
_pins+=(CURRENT_VERSION "$CURRENT_VERSION")
export CURRENT_VERSION

say "Checking GitHub Releases for the signed agent APK…"
# The native installer's release check (install/lib/release.sh): the latest release's manifest.json must verify with
# minisign against release/minisign.pub and belong to that release, and its APK must match the manifest's sha256; only
# then are the agent package/signing checksum + the canonical /files/agent.apk URL baked into the web build, so the
# enrollment QR matches a real, verified APK. The fetched file itself is NOT hosted here — in Docker, Caddy serves
# /files/agent.apk straight from the supervisor's verified release mirror, so the download below is verification only.
# Anonymous once the repo is public; honours GITHUB_TOKEN if set. Graceful, like native: no release, unreachable, no
# signature or minisign, or no python3/curl on the host → warn and keep the agent an earlier run verified
# (PREV_AGENT_CK: a failed check doesn't make it wrong, and the supervisor keeps serving it), else the SPA's debug defaults.
VITE_AGENT_PACKAGE=""; VITE_AGENT_CHECKSUM=""; VITE_AGENT_APK_URL=""; QR_PROBLEM=""
if [ -n "${GITHUB_REPO:-}" ] && command -v python3 >/dev/null && command -v curl >/dev/null; then
  # minisign does the verifying. As root on a Debian/Ubuntu host, install it quietly like the native installer does;
  # otherwise the warning below says how.
  if ! command -v minisign >/dev/null 2>&1 && [ "$(id -u)" = 0 ] && command -v apt-get >/dev/null 2>&1; then
    say "Installing minisign (verifies the release manifest)…"
    # apt's output is hidden (it goes to stdout); mdm_apt's own lines, saying it waits for another apt run, are not.
    # (Not again after another apt run held its lock to the end: that would wait twice more.)
    { mdm_apt install -y -qq minisign || { [ $? != "$MDM_APT_LOCKED" ] && mdm_apt update -qq && mdm_apt install -y -qq minisign; }; } >/dev/null || true
  fi
  # Still no minisign on the host: verify with the one the supervisor image ships (docker/supervisor.Dockerfile), building
  # that image now (the build below reuses it). The container gets no network and only the key and the release
  # directory, read-only.
  if ! command -v minisign >/dev/null 2>&1; then
    SUPERVISOR_IMAGE="ghcr.io/${IMAGE_OWNER:-local}/mdmesh-supervisor:${SUPERVISOR_VERSION:-${CURRENT_VERSION:-latest}}"
    say "minisign is not on this host — using the one in the supervisor image (${SUPERVISOR_IMAGE})…"
    # mdm_container_minisign -V -p PUBKEY -m FILE: minisign inside the supervisor image (only this form is supported).
    mdm_container_minisign() {
      local pub="" msg=""
      while [ $# -gt 0 ]; do
        case "$1" in
          -V) shift ;;
          -p) pub=${2:-}; shift 2 ;;
          -m) msg=${2:-}; shift 2 ;;
          *) return 2 ;;
        esac
      done
      [ -n "$pub" ] && [ -n "$msg" ] && [ -r "$pub" ] && [ -r "$msg" ] || return 2
      local pub_abs msg_dir
      pub_abs="$(cd "$(dirname -- "$pub")" && pwd)/$(basename -- "$pub")"
      msg_dir="$(cd "$(dirname -- "$msg")" && pwd)"
      docker run --rm --pull never --network none --entrypoint minisign \
        -v "${pub_abs}:/verify/minisign.pub:ro" -v "${msg_dir}:/verify/release:ro" \
        "$SUPERVISOR_IMAGE" -V -p /verify/minisign.pub -m "/verify/release/$(basename -- "$msg")"
    }
    # shellcheck disable=SC2086
    if { docker image inspect "$SUPERVISOR_IMAGE" >/dev/null 2>&1 || docker compose ${COMPOSE_ARGS[@]+"${COMPOSE_ARGS[@]}"} build supervisor >/dev/null 2>&1; } \
       && docker run --rm --pull never --network none --entrypoint minisign "$SUPERVISOR_IMAGE" -v >/dev/null 2>&1; then
      MDM_MINISIGN=mdm_container_minisign
    fi
  fi
  REL_DIR=$(mktemp -d 2>/dev/null || true)
  if [ -z "$REL_DIR" ]; then
    QR_PROBLEM="Could not create a temporary directory for the release files"
  elif mdm_fetch_release_apk "$GITHUB_REPO" ./release/minisign.pub "$REL_DIR" /dev/null; then
    if mdm_agent_ck_ok "$MDM_AGENT_CK"; then
      VITE_AGENT_PACKAGE="com.mdmesh.agent"; VITE_AGENT_CHECKSUM="$MDM_AGENT_CK"; VITE_AGENT_APK_URL="/files/agent.apk"
      say "Release APK verified (manifest signature + sha256; signing checksum ${MDM_AGENT_CK}) — the QR will point at /files/agent.apk."
    else
      QR_PROBLEM="The release manifest's APK signing checksum is malformed (not 43 base64url characters)"
    fi
  elif command -v "${MDM_MINISIGN:-minisign}" >/dev/null 2>&1; then
    QR_PROBLEM=$MDM_RELEASE_PROBLEM
  else
    QR_PROBLEM="minisign is unavailable (not on this host, and the supervisor image's could not be used), so the release manifest cannot be verified: install it (e.g. apt-get install minisign) and re-run ./setup.sh"
  fi
  [ -z "${MDM_RELEASE_NOTE:-}" ] || warn "${MDM_RELEASE_NOTE}. Set a new GITHUB_TOKEN in .env, or remove it."
  [ -z "$REL_DIR" ] || rm -rf -- "$REL_DIR"
else
  QR_PROBLEM="No GitHub repo detected (or python3/curl missing), so the release check was skipped"
fi
if [ -z "$QR_PROBLEM" ]; then :
elif mdm_agent_ck_ok "${PREV_AGENT_CK:-}"; then
  VITE_AGENT_PACKAGE="com.mdmesh.agent"; VITE_AGENT_CHECKSUM="$PREV_AGENT_CK"; VITE_AGENT_APK_URL="/files/agent.apk"
  warn "${QR_PROBLEM} — the console keeps the agent an earlier run verified (signing checksum ${PREV_AGENT_CK}); the next run checks again."
else
  warn "${QR_PROBLEM} — the console keeps its debug enrollment defaults."
fi
# For the web image build: docker-compose.yml wires these as build args (compose reads .env for substitution), so both
# this run and any later rebuild bake the same QR parameters. Written with the versions: all three or none.
_pins+=(VITE_AGENT_PACKAGE "$VITE_AGENT_PACKAGE" VITE_AGENT_CHECKSUM "$VITE_AGENT_CHECKSUM" VITE_AGENT_APK_URL "$VITE_AGENT_APK_URL")
export VITE_AGENT_PACKAGE VITE_AGENT_CHECKSUM VITE_AGENT_APK_URL

# Build, back up, write .env, then `up`, which recreates the containers (the point of no return). Until `up` the stack
# runs as it did: the build only adds images, so a failed build or backup leaves the install as it was.
say "Building the images…"
docker compose ${COMPOSE_ARGS[@]+"${COMPOSE_ARGS[@]}"} build || {
  # Only a move to another release says how to go back: a re-run on the same one has no other code to go back to.
  [ "$REUSE_ENV" != 1 ] || [ -z "$REPO_VERSION" ] || [ "$REPO_VERSION" = "$_running" ] \
    || _bk_stop "docker compose build failed (above)."
  err "docker compose build failed (above)."; err "Then re-run ./setup.sh (it reuses your .env)."; exit 1
}
if [ "$REUSE_ENV" != 1 ]; then :
elif [ -z "$REPO_VERSION" ]; then
  warn "No automatic backup: this checkout has no release tag, so setup.sh can't tell whether the version changes. To take one: docs/OPERATIONS.md, Backups and restore."
elif [ "$REPO_VERSION" != "$_running" ]; then backup_before_update "$_running"; fi
if [ "$REUSE_ENV" = 1 ] && [ "$_config_names_checked" != 1 ]; then
  if has_existing_db; then
    ensure_postgres_running "the configuration-name check"
    check_config_names final
  else
    _config_names_checked=1
  fi
fi
setenv "${_pins[@]}" || { err "Could not write .env (above). The stack was not changed: re-run ./setup.sh once fixed."; exit 1; }
say "Starting the stack…"
# shellcheck disable=SC2086
docker compose ${COMPOSE_ARGS[@]+"${COMPOSE_ARGS[@]}"} up -d \
  || { err "docker compose up failed (above). $(mdm_up_hint)"; err "Then re-run ./setup.sh (it reuses your .env)."; exit 1; }

say "Waiting for the server to finish first-boot (Liquibase)…"
BOOTED=0
for _ in $(seq 1 60); do
  sleep 5   # first: `up -d` can return before the entrypoint has removed the previous start's marker
  if docker compose exec -T server test -s /opt/mdmesh/initialized.txt 2>/dev/null; then BOOTED=1; break; fi
done
if [ "$BOOTED" != 1 ]; then
  # Hard-fail rather than seed a half-migrated database: everything after this point assumes the
  # schema exists, and continuing silently used to leave a broken install that LOOKED successful.
  err "Server did not finish first-boot within ~5 minutes. Last server logs:"
  docker compose logs --tail 40 server 2>&1 || true
  err "Fix the issue above and re-run ./setup.sh (it reuses your .env; no need to start over)."
  exit 1
fi
# The marker holds "OK" or the server's initialization error (docker/entrypoint.sh removes the previous start's marker,
# so it is this boot's). It is read as the server's own user: the volume is that account's, and the container's root
# would follow a link planted there.
INIT_RESULT=$(docker compose exec -T -u mdmesh server cat /opt/mdmesh/initialized.txt 2>/dev/null || true)
if ! grep -q '^OK' <<< "$INIT_RESULT"; then
  err "The server reported an initialization error:"
  printf '%s\n' "${INIT_RESULT:0:2000}" | tr -d '\000-\010\013-\037\177' | sed 's/^/    /'   # the server's text: no control chars
  err "Fix the issue above and re-run ./setup.sh (it reuses your .env; no need to start over)."; exit 1
fi

# Data safety: hmdm_init.en.sql is FRESH-DB-ONLY — it DELETEs configurations and re-inserts demo
# rows, so it must NEVER run against live data. The gate is the settings row (only the seed creates
# it); counting users does NOT work because Liquibase inserts the admin user on first boot.
case "$(mdm_db_state)" in
  fresh)  SEED=yes ;;
  seeded) SEED=no ;;
  inconsistent)
    err "The database has devices but no settings row. Refusing to seed (that would delete configurations)."
    err "Restore from a backup or fix the settings table by hand, then re-run ./setup.sh."; exit 1 ;;
  *)
    err "Could not read the database state (is the postgres container healthy?). Last postgres logs:"
    docker compose logs --tail 20 postgres 2>&1 || true; exit 1 ;;
esac

if [ "$SEED" = yes ]; then
  say "Seeding settings + admin…"
  ADMIN_PASSWORD=$(rand)
  RESET_TOKEN=$(openssl rand -hex 16)   # ≤40 chars (passwordresettoken column); forces a first-login change
  # Base settings/configs/system apps, then the generated admin password with a forced change on first
  # login. mdm_seed verifies its own postcondition and fails loudly — a silent half-seed used to leave
  # an install that LOOKED successful but could not enroll devices.
  if ! mdm_seed "admin@${HOST}" install/sql/hmdm_init.en.sql "$ADMIN_PASSWORD" "$RESET_TOKEN"; then
    err "Seeding failed — the install is NOT usable yet. Fix the error above and re-run ./setup.sh."; exit 1
  fi
else
  say "Existing data found — skipping the seed; logins and configurations untouched."
  say "  (To start from scratch instead: 'docker compose down -v' — destroys ALL data — then './setup.sh --reset'.)"
fi

# Idempotent repairs that must run on EVERY install/upgrade, fresh or not (shared with the native installer). See
# install/sql/post_seed.sql for each repair and its rationale.
if ! mdm_post_seed install/sql/post_seed.sql; then
  err "Post-seed repairs failed. Fix the error above and re-run ./setup.sh."; exit 1
fi

# The edge too: MDMesh is reached only through it. Checked after the seed and the repairs, which don't need it, so the
# database is right either way; a failure still prints what follows (a new admin password is shown only here), then
# fails the run.
EDGE_UP=1
mdm_edge_up || EDGE_UP=0
# An edge that lost its ports earlier (a console update on a list that leaves the domain file out).
if [ "$MODE" = 2 ] && ! mdm_list_has_domain && [ -z "$(mdm_edge_ports)" ]; then
  ENTRY="no port 80 or 443 found published"
  EXTRA_NOTE="Unless something of yours forwards ${HOST} to the edge, set in .env  COMPOSE_FILE='${COMPOSE_FILE}:docker-compose.domain.yml'  and run ./setup.sh again, before any update or rollback in the console."
fi

echo
if [ "$EDGE_UP" = 1 ]; then
  say "== MDMesh is up =="
else
  err "== MDMesh is installed, but its edge is not up (above), so it can't be reached yet. Fix that, then run"
  err "   ./setup.sh again (it reuses your .env; the details below stay valid). =="
fi
echo "  Console:        ${BASE_URL}"
echo "  REST API base:  ${BASE_URL}/rest"
echo "  Recovery page:  ${BASE_URL}/recovery"
echo "  Login:          admin"
if [ "$SEED" = yes ]; then
  echo "  Password:       ${ADMIN_PASSWORD}   (temporary)"
else
  echo "  Password:       (unchanged — use your existing admin credentials)"
fi
echo
echo "  Access is via the URL above only — Postgres and the server publish no host ports;"
echo "  the edge (Caddy) is the single entry point (${ENTRY})."
echo
if [ "$SEED" = yes ]; then
  warn "Save that password now — it is not stored anywhere in clear text."
  warn "Sign in with the temporary password — you'll be required to set your own on first login."
  echo
fi
echo "Next: $EXTRA_NOTE"
if [ "$MODE" = 3 ] && [ "$ORIGIN_TLS" = 1 ]; then
  echo "      Your proxy trusts MDMesh's CA: docker compose cp caddy:/data/caddy/pki/authorities/local/root.crt ./mdmesh-origin-ca.crt"
fi
if [ -n "${VITE_AGENT_CHECKSUM:-}" ] && [ -z "$QR_PROBLEM" ]; then
  echo "Agent APK: ${BASE_URL}/files/agent.apk (served from the supervisor's verified release mirror; the enrollment QR is baked to match)."
elif [ -n "${VITE_AGENT_CHECKSUM:-}" ]; then
  echo "Agent APK: ${BASE_URL}/files/agent.apk (served from the supervisor's verified release mirror; the release check failed, so the enrollment QR keeps the agent an earlier run verified)."
else
  echo "No release agent verified yet, so the console's enrollment QR expects a debug agent: re-run ./setup.sh once the release check passes."
fi
# Not reachable without its edge: the run fails, after the details above.
[ "$EDGE_UP" = 1 ] || exit 1
