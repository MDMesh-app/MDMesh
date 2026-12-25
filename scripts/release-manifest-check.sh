#!/usr/bin/env bash
# The signed manifest's contract, end to end, without a registry: release/build-manifest.sh writes it, minisign signs it
# (a throwaway key), and then
#   - quickstart.sh's own verification functions (the "release verification" block, run as they are) accept it, and
#     refuse it tampered with or signed by another key;
#   - they read the version, the three image digests and each downloaded file's SHA-256 from it;
#   - supervisor/lib.js imagePins (what apply.sh is handed) reads the same three refs;
#   - release/image-digest.sh pins an index only when it holds one image per platform asked for, and exactly the
#     tested builds when they are named (docker stubbed);
#   - the fields older supervisors and the installers read (components.serverImage/webImage/apk) are unchanged;
#   - quickstart.sh's copy of the release key and its file list match release/minisign.pub and build-manifest.sh;
#   - securityReleases is CHANGELOG.md's list (release/security-releases.py: a version with a Security heading), the
#     release workflow's check refuses a manifest whose list differs, and the rule itself holds on a fixture changelog;
#   - the manifest records quickstart.sh's own SHA-256, and release.yml publishes quickstart.sh as a release asset;
#   - docs/UPGRADING.md's PostgreSQL 18 block runs scripts/pg-upgrade-18.sh only when it matches the signed manifest;
#   - DEPLOY.md carries the one install block and shortcut, with release/minisign.pub's key, and the manifest's
#     version line is what that block checks; README.md runs the latest release's quickstart.sh asset, never main's;
#   - each host kind's signature check: install/lib/release.sh and setup.sh's release check with minisign, with only
#     the supervisor image's (OpenSSL 1.1.1, apt failing) or none, and quickstart.sh's with OpenSSL 3, 1.1.1 or none.
# Needs bash, python3, node, openssl and minisign. Run from anywhere: scripts/release-manifest-check.sh
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d)
cleanup() {
  rm -f -- "$T/manifest.json" "$T/manifest.json.minisig" "$T/k.pub" "$T/k.key" "$T/x.pub" "$T/x.key" \
    "$T/agent.apk" "$T/tampered.json" "$T/qs.sh" "$T/changelog.md" "$T/sec.json" "$T/sec.out" "$T/inspect.json" \
    "$T/bin/docker" "$T/old.json" "$T/rc/apk-checksum.sh" "$T/rc/agent-signature-checksum" \
    "$T/bin/curl" "$T/rel.json" "$T/fetch.urls" "$T/fetch.log" "$T/fetch/agent.apk" "$T/fetch/manifest.json" \
    "$T/fetch/manifest.json.minisig" "$T/fetch/release.json" "$T/fetch.5xx" "$T/fetch.problem" "$T/up/bin/curl" \
    "$T/up/block.sh" "$T/up/out" "$T/up/pg-upgrade-18.sh" "$T/up/.env" "$T/tc.minisig" "$T/rcm/manifest.json" \
    "$T/bin/gh" "$T/gh.log" "$T/pub.out" "$T/publish.sh" "$T/latest.sh" "$T/latest.out" "$T/gate.sh" "$T/newer.sh" "$T/newer2.sh"
  [ ! -d "$T/ms" ] || rm -r -- "$T/ms"
  [ ! -d "$T/g" ] || rm -r -- "$T/g"
  [ ! -d "$T/mf" ] || rm -r -- "$T/mf"
  [ ! -d "$T/rct" ] || rm -rf -- "$T/rct"
  rmdir -- "$T/bin" "$T/rc" "$T/rcm" "$T/fetch" "$T/up/bin" "$T/up" "$T" 2>/dev/null || true
}
trap cleanup EXIT
fail() { echo "release-manifest-check: $*" >&2; exit 1; }
command -v minisign >/dev/null || { echo "release-manifest-check: minisign is required" >&2; exit 2; }

O=example-owner
D1=sha256:$(printf '1%.0s' $(seq 64)); D2=sha256:$(printf '2%.0s' $(seq 64)); D3=sha256:$(printf '3%.0s' $(seq 64))
head -c 4096 /dev/urandom > "$T/agent.apk"
P2=linux/amd64,linux/arm64
( cd "$T" && "$ROOT/release/build-manifest.sh" 9.8.7 stable "ghcr.io/$O/mdmesh-server:9.8.7" "ghcr.io/$O/mdmesh-web:9.8.7" \
    agent.apk 90807 CKSUM 1.5 "ghcr.io/$O/mdmesh-server@$D1" "ghcr.io/$O/mdmesh-web@$D2" "ghcr.io/$O/mdmesh-supervisor@$D3" "$P2" ) >/dev/null
# A ref outside the image's repository, or not a digest, is refused at build time.
( cd "$T" && ! "$ROOT/release/build-manifest.sh" 9.8.7 stable "ghcr.io/$O/mdmesh-server:9.8.7" "ghcr.io/$O/mdmesh-web:9.8.7" \
    agent.apk 90807 CKSUM 1.5 "ghcr.io/other/mdmesh-server@$D1" "ghcr.io/$O/mdmesh-web@$D2" "ghcr.io/$O/mdmesh-supervisor@$D3" "$P2" ) 2>/dev/null \
  || fail "build-manifest.sh accepted a server digest from another repository"
( cd "$T" && ! "$ROOT/release/build-manifest.sh" 9.8.7 stable "ghcr.io/$O/mdmesh-server:9.8.7" "ghcr.io/$O/mdmesh-web:9.8.7" \
    agent.apk 90807 CKSUM 1.5 "ghcr.io/$O/mdmesh-server:9.8.7" "ghcr.io/$O/mdmesh-web@$D2" "ghcr.io/$O/mdmesh-supervisor@$D3" "$P2" ) 2>/dev/null \
  || fail "build-manifest.sh accepted a tag where a digest belongs"
# The image platforms (components.platforms) are distinct linux/<arch> names, linux/amd64 among them.
for bad in linux/arm64 'linux/amd64, linux/arm64' amd64,arm64 '' linux/amd64,linux/amd64 linux/amd64,linux/arm64,linux/amd64; do
  ( cd "$T" && ! "$ROOT/release/build-manifest.sh" 9.8.7 stable "ghcr.io/$O/mdmesh-server:9.8.7" "ghcr.io/$O/mdmesh-web:9.8.7" \
      agent.apk 90807 CKSUM 1.5 "ghcr.io/$O/mdmesh-server@$D1" "ghcr.io/$O/mdmesh-web@$D2" "ghcr.io/$O/mdmesh-supervisor@$D3" "$bad" ) 2>/dev/null \
    || fail "build-manifest.sh accepted the platforms '$bad'"
done

# The digests release.yml pins come from release/image-digest.sh: a registry index (docker stubbed with its inspect
# output) is pinned only when it holds exactly one image for each platform asked for.
mkdir "$T/bin"
# shellcheck disable=SC2016  # the stub expands it when it runs
printf '#!/bin/sh\ncat "$MDM_FAKE_INSPECT"\n' > "$T/bin/docker"; chmod +x "$T/bin/docker"
plat() { printf '{"mediaType":"application/vnd.oci.image.manifest.v1+json","digest":"sha256:%s","platform":{"os":"%s","architecture":"%s"%s}}' \
  "$(printf %064d 0 | tr 0 "$1")" "$2" "$3" "${4:+,\"variant\":\"$4\"}"; }
index() { local IFS=,; printf '{"mediaType":"application/vnd.oci.image.index.v1+json","digest":"%s","manifests":[%s]}' "$D1" "$*"; }
digest_of() { MDM_FAKE_INSPECT="$T/inspect.json" PATH="$T/bin:$PATH" "$ROOT/release/image-digest.sh" "ghcr.io/$O/mdmesh-server:9.8.7" "$@"; }
index "$(plat a linux amd64)" "$(plat b linux arm64 v8)" > "$T/inspect.json"
[ "$(digest_of linux/amd64 linux/arm64)" = "$D1" ] || fail "image-digest.sh refused an amd64 + arm64 index"
[ "$(digest_of)" = "$D1" ] || fail "image-digest.sh without platforms refused an index"
# Each platform pinned to the build that was tested (os/arch=digest): exactly those images, and nothing else.
DA=sha256:$(printf %064d 0 | tr 0 a); DB=sha256:$(printf %064d 0 | tr 0 b); DC=sha256:$(printf %064d 0 | tr 0 c)
[ "$(digest_of "linux/amd64=$DA" "linux/arm64=$DB")" = "$D1" ] || fail "image-digest.sh refused the index of the tested builds"
! digest_of "linux/amd64=$DA" "linux/arm64=$DC" 2>/dev/null || fail "image-digest.sh pinned an index holding another arm64 build"
! digest_of "linux/amd64=sha256:abc" linux/arm64 2>/dev/null || fail "image-digest.sh accepted a malformed child digest"
! digest_of "linux/amd64=$DA" "linux/amd64=$DA" 2>/dev/null || fail "image-digest.sh accepted a platform given twice"
! digest_of linux/amd64 linux/amd64 linux/arm64 2>/dev/null || fail "image-digest.sh accepted a platform asked for twice"
index "$(plat a linux amd64)" "$(plat b linux arm64 v8)" "$(plat c unknown unknown)" > "$T/inspect.json"
! digest_of "linux/amd64=$DA" "linux/arm64=$DB" 2>/dev/null || fail "image-digest.sh pinned an index with an extra manifest"
[ "$(digest_of linux/amd64 linux/arm64)" = "$D1" ] || fail "image-digest.sh without child digests refused attestation entries"
index "$(plat a linux amd64)" "$(plat c unknown unknown)" > "$T/inspect.json"
! digest_of linux/amd64 linux/arm64 2>/dev/null || fail "image-digest.sh pinned an index without arm64"
index "$(plat a linux amd64)" "$(plat b linux amd64)" "$(plat c linux arm64)" > "$T/inspect.json"
! digest_of linux/amd64 linux/arm64 2>/dev/null || fail "image-digest.sh pinned an index with two amd64 images"
printf '{"mediaType":"application/vnd.docker.distribution.manifest.v2+json","digest":"%s"}' "$D2" > "$T/inspect.json"
! digest_of linux/amd64 linux/arm64 2>/dev/null || fail "image-digest.sh pinned a single-platform image as multi-platform"
[ "$(digest_of)" = "$D2" ] || fail "image-digest.sh without platforms refused a single-platform image"
printf '{"digest":"sha256:abc"}' > "$T/inspect.json"
! digest_of 2>/dev/null || fail "image-digest.sh accepted a malformed digest"
: > "$T/inspect.json"
! digest_of 2>/dev/null || fail "image-digest.sh printed a digest for a failed inspect"

# The recorded APK signing checksum (release/agent-signature-checksum), which release.yml bakes into the web image and
# holds the signed APK to: apk-checksum.sh --recorded prints its one value, a 43-character base64url SHA-256.
ck=$("$ROOT/release/apk-checksum.sh" --recorded) || fail "apk-checksum.sh --recorded failed"
[[ "$ck" =~ ^[A-Za-z0-9_-]{43}$ ]] || fail "release/agent-signature-checksum does not hold one base64url SHA-256 (got '$ck')"
[ "$ck" = "$(grep -v '^#' "$ROOT/release/agent-signature-checksum" | grep .)" ] || fail "apk-checksum.sh --recorded is not the file's value"
# It takes exactly one value line: comments (indented ones too) and blank lines aside; two values, or none, fail.
mkdir "$T/rc"; cp "$ROOT/release/apk-checksum.sh" "$T/rc/"
printf '# c\n\n  # indented c\n%s\n\n' "$ck" > "$T/rc/agent-signature-checksum"
[ "$("$T/rc/apk-checksum.sh" --recorded)" = "$ck" ] || fail "apk-checksum.sh --recorded refused comments and blank lines"
printf '# c\n%s\n%s\n' "$ck" "$ck" > "$T/rc/agent-signature-checksum"
! "$T/rc/apk-checksum.sh" --recorded 2>/dev/null || fail "apk-checksum.sh --recorded accepted two value lines"
printf '# c\n   # %s\n' "$ck" > "$T/rc/agent-signature-checksum"
! "$T/rc/apk-checksum.sh" --recorded 2>/dev/null || fail "apk-checksum.sh --recorded took a value from an indented comment"
printf '%s \n' "$ck" > "$T/rc/agent-signature-checksum"
! "$T/rc/apk-checksum.sh" --recorded 2>/dev/null || fail "apk-checksum.sh --recorded accepted a malformed line"

# securityReleases: derived from CHANGELOG.md by build-manifest.sh, and checked by release.yml.
[ "$(python3 -c 'import json,sys; print(json.dumps(json.load(open(sys.argv[1]))["securityReleases"]))' "$T/manifest.json")" \
    = "$("$ROOT/release/security-releases.py" "$ROOT/CHANGELOG.md")" ] || fail "securityReleases is not CHANGELOG.md's list"
"$ROOT/release/security-releases.py" --check "$T/manifest.json" > "$T/sec.out" || fail "security-releases.py --check refused a good manifest"
python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); m["securityReleases"]=m["securityReleases"][:-1]; json.dump(m,open(sys.argv[2],"w"))' \
  "$T/manifest.json" "$T/sec.json"
! "$ROOT/release/security-releases.py" --check "$T/sec.json" 2> "$T/sec.out" || fail "security-releases.py --check accepted a short list"
python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); del m["securityReleases"]; json.dump(m,open(sys.argv[2],"w"))' \
  "$T/manifest.json" "$T/sec.json"
! "$ROOT/release/security-releases.py" --check "$T/sec.json" 2> "$T/sec.out" || fail "security-releases.py --check accepted a manifest without the list"
# The rule on a fixture changelog: a "Security" heading line (with "(…)" or ": …", or as a markdown heading) marks its
# release; an indented or inline "Security", one in fenced code, Unreleased, and the Older releases section don't;
# --upto stops at a version.
cat > "$T/changelog.md" <<'MD'
# Changelog

## Unreleased

Security
- Not released yet.

## v1.3.0 — 2030-01-03

New
- Security keys can be rotated.
- Something
  Security

## v1.2.1 — 2030-01-02

### Security (agent 1.2.1)
- A fix.

## v1.2.0 — 2030-01-01

Fixes
- Something.

```
Security
```

Security: one fix
- A fix.

## v1.10.0 — 2030-02-01

Security
- A fix.

## v1.0.0 — 2029-12-01

```
Security
```

## Older releases

Security
MD
[ "$("$ROOT/release/security-releases.py" "$T/changelog.md")" = '["1.2.0", "1.2.1", "1.10.0"]' ] \
  || fail "security-releases.py: wrong list for the fixture changelog: $("$ROOT/release/security-releases.py" "$T/changelog.md")"
[ "$("$ROOT/release/security-releases.py" --upto 1.3.0 "$T/changelog.md")" = '["1.2.0", "1.2.1"]' ] \
  || fail "security-releases.py --upto: wrong list for the fixture changelog"
[ "$("$ROOT/release/security-releases.py" --upto 1.2.0 "$T/changelog.md")" = '["1.2.0"]' ] \
  || fail "security-releases.py --upto: a version is its own security release"

# Release candidates (RELEASING.md). release/version.sh: X.Y.Z, and X.Y.0-rc.N at 10 − N below its release; a patch
# above 89, an RC of a patch, N outside 1-9 and anything else are refused.
for p in 0.6.4=604 0.6.89=689 0.7.0-rc.1=691 0.7.0-rc.9=699 0.7.0=700 1.0.0-rc.1=9991; do
  [ "$("$ROOT/release/version.sh" "${p%=*}")" = "${p#*=}" ] || fail "version.sh ${p%=*} is not ${p#*=}"
done
for bad in 0.6.90 0.7.1-rc.1 0.7.0-rc.0 0.7.0-rc.10 0.7.0-beta.1 0.07.0 1.2; do
  ! "$ROOT/release/version.sh" "$bad" 2>/dev/null || fail "version.sh accepted $bad"
done
# An RC's manifest (channel beta, as release.yml passes it): its securityReleases are its release's.
mkdir "$T/rcm"
( cd "$T/rcm" && "$ROOT/release/build-manifest.sh" 9.9.0-rc.1 beta "ghcr.io/$O/mdmesh-server:9.9.0-rc.1" "ghcr.io/$O/mdmesh-web:9.9.0-rc.1" \
    "$T/agent.apk" 90891 CKSUM 1.5 "ghcr.io/$O/mdmesh-server@$D1" "ghcr.io/$O/mdmesh-web@$D2" "ghcr.io/$O/mdmesh-supervisor@$D3" "$P2" ) >/dev/null \
  || fail "build-manifest.sh refused a release candidate"
python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); assert (m["version"], m["channel"]) == ("9.9.0-rc.1", "beta")' "$T/rcm/manifest.json" \
  || fail "a release candidate's manifest has the wrong version or channel"
"$ROOT/release/security-releases.py" --check "$T/rcm/manifest.json" > "$T/sec.out" || fail "security-releases.py --check refused an RC's manifest"
# release.yml's steps, run as GitHub runs them (bash -e), with gh stubbed: what it was asked is in $T/gh.log.
step_run() {  # step_run NAME: the run: script of release.yml's step NAME
  python3 - "$ROOT/.github/workflows/release.yml" "$1" <<'PY'
import sys
lines = open(sys.argv[1]).read().splitlines()
i = next(i for i, l in enumerate(lines) if l.strip() == "- name: " + sys.argv[2])
i = next(j for j in range(i + 1, len(lines)) if lines[j].strip() == "run: |")
indent = lambda l: len(l) - len(l.lstrip())
body = []
for l in lines[i + 1:]:
    if l.strip() and indent(l) <= indent(lines[i]): break
    body.append(l)
cut = min(indent(l) for l in body if l.strip())
print("\n".join(l[cut:] for l in body))
PY
}
# shellcheck disable=SC2016  # the stub expands them when it runs
printf '%s\n' '#!/bin/sh' 'echo "$*" >> "$GH_LOG"' \
  'case "$1 $2" in "release view"*) echo "${FAKE_PRE:-true}" ;; api*) [ -z "${FAKE_API_DOWN:-}" ] || exit 1; echo "${FAKE_LATEST:-v1.0.0}" ;; esac' > "$T/bin/gh"
chmod +x "$T/bin/gh"
step_run 'Publish the release' > "$T/publish.sh"
publish() { : > "$T/gh.log"; REF_NAME=$1 GITHUB_REPOSITORY=o/r GH_LOG="$T/gh.log" PATH="$T/bin:$PATH" bash -e "$T/publish.sh" > "$T/pub.out" 2>&1; }
publish v9.9.0-rc.1 && grep -qx 'release edit v9.9.0-rc.1 -R o/r --draft=false --prerelease --latest=false' "$T/gh.log" \
  || fail "release.yml did not publish a release candidate as a pre-release that isn't latest"
publish v9.8.7 && grep -qx 'release edit v9.8.7 -R o/r --draft=false --latest' "$T/gh.log" \
  || fail "release.yml did not publish a release as latest"
{ ! publish '' && ! grep -q edit "$T/gh.log"; } || fail "release.yml published with no tag name"
! FAKE_PRE=false publish v9.9.0-rc.1 || fail "release.yml's tripwire missed an RC out as a stable release"
! FAKE_LATEST=v9.9.0-rc.1 publish v9.9.0-rc.1 || fail "release.yml's tripwire missed an RC out as latest"
! FAKE_API_DOWN=1 publish v9.9.0-rc.1 || fail "release.yml's tripwire passed an RC it could not read back"
# :latest stays for an RC: the step stops before docker (the stub fails here, MDM_FAKE_INSPECT unset).
step_run 'Move :latest to this release' > "$T/latest.sh"
VERSION=9.9.0-rc.1 OWNER=o PATH="$T/bin:$PATH" bash -e "$T/latest.sh" > "$T/latest.out" 2>&1 \
  || fail "release.yml's Move :latest went on for a release candidate: $(cat "$T/latest.out")"
# The manifest's channel: beta for an RC, stable otherwise (build-manifest.sh, sign-manifest.sh and sudo stubbed).
mkdir -p "$T/mf/release" "$T/mf/bin"
# shellcheck disable=SC2016  # the stubs expand them when they run
printf '%s\n' '#!/bin/sh' 'echo "$2" > channel' > "$T/mf/release/build-manifest.sh"
printf '#!/bin/sh\n' | tee "$T/mf/release/sign-manifest.sh" > "$T/mf/bin/sudo"
chmod +x "$T/mf/release/build-manifest.sh" "$T/mf/release/sign-manifest.sh" "$T/mf/bin/sudo"
step_run 'Build + sign manifest' > "$T/mf/step.sh"
for p in 9.9.0-rc.1=beta 9.8.7=stable; do
  ( cd "$T/mf" && VERSION=${p%=*} PATH="$T/mf/bin:$PATH" bash -e step.sh ) && [ "$(cat "$T/mf/channel")" = "${p#*=}" ] \
    || fail "release.yml's manifest for ${p%=*} is not on channel ${p#*=}"
done
# The README images (and their PR) are the latest release's: release.yml skips both jobs for an RC. No runner here to
# evaluate the expression, so this holds the job's if: line to the one that does.
python3 - "$ROOT/.github/workflows/release.yml" <<'PY' || fail "release.yml's readme-images job no longer skips a release candidate"
import sys
lines = open(sys.argv[1]).read().splitlines()
job = lines[lines.index("  readme-images:") + 1:]
job = job[:next(i for i, l in enumerate(job) if l.startswith("  ") and not l.startswith("    "))]
sys.exit(0 if "    if: ${{ !contains(github.ref_name, '-') }}" in job else 1)
PY
# The gate and the release job's check: an RC is X.Y.0-rc.N (version.sh's rules) on main, before its release exists.
step_run 'Tagged commit is on main or its maint branch' > "$T/gate.sh"
step_run 'Version is newer than every earlier release' > "$T/newer.sh"
step_run 'Version is still newer than every earlier release' > "$T/newer2.sh"
mkdir -p "$T/g/release" && cp "$ROOT/release/version.sh" "$T/g/release/"
gitg() { git -C "$T/g" -c user.name=t -c user.email=t@example.invalid "$@"; }
gitg init -q && gitg commit -q --allow-empty -m main && gitg update-ref refs/remotes/origin/main HEAD
gitg tag v9.8.7 && gitg remote add origin "$T/g"
gate() { ( cd "$T/g" && REF_NAME=$1 RUNNER_TEMP="$T/g" GITHUB_OUTPUT="$T/g/out" bash -e "$T/$2.sh" ) > "$T/g/log" 2>&1; }
for s in gate newer newer2; do gate v9.9.0-rc.1 "$s" || fail "release.yml ($s) refused an RC on main: $(cat "$T/g/log")"; done
for bad in v9.9.0-rc.10 v9.9.1-rc.1; do ! gate "$bad" gate || fail "release.yml's gate accepted $bad"; done
gitg tag v9.9.0
for s in newer newer2; do ! gate v9.9.0-rc.1 "$s" || fail "release.yml ($s) accepted an RC after its release"; done
gitg commit -q --allow-empty -m off-main
{ ! gate v9.10.0-rc.1 gate && grep -q 'cut from main only' "$T/g/log"; } || fail "release.yml's gate did not refuse an RC off main"

minisign -G -W -p "$T/k.pub" -s "$T/k.key" >/dev/null
minisign -S -s "$T/k.key" -m "$T/manifest.json" >/dev/null
minisign -G -W -p "$T/x.pub" -s "$T/x.key" >/dev/null

# quickstart.sh's verification functions, exactly as the script defines them.
sed -n '/^# >>> release verification >>>$/,/^# <<< release verification <<<$/p' "$ROOT/quickstart.sh" > "$T/qs.sh"
[ -s "$T/qs.sh" ] || fail "quickstart.sh has no release verification block"
# shellcheck source=/dev/null
. "$T/qs.sh"

[ "$MDM_RELEASE_PUBKEY_DEFAULT" = "$(sed -n 2p "$ROOT/release/minisign.pub")" ] \
  || fail "quickstart.sh's MDM_RELEASE_PUBKEY_DEFAULT is not the key line of release/minisign.pub: copy it over"
want_files=$(python3 -c 'import re,sys; s=open(sys.argv[1]).read(); print(" ".join(re.search(r"QUICKSTART_FILES = \[(.*?)\]", s, re.S).group(1).replace("\"","").replace(",","").split()))' "$ROOT/release/build-manifest.sh")
[ "$want_files" = "$MDM_QUICKSTART_FILES" ] \
  || fail "quickstart.sh's MDM_QUICKSTART_FILES ($MDM_QUICKSTART_FILES) differ from build-manifest.sh's QUICKSTART_FILES ($want_files)"

PK=$(sed -n 2p "$T/k.pub")
mdm_minisign_verify "$PK" "$T/manifest.json" "$T/manifest.json.minisig" || fail "a good signature was refused"
sed 's/9\.8\.7/9.8.8/' "$T/manifest.json" > "$T/tampered.json"
! mdm_minisign_verify "$PK" "$T/tampered.json" "$T/manifest.json.minisig" 2>/dev/null || fail "a tampered manifest verified"
! mdm_minisign_verify "$(sed -n 2p "$T/x.pub")" "$T/manifest.json" "$T/manifest.json.minisig" 2>/dev/null \
  || fail "a manifest signed by another key verified"
# The trusted comment is signed too (the global signature): a changed one is refused.
sed '3s/$/ changed/' "$T/manifest.json.minisig" > "$T/tc.minisig"
err=$(mdm_minisign_verify "$PK" "$T/manifest.json" "$T/tc.minisig" 2>&1) && fail "a signature with a changed trusted comment verified"
[ "$err" = "the signature's trusted comment does not verify" ] || fail "a changed trusted comment was refused saying: $err"

# The same through mdm_verify_manifest: openssl when it can (3.0+), else minisign (other hosts: below).
mdm_verify_manifest "$PK" "$T/manifest.json" "$T/manifest.json.minisig" || fail "mdm_verify_manifest refused a good signature"

[ "$(mdm_manifest_field "$T/manifest.json" version '[0-9A-Za-z.+-]+')" = 9.8.7 ] || fail "version not read"
[ "$(mdm_manifest_field "$T/manifest.json" server "$MDM_IMAGE_REF_ERE")" = "ghcr.io/$O/mdmesh-server@$D1" ] || fail "server ref not read"
[ "$(mdm_manifest_field "$T/manifest.json" web "$MDM_IMAGE_REF_ERE")" = "ghcr.io/$O/mdmesh-web@$D2" ] || fail "web ref not read"
[ "$(mdm_manifest_field "$T/manifest.json" supervisor "$MDM_IMAGE_REF_ERE")" = "ghcr.io/$O/mdmesh-supervisor@$D3" ] || fail "supervisor ref not read"
# The platforms the quick start checks the host against; a manifest without them (before Arm64 images) is linux/amd64 only.
mdm_manifest_has_platform "$T/manifest.json" linux/arm64 || fail "the quick start does not read linux/arm64 from the manifest"
mdm_manifest_has_platform "$T/manifest.json" linux/amd64 || fail "the quick start does not read linux/amd64 from the manifest"
! mdm_manifest_has_platform "$T/manifest.json" linux/arm || fail "the quick start matched linux/arm against linux/arm64"
python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); del m["components"]["platforms"]; open(sys.argv[2],"w").write(json.dumps(m, indent=2))' \
  "$T/manifest.json" "$T/old.json"
mdm_manifest_has_platform "$T/old.json" linux/amd64 || fail "a manifest without platforms is not linux/amd64"
! mdm_manifest_has_platform "$T/old.json" linux/arm64 || fail "a manifest without platforms counted as linux/arm64"
[ "$(mdm_manifest_platforms "$T/manifest.json")" = "$P2" ] || fail "the quick start does not print the manifest's platforms"
[ "$(mdm_manifest_platforms "$T/old.json")" = linux/amd64 ] || fail "the quick start does not print linux/amd64 for a manifest without platforms"
grep -q '^  "files": {$' "$T/manifest.json" || fail "quickstart.sh would not find the files block"
for f in $MDM_QUICKSTART_FILES quickstart.sh scripts/pg-upgrade-18.sh; do
  [ "$(mdm_manifest_field "$T/manifest.json" "$f" "$MDM_SHA256_ERE")" = "$(mdm_sha256 "$ROOT/$f")" ] || fail "sha256 of $f not read or wrong"
done
# The release asset quickstart.sh, which README.md and DEPLOY.md's install block download, is in the files: list of
# release.yml's GitHub Release step.
awk '/^ +files: \|$/ { on = 1; next } on && /^ +[a-z0-9._-]+$/ { print $1; next } { on = 0 }' \
    "$ROOT/.github/workflows/release.yml" | grep -qx 'quickstart\.sh' \
  || fail "release.yml no longer uploads quickstart.sh as a release asset"
# DEPLOY.md's install block greps this exact version line (grep -qxF '  "version": "X.Y.Z",').
grep -qxF '  "version": "9.8.7",' "$T/manifest.json" || fail "the manifest's version line is not what the install block greps for"
# DEPLOY.md has the install block and the unchecked shortcut once each, and the block's key is the release key.
# README.md's quick start is the one-line command that runs the latest release's quickstart.sh asset (never main's).
python3 - "$ROOT" "$(sed -n 2p "$ROOT/release/minisign.pub")" <<'PY' || fail "README.md / DEPLOY.md install commands (details above)"
import re, sys
root, key = sys.argv[1], sys.argv[2]
def bash_blocks(name):
    return re.findall(r"```bash\n(.*?)```", open(f"{root}/{name}").read(), re.S)
found = bash_blocks("DEPLOY.md")
checked = [b for b in found if "minisign -V -m" in b]
shortcut = [b for b in found if "/refs/tags/$t/quickstart.sh" in b]
if len(checked) != 1 or len(shortcut) != 1:
    sys.exit(f"DEPLOY.md: expected one install block and one shortcut, found {len(checked)} and {len(shortcut)}")
keys = re.findall(r"-P (\S+)", checked[0])
if keys != [key]: sys.exit(f"install block key {keys} is not release/minisign.pub's {key}")
pg = [b for b in bash_blocks("docs/UPGRADING.md") if "minisign -V -m" in b]
if len(pg) != 1 or re.findall(r"-P (\S+)", pg[0]) != [key]:
    sys.exit("docs/UPGRADING.md: expected one checked PostgreSQL 18 block, with release/minisign.pub's key")
one_liner = "bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)\n"
readme = [b for b in bash_blocks("README.md") if "quickstart.sh" in b]
if readme != [one_liner]:
    sys.exit(f"README.md: expected one quick-start block, exactly {one_liner.strip()!r}; found {readme}")
PY

# shellcheck disable=SC2016  # the JavaScript is single-quoted on purpose
node -e '
  const { imagePins, imageTags, apkAsset } = require(process.argv[1] + "/supervisor/lib.js");
  const m = JSON.parse(require("fs").readFileSync(process.argv[2], "utf8"));
  const o = process.argv[3], want = { server: `ghcr.io/${o}/mdmesh-server@${process.argv[4]}`,
    web: `ghcr.io/${o}/mdmesh-web@${process.argv[5]}`, supervisor: `ghcr.io/${o}/mdmesh-supervisor@${process.argv[6]}` };
  const got = imagePins(m, o);
  if (JSON.stringify(got) !== JSON.stringify(want)) { console.error("imagePins:", got); process.exit(1); }
  // What a supervisor before 0.5.0 reads (imageTags, apkAsset) is still there, in the same shape.
  const t = imageTags(m);
  if (t.version !== "9.8.7" || t.serverImage !== `ghcr.io/${o}/mdmesh-server:9.8.7` || t.webImage !== `ghcr.io/${o}/mdmesh-web:9.8.7`) process.exit(2);
  if (!apkAsset({ assets: [{ name: "agent.apk", browser_download_url: "https://x/agent.apk" }] }, m)) process.exit(3);
' "$ROOT" "$T/manifest.json" "$O" "$D1" "$D2" "$D3" || fail "supervisor/lib.js does not read the manifest as expected"
# What setup.sh --update reads: the commit, which is the checkout's.
[ "$(mdm_manifest_field "$T/manifest.json" commit '[0123456789abcdef]{40}' || true)" = "$(git -C "$ROOT" rev-parse HEAD)" ] \
  || fail "the manifest's commit is not the checkout's HEAD, or setup.sh --update can't read it"
# What install/lib/release.sh reads (setup.sh and the native installer).
python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); a=m["components"]["apk"]; assert m["version"]=="9.8.7" and a["sha256"] and a["signatureChecksum"]=="CKSUM"' "$T/manifest.json" \
  || fail "the installers' fields changed"
# install/lib/release.sh fetches the agent of the checkout's release (the native installer passes it), never a newer
# one; the latest release's only without a version, or when that release isn't published (404). curl stubbed: GitHub
# answers HTTP FAKE_CODE (default 503) to the first FAKE_5XX requests for a URL matching FAKE_5XX_ON (default: the
# release lookups), and the stub tries again only when given --retry, and for a code curl doesn't count as transient
# only with -f and --retry-all-errors too, as curl does. Its --help lists --retry-all-errors, as a current curl's does;
# with FAKE_OLD_CURL set it doesn't, and the stub refuses the option (exit 2), as curl before 7.71 does.
mkdir -p "$T/bin" "$T/fetch"
printf '{"tag_name":"v9.8.7","assets":[{"name":"mdmesh-agent.apk","browser_download_url":"https://dl/agent.apk"},{"name":"manifest.json","browser_download_url":"https://dl/manifest.json"},{"name":"manifest.json.minisig","browser_download_url":"https://dl/manifest.json.minisig"}]}' > "$T/rel.json"
# shellcheck disable=SC2016  # the stub expands them when it runs
printf '%s\n' '#!/usr/bin/env bash' 'out=""; w=""; url=""; tries=1; all=""; f=""' \
  'while [ $# -gt 0 ]; do case "$1" in -o) out=$2; shift ;; -w) w=$2; shift ;; -H) shift ;; --retry) tries=$((1 + $2)); shift ;;' \
  '  -f*) f=1 ;; --retry-all-errors) [ -z "${FAKE_OLD_CURL:-}" ] || exit 2; all=1 ;;' \
  '  --help) [ -n "${FAKE_OLD_CURL:-}" ] || echo --retry-all-errors; exit 0 ;; https://*) url=$1 ;; esac; shift; done' \
  'echo "$url" >> "$FAKE_T/fetch.urls"' \
  'case "$url" in ${FAKE_5XX_ON:-*/releases/*}) while [ "$(wc -c < "$FAKE_T/fetch.5xx")" -lt "${FAKE_5XX:-0}" ]; do' \
  '  printf x >> "$FAKE_T/fetch.5xx"; tries=$((tries - 1))' \
  '  [ "$tries" -gt 0 ] && { [ "${FAKE_CODE:-503}" = 503 ] || { [ -n "$all" ] && [ -n "$f" ]; }; } && continue' \
  '  [ -z "$w" ] || { : > "$out"; printf %s "${FAKE_CODE:-503}"; exit 0; }; exit 22' \
  'done ;; esac' \
  'case "$url" in' \
  '  */releases/tags/v9.8.7|*/releases/latest) src=$FAKE_T/rel.json ;;' \
  '  https://dl/agent.apk) src=$FAKE_T/agent.apk ;; https://dl/manifest.json) src=$FAKE_T/manifest.json ;;' \
  '  https://dl/manifest.json.minisig) src=$FAKE_T/manifest.json.minisig ;; *) src="" ;;' \
  'esac' \
  'if [ -n "$src" ]; then cat "$src" > "$out"; [ -z "$w" ] || printf 200; exit 0; fi' \
  '[ -z "$w" ] || { : > "$out"; printf 404; exit 0; }; exit 22' > "$T/bin/curl"
chmod +x "$T/bin/curl"
fetch_for() {   # VERSION: the release URLs mdm_fetch_release_apk asked for, one per line; fails when it fails
  : > "$T/fetch.urls"; : > "$T/fetch.5xx"; rm -f -- "$T/fetch/"* "$T/fetch.problem"
  ( PATH="$T/bin:$PATH" FAKE_T="$T"; export FAKE_T
    # shellcheck source=../install/lib/release.sh
    . "$ROOT/install/lib/release.sh"
    mdm_fetch_release_apk o/r "$T/k.pub" "$T/fetch" "$T/fetch.log" "$@" || { echo "$MDM_RELEASE_PROBLEM" > "$T/fetch.problem"; exit 1; }
    [ "$MDM_AGENT_CK" = CKSUM ] ) || return 1
  grep releases/ "$T/fetch.urls"
}
[ "$(fetch_for 9.8.7)" = "https://api.github.com/repos/o/r/releases/tags/v9.8.7" ] || fail "release.sh did not fetch the checkout's release"
[ "$(fetch_for 9.9.9 | tr '\n' ' ')" = "https://api.github.com/repos/o/r/releases/tags/v9.9.9 https://api.github.com/repos/o/r/releases/latest " ] \
  || fail "release.sh did not fall back to the latest release for an unpublished version"
[ "$(fetch_for)" = "https://api.github.com/repos/o/r/releases/latest" ] || fail "release.sh without a version did not fetch the latest"
[ "$(fetch_for 0.0.0)" = "https://api.github.com/repos/o/r/releases/latest" ] || fail "release.sh looked up 0.0.0"
# A GitHub 5xx on the lookup is retried; when GitHub keeps failing, the reason says so.
[ "$(FAKE_5XX=1 fetch_for 9.8.7)" = "https://api.github.com/repos/o/r/releases/tags/v9.8.7" ] \
  || fail "release.sh did not retry a GitHub 5xx on the release lookup"
if FAKE_5XX=99 fetch_for 9.8.7 >/dev/null || ! grep -q 'GitHub kept failing the release lookup for o/r (HTTP 503)' "$T/fetch.problem"; then
  fail "release.sh did not say GitHub failed the release lookup"
fi
# So is a 5xx on a download (curl -f: exit 22).
FAKE_5XX=1 FAKE_5XX_ON=https://dl/agent.apk fetch_for 9.8.7 >/dev/null || fail "release.sh did not retry a GitHub 5xx on the APK download"
# And a download GitHub's file servers refuse once (HTTP 618: they rejected the signed URL github.com redirected to).
for u in https://dl/manifest.json https://dl/agent.apk; do
  FAKE_5XX=1 FAKE_CODE=618 FAKE_5XX_ON=$u fetch_for 9.8.7 >/dev/null \
    || fail "release.sh did not retry $u after GitHub's file servers refused it (HTTP 618)"
done
# A curl without --retry-all-errors (before 7.71) still fetches the release.
FAKE_OLD_CURL=1 fetch_for 9.8.7 >/dev/null || fail "release.sh failed with a curl that has no --retry-all-errors"

# How the release signature is checked on each kind of host, pinned. tests/lib/openssl-111-stub.sh plays OpenSSL 1.1.1
# (as LibreSSL, it has no `pkeyutl -rawin`), a PATH without minisign plays a host without it (tests/lib/nopath.sh),
# and tests/lib/docker-stub.sh runs this host's minisign as the supervisor image's (STUB_MINISIGN).
S=$T/ms
mkdir -p "$S/stubs" "$S/co/release"
# shellcheck source=../tests/lib/nopath.sh
. "$ROOT/tests/lib/nopath.sh"
nopath "$S/nominisign" minisign
MS=$(command -v minisign); export STUB_OPENSSL; STUB_OPENSSL=$(command -v openssl)
cp -- "$T/bin/curl" "$S/stubs/curl"; cp -- "$ROOT/tests/lib/docker-stub.sh" "$S/stubs/docker"
cp -- "$ROOT/tests/lib/openssl-111-stub.sh" "$S/stubs/openssl"
# id says uid STUB_UID (default 1000); apt-get fails, as with no package lists or a broken source.
# shellcheck disable=SC2016  # the stubs expand them when they run
printf '#!/bin/sh\n[ "$1" != -u ] || { echo "${STUB_UID:-1000}"; exit 0; }\nexec %s "$@"\n' "$(command -v id)" > "$S/stubs/id"
# shellcheck disable=SC2016
printf '#!/bin/sh\necho "apt-get $*" >> "$STUB_LOG"\necho "E: Unable to locate package minisign"\nexit 100\n' > "$S/stubs/apt-get"
chmod +x "$S/stubs/"*
O111="$S/stubs:$S/nominisign"   # neither OpenSSL 3.0+ nor minisign

# quickstart.sh and setup.sh --update (mdm_verify_manifest): OpenSSL 1.1.1 can't check it, so minisign does (another
# key's signature refused); with neither, nothing is checked (rc 2). A legacy, not prehashed ("Ed") signature by the
# release key: the openssl check refuses it (minisign's own accepts it).
( PATH="$S/stubs:$PATH"; ! mdm_openssl_can_verify ) || fail "mdm_openssl_can_verify took OpenSSL 1.1.1 for 3.0+"
# An OpenSSL 3 built without BLAKE2b (this host's, but for `dgst -blake2b512`) can't check it either.
mkdir -p "$S/noblake"
# shellcheck disable=SC2016  # the stub expands it when it runs
printf '#!/bin/sh\ncase " $* " in *" -blake2b512 "*) echo "dgst: Unknown option or message digest: blake2b512" >&2; exit 1 ;; esac\nexec %s "$@"\n' \
  "$STUB_OPENSSL" > "$S/noblake/openssl"; chmod +x "$S/noblake/openssl"
( PATH="$S/noblake:$PATH"; ! mdm_openssl_can_verify ) || fail "mdm_openssl_can_verify took an OpenSSL without BLAKE2b for one that can check"
(
  PATH="$S/stubs:$PATH"
  mdm_verify_manifest "$PK" "$T/manifest.json" "$T/manifest.json.minisig" || fail "on OpenSSL 1.1.1, minisign refused a good signature"
  rc=0; mdm_verify_manifest "$PK" "$T/tampered.json" "$T/manifest.json.minisig" 2>/dev/null || rc=$?
  [ "$rc" = 1 ] || fail "on OpenSSL 1.1.1, minisign accepted a tampered manifest (rc $rc)"
  rc=0; mdm_verify_manifest "$(sed -n 2p "$T/x.pub")" "$T/manifest.json" "$T/manifest.json.minisig" 2>/dev/null || rc=$?
  [ "$rc" = 1 ] || fail "on OpenSSL 1.1.1, minisign did not refuse another key's signature (rc $rc)"
  rc=0; PATH=$O111; mdm_verify_manifest "$PK" "$T/manifest.json" "$T/manifest.json.minisig" || rc=$?
  [ "$rc" = 2 ] || fail "with OpenSSL 1.1.1 and no minisign, mdm_verify_manifest must return 2 (got $rc)"
)
minisign -S -l -s "$T/k.key" -m "$T/manifest.json" -x "$S/legacy.sig" >/dev/null
[ "$(sed -n 2p "$S/legacy.sig" | openssl base64 -d -A | head -c 2)" = Ed ] || fail "minisign -l made no legacy signature"
err=$(mdm_minisign_verify "$PK" "$T/manifest.json" "$S/legacy.sig" 2>&1) && fail "the openssl check accepted a legacy signature"
[ "$err" = "the signature is not in minisign's prehashed format (ED)" ] || fail "the openssl check refused a legacy signature saying: $err"

# install/lib/release.sh with no MDM_MINISIGN (the native installer) and neither tool: the APK is not trusted.
( PATH=$O111; ! fetch_for 9.8.7 >/dev/null ) && grep -qF 'the release manifest cannot be verified and its APK is not trusted' "$T/fetch.problem" \
  || fail "release.sh with neither OpenSSL 3.0+ nor minisign trusted the APK, or did not say why"

# setup.sh's release check, as setup.sh has it (its "Checking GitHub Releases" block), in a checkout whose release key
# is k.pub, the curl stub serving the release from a fixture directory. A manifest whose APK signing checksum setup.sh
# takes (43 base64url characters), signed by the release key and by another; the same with its checksum changed.
sed -n '/^say "Checking GitHub Releases for the signed agent APK…"$/,/^export VITE_AGENT_PACKAGE VITE_AGENT_CHECKSUM VITE_AGENT_APK_URL$/p' \
  "$ROOT/setup.sh" > "$S/co/qr.sh"
grep -q '^      MDM_MINISIGN=mdm_container_minisign$' "$S/co/qr.sh" && grep -q 'mdm_fetch_release_apk ' "$S/co/qr.sh" \
  || fail "setup.sh's release check (from 'Checking GitHub Releases' to 'export VITE_AGENT_PACKAGE') was not found"
# The block only collects what it found (_pins); this line of setup.sh, after the build, writes it to .env.
grep -xF 'setenv "${_pins[@]}" || { err "Could not write .env (above). The stack was not changed: re-run ./setup.sh once fixed."; exit 1; }' "$ROOT/setup.sh" > "$S/co/write.sh" && [ "$(wc -l < "$S/co/write.sh")" = 1 ] \
  || fail "setup.sh's one write of the versions and the QR keys to .env was not found"
cp -- "$T/k.pub" "$S/co/release/minisign.pub"
CK=$(printf 'A%.0s' $(seq 43))
ck_manifest() {  # ck_manifest CK [VERSION]: the release's manifest with that APK signing checksum (and version, else 9.8.7)
  python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); m["components"]["apk"]["signatureChecksum"]=sys.argv[2]; m["version"]=sys.argv[3]; print(json.dumps(m, indent=2))' "$T/manifest.json" "$1" "${2:-9.8.7}"; }
ck_manifest "$CK" > "$S/m.json"; ck_manifest "$(printf 'B%.0s' $(seq 43))" > "$S/changed.json"
minisign -S -s "$T/k.key" -m "$S/m.json" -x "$S/k.sig" >/dev/null
minisign -S -s "$T/x.key" -m "$S/m.json" -x "$S/x.sig" >/dev/null
rel_fixture() {  # rel_fixture NAME MANIFEST [SIG]: the release the curl stub serves (FAKE_T); no SIG: it publishes none
  local f=$S/rel/$1; mkdir -p "$f"; : > "$f/fetch.5xx"; cp -- "$T/agent.apk" "$f/"; cp -- "$2" "$f/manifest.json"
  if [ -n "${3:-}" ]; then cp -- "$3" "$f/manifest.json.minisig"; cp -- "$T/rel.json" "$f/"
  else sed 's/,{"name":"manifest.json.minisig"[^}]*}//' "$T/rel.json" > "$f/rel.json"; fi
}
rel_fixture good "$S/m.json" "$S/k.sig"; rel_fixture otherkey "$S/m.json" "$S/x.sig"
rel_fixture changed "$S/changed.json" "$S/k.sig"; rel_fixture unsigned "$S/m.json"
# qr RELEASE PATH [NAME=VALUE...]: the block and its write, run as setup.sh runs them; the output in $S/out, docker's and
# apt-get's calls in $S/calls, the checksum it bakes into the console's QR (empty: the debug defaults) from qr_ck. What
# it exports (this run's web build reads that) must be what it writes to .env (a later rebuild reads that).
qr() {
  local r=$1 p=$2; shift 2
  : > "$S/calls"; : > "$S/co/setenv.out"; : > "$S/rel/$r/fetch.5xx"
  ( cd "$S/co" && env -i HOME="$S" PATH="$p" FAKE_T="$S/rel/$r" STUB_LOG="$S/calls" STUB_OPENSSL="$STUB_OPENSSL" GITHUB_REPO=o/r "$@" \
      bash -c 'set -euo pipefail
        say() { echo "$*"; }; warn() { echo "$*"; }; setenv() { while [ $# -ge 2 ]; do echo "$1=$2" >> setenv.out; shift 2; done; }; COMPOSE_ARGS=(); _pins=()
        . "$1/install/lib/apt.sh"; . "$1/install/lib/release.sh"; . ./qr.sh; . ./write.sh
        for v in PACKAGE CHECKSUM APK_URL; do echo "VITE_AGENT_$v=$(printenv "VITE_AGENT_$v")"; done > exported.out' _ "$ROOT" ) > "$S/out" 2>&1 \
    || { cat "$S/out" >&2; fail "setup.sh's release check stopped setup.sh ($r)"; }
  cmp -s "$S/co/exported.out" "$S/co/setenv.out" \
    || { cat "$S/out" "$S/co/exported.out" "$S/co/setenv.out" >&2; fail "setup.sh's release check gives the web build other QR keys than it writes to .env ($r)"; }
}
qr_ck() { sed -n 's/^VITE_AGENT_CHECKSUM=//p' "$S/co/setenv.out"; }
debug_qr() {  # debug_qr WHY TEXT: the last qr kept the debug QR, all three keys written empty, saying TEXT
  { [ "$(tr '\n' ' ' < "$S/co/setenv.out")" = "VITE_AGENT_PACKAGE= VITE_AGENT_CHECKSUM= VITE_AGENT_APK_URL= " ] && grep -qF -- "$2" "$S/out" && grep -qF 'the console keeps its debug enrollment defaults' "$S/out"; } \
    || { cat "$S/out" >&2; fail "setup.sh's release check: $1 does not keep the debug QR saying \"$2\""; }
}
INVALID="The release manifest's signature is invalid (it does not verify with ./release/minisign.pub)"
# minisign on the host verifies, and the image is never used; another key's signature, a changed manifest and a release
# without a signature keep the debug QR.
qr good "$S/stubs:$PATH"
{ [ "$(qr_ck)" = "$CK" ] && grep -qF 'Release APK verified' "$S/out" && [ ! -s "$S/calls" ]; } \
  || { cat "$S/out" >&2; fail "setup.sh with minisign on the host does not verify the release with it"; }
qr otherkey "$S/stubs:$PATH"; debug_qr "another key's signature" "$INVALID"
qr changed "$S/stubs:$PATH"; debug_qr "a changed manifest" "$INVALID"
qr unsigned "$S/stubs:$PATH"; debug_qr "a release without a signature" "has no manifest signature (manifest.json.minisig)"
# Neither OpenSSL 3.0+ nor minisign: the supervisor image's minisign verifies, with no network and the key and the
# release read-only (MDM_MINISIGN=mdm_container_minisign); another key's signature or a changed manifest keep the debug QR.
qr good "$O111" STUB_MINISIGN="$MS"
{ [ "$(qr_ck)" = "$CK" ] && grep -qF 'minisign is not on this host — using the one in the supervisor image' "$S/out" \
  && grep -qE '^docker run --rm --pull never --network none --entrypoint minisign -v [^ ]+:/verify/minisign\.pub:ro -v [^ ]+:/verify/release:ro [^ ]+ -V -p /verify/minisign\.pub -m /verify/release/manifest\.json$' "$S/calls"; } \
  || { cat "$S/out" "$S/calls" >&2; fail "setup.sh without minisign or OpenSSL 3.0+ does not verify with the supervisor image's minisign"; }
qr otherkey "$O111" STUB_MINISIGN="$MS"; debug_qr "the image's minisign, another key's signature" "$INVALID"
qr changed "$O111" STUB_MINISIGN="$MS"; debug_qr "the image's minisign, a changed manifest" "$INVALID"
# ... as root on an apt system whose apt-get fails: it tries to install minisign first.
qr good "$O111" STUB_MINISIGN="$MS" STUB_UID=0
{ [ "$(qr_ck)" = "$CK" ] && grep -qF 'Installing minisign' "$S/out" && grep -q '^apt-get .* install -y -qq minisign$' "$S/calls"; } \
  || { cat "$S/out" "$S/calls" >&2; fail "setup.sh as root with apt-get failing does not fall back to the supervisor image's minisign"; }
# ... and when the image has no usable minisign either: the debug QR, saying how to get minisign.
qr good "$O111"
debug_qr "no minisign anywhere" "minisign is unavailable (not on this host, and the supervisor image's could not be used)"
# A re-run (PREV_AGENT_CK: the checksum an earlier run wrote to .env) whose check fails keeps that checksum, saying so:
# GitHub unreachable, a rate limit, a failed APK download, a refused manifest, no minisign, no repo. A passing check
# bakes the release's; a malformed earlier value is never written back.
PREV=$(printf 'P%.0s' $(seq 43))
kept_qr() {  # kept_qr WHY TEXT: the last qr kept PREV, all three keys written in one call, saying TEXT
  { [ "$(tr '\n' ' ' < "$S/co/setenv.out")" = "VITE_AGENT_PACKAGE=com.mdmesh.agent VITE_AGENT_CHECKSUM=$PREV VITE_AGENT_APK_URL=/files/agent.apk " ] \
    && grep -qF -- "$2" "$S/out" && grep -qF "the console keeps the agent an earlier run verified (signing checksum $PREV)" "$S/out"; } \
    || { cat "$S/out" "$S/co/setenv.out" >&2; fail "setup.sh's release check: $1 does not keep the earlier verified agent saying \"$2\""; }
}
qr good "$S/stubs:$PATH" PREV_AGENT_CK="$PREV" FAKE_5XX=99 FAKE_CODE=000; kept_qr "GitHub unreachable" "Could not reach GitHub"
qr good "$S/stubs:$PATH" PREV_AGENT_CK="$PREV" FAKE_5XX=99 FAKE_CODE=403; kept_qr "a rate limit" "(HTTP 403: a rate limit"
qr good "$S/stubs:$PATH" PREV_AGENT_CK="$PREV" FAKE_5XX=99 FAKE_5XX_ON=https://dl/agent.apk
kept_qr "a failed APK download" "Could not download the release APK"
qr otherkey "$S/stubs:$PATH" PREV_AGENT_CK="$PREV"; kept_qr "another key's signature" "$INVALID"
qr unsigned "$S/stubs:$PATH" PREV_AGENT_CK="$PREV"; kept_qr "a release without a signature" "has no manifest signature"
qr good "$O111" PREV_AGENT_CK="$PREV"; kept_qr "no minisign anywhere" "minisign is unavailable"
qr good "$S/stubs:$PATH" PREV_AGENT_CK="$PREV" GITHUB_REPO=; kept_qr "no repo" "No GitHub repo detected"
qr good "$S/stubs:$PATH" PREV_AGENT_CK="$PREV"
[ "$(qr_ck)" = "$CK" ] || { cat "$S/out" >&2; fail "setup.sh kept an earlier checksum over the release it verified"; }
qr otherkey "$S/stubs:$PATH" PREV_AGENT_CK="${PREV}x"; debug_qr "a malformed earlier checksum" "$INVALID"

# install/install-native.sh's release check (its fetch_agent_apk, as the script has it), in the same checkout: with
# minisign, the good release is fetched and another key's refused; with OpenSSL 3 but no minisign (it checks with
# minisign only, and has no image to fall back on), the APK is not trusted. Either way the install goes on, saying why.
sed -n '/^fetch_agent_apk() {$/,/^}$/p' "$ROOT/install/install-native.sh" > "$S/co/native.sh"
grep -q 'mdm_fetch_release_apk ' "$S/co/native.sh" || fail "install-native.sh's fetch_agent_apk was not found"
mkdir -p "$S/curl" "$S/tmp"; cp -- "$T/bin/curl" "$S/curl/curl"
# native RELEASE PATH [NAME=VALUE...]: fetch_agent_apk, run as install-native.sh runs it; its output in $S/out.
native() {
  local r=$1 p=$2; shift 2
  : > "$S/rel/$r/fetch.5xx"; : > "$S/co/svc_cat.log"
  ( cd "$S/co" && env -i HOME="$S" TMPDIR="$S/tmp" PATH="$p" FAKE_T="$S/rel/$r" "$@" \
      bash -c 'set -euo pipefail
        info() { echo "$*"; }; c_yel=""; c_reset=""; GITHUB_REPO=${GITHUB_REPO-o/r} REPO=$PWD LOGFILE=$PWD/native.log AGENT_APK="" AGENT_FETCH_DIR=""
        BASE_DIR=$PWD/../base CLONE_VERSION=${CLONE_VERSION-} INSTALLED_VERSION=${INSTALLED_VERSION-}
        svc_cat() { echo "svc_cat $1" >> svc_cat.log; [ -f "$1" ] && head -c 65536 -- "$1"; }  # as the installer has it, no account
        . "$1/install/lib/version.sh"; . "$1/install/lib/release.sh"; . ./native.sh; fetch_agent_apk
        echo "AGENT_CK=$AGENT_CK AGENT_APK=${AGENT_APK:+set}"' _ "$ROOT" ) > "$S/out" 2>&1 \
    || { cat "$S/out" >&2; fail "install-native.sh's release check stopped the install ($r)"; }
}
native_refused() {  # native_refused WHY TEXT: the last native trusted no APK, saying TEXT
  { grep -qx 'AGENT_CK= AGENT_APK=' "$S/out" && grep -qF -- "$2" "$S/out" && grep -qF 'console uses debug defaults' "$S/out"; } \
    || { cat "$S/out" >&2; fail "install-native.sh's release check: $1 is not refused saying \"$2\""; }
}
native good "$S/curl:$PATH"
grep -qx "AGENT_CK=$CK AGENT_APK=set" "$S/out" || { cat "$S/out" >&2; fail "install-native.sh does not fetch a good release with minisign"; }
native otherkey "$S/curl:$PATH"; native_refused "another key's signature" "signature is invalid (it does not verify with $S/co/release/minisign.pub)"
native good "$S/curl:$S/nominisign"
native_refused "OpenSSL 3 without minisign" "minisign is unavailable, so the release manifest cannot be verified and its APK is not trusted"
# A re-run whose check fails keeps the agent of the release the install runs (INSTALLED_VERSION), from the supervisor's
# kept manifest of it, verified again: here 9.8.7's. Not used: 9.8.5's, signed by another key; a kept manifest of another
# version than its name says (9.8.6); 9.8.4's, signed but with a malformed checksum; any kept one without minisign.
K=$S/base/supervisor/apk; mkdir -p "$K"
cp -- "$S/m.json" "$K/v9.8.7.manifest.json"; cp -- "$S/k.sig" "$K/v9.8.7.manifest.json.minisig"
ck_manifest "$CK" 9.8.5 > "$K/v9.8.5.manifest.json"; minisign -S -s "$T/x.key" -m "$K/v9.8.5.manifest.json" >/dev/null
cp -- "$S/m.json" "$K/v9.8.6.manifest.json"; cp -- "$S/k.sig" "$K/v9.8.6.manifest.json.minisig"
ck_manifest "${CK%A}\"" 9.8.4 > "$K/v9.8.4.manifest.json"; minisign -S -s "$T/k.key" -m "$K/v9.8.4.manifest.json" >/dev/null
kept_native() {  # kept_native WHY TEXT: the last native kept the supervisor's kept agent, saying TEXT
  { grep -qx "AGENT_CK=$CK AGENT_APK=" "$S/out" && grep -qF -- "$2" "$S/out" \
    && grep -qF "the console keeps the agent an earlier run verified (signing checksum $CK)" "$S/out" \
    && grep -qE "^svc_cat .*/base/supervisor/apk/v[0-9.]+\.manifest\.json\.minisig$" "$S/co/svc_cat.log"; } \
    || { cat "$S/out" >&2; fail "install-native.sh's release check: $1 does not keep the agent the supervisor kept"; }
}
native otherkey "$S/curl:$PATH" INSTALLED_VERSION=9.8.7; kept_native "another key's signature" "signature is invalid"
native good "$S/curl:$PATH" INSTALLED_VERSION=9.8.7 FAKE_5XX=99 FAKE_CODE=000; kept_native "GitHub unreachable" "Could not reach GitHub"
native good "$S/curl:$PATH" INSTALLED_VERSION=9.8.7 FAKE_5XX=99 FAKE_5XX_ON=https://dl/agent.apk
kept_native "a failed APK download" "Could not download the release APK"
native otherkey "$S/curl:$PATH" INSTALLED_VERSION=9.8.5; native_refused "a kept manifest by another key" "signature is invalid"
native otherkey "$S/curl:$PATH" INSTALLED_VERSION=9.8.6; native_refused "a kept manifest of another version" "signature is invalid"
native otherkey "$S/curl:$PATH" INSTALLED_VERSION=9.8.4; native_refused "a kept manifest with a malformed checksum" "signature is invalid"
native otherkey "$S/curl:$S/nominisign" INSTALLED_VERSION=9.8.7
native_refused "a kept manifest without minisign" "minisign is unavailable"
# The checkout's release (CLONE_VERSION) is looked for too, and the installed one when that has none that passes. With
# no GitHub repo, the kept agent is kept as well.
native otherkey "$S/curl:$PATH" CLONE_VERSION=9.8.7 INSTALLED_VERSION=9.8.5; kept_native "the checkout's release kept" "signature is invalid"
native otherkey "$S/curl:$PATH" CLONE_VERSION=9.8.6 INSTALLED_VERSION=9.8.7; kept_native "the installed release kept" "signature is invalid"
native good "$S/curl:$PATH" GITHUB_REPO= INSTALLED_VERSION=9.8.7; kept_native "no GitHub repo" "No GitHub repo detected"
native good "$S/curl:$PATH" GITHUB_REPO=; native_refused "no GitHub repo, nothing kept" "No GitHub repo detected"

# docs/UPGRADING.md's PostgreSQL 18 block, as written but for the key (this run's), in a directory whose .env says it
# runs release 9.8.7: it runs the script it downloaded (which, run here, says this is no install directory), and refuses a script the manifest doesn't
# list. curl stubbed: the manifest built above, the checkout's files, or UP_SCRIPT for the script.
mkdir -p "$T/up/bin"
python3 -c '
import re, sys
b = [b for b in re.findall(r"```bash\n(.*?)```", open(sys.argv[1]).read(), re.S) if "minisign -V -m" in b][0]
b = b.replace(sys.argv[2], sys.argv[3])
print("\n".join(l for l in b.splitlines() if not l.startswith("cd ")))
' "$ROOT/docs/UPGRADING.md" "$(sed -n 2p "$ROOT/release/minisign.pub")" "$(sed -n 2p "$T/k.pub")" > "$T/up/block.sh"
# shellcheck disable=SC2016  # the stub expands them when it runs
printf '%s\n' '#!/usr/bin/env bash' 'out=""; url=""' \
  'while [ $# -gt 0 ]; do case "$1" in -o) out=$2; shift ;; https://*) url=$1 ;; esac; shift; done' \
  'case "$url" in' \
  '  */releases/download/v9.8.7/manifest.json) src=$FAKE_T/manifest.json ;;' \
  '  */releases/download/v9.8.7/manifest.json.minisig) src=$FAKE_T/manifest.json.minisig ;;' \
  '  */raw/refs/tags/v9.8.7/docker-compose.release.yml) src=$FAKE_ROOT/docker-compose.release.yml ;;' \
  '  */raw/refs/tags/v9.8.7/scripts/pg-upgrade-18.sh) src=${UP_SCRIPT:-$FAKE_ROOT/scripts/pg-upgrade-18.sh} ;;' \
  '  *) exit 22 ;;' \
  'esac' \
  'cat "$src" > "$out"' > "$T/up/bin/curl"
chmod +x "$T/up/bin/curl"
echo CURRENT_VERSION=9.8.7 > "$T/up/.env"
# up_block: the block, run in $T/up; its output in $T/up/out. Both runs below fail: at the block's check, or in the
# script it runs, as $T/up is no install directory.
up_block() { ( cd "$T/up" && PATH="$T/up/bin:$PATH" FAKE_T="$T" FAKE_ROOT="$ROOT" bash block.sh ) > "$T/up/out" 2>&1; }
{ up_block || :; } && grep -q 'run this in the install directory' "$T/up/out" \
  || { cat "$T/up/out" >&2; fail "docs/UPGRADING.md's PostgreSQL 18 block did not run the script it checked"; }
{ cat "$ROOT/scripts/pg-upgrade-18.sh"; echo '# changed'; } > "$T/up/pg-upgrade-18.sh"
{ ! UP_SCRIPT="$T/up/pg-upgrade-18.sh" up_block && grep -q '^Not running pg-upgrade-18.sh' "$T/up/out" \
  && ! grep -q 'run this in the install directory' "$T/up/out"; } \
  || { cat "$T/up/out" >&2; fail "docs/UPGRADING.md's PostgreSQL 18 block ran a script the manifest doesn't list"; }
[ "$(ls -A "$T/up" | tr '\n' ' ')" = ".env bin block.sh out pg-upgrade-18.sh " ] \
  || fail "docs/UPGRADING.md's PostgreSQL 18 block left files behind in the install directory"
# docs/TESTING-RC.md's native block, as written but for the key (this run's), the version and the installer it runs
# after its checks: in a clone whose origin has the release candidate's tag, it checks out the commit the signed
# manifest names; with the tag on another commit, or the manifest signed by another key, it checks out nothing. A clone
# that then holds anything but that commit's files is refused, naming them.
# curl stubbed: the RC's manifest built above, with the commit the tag points to, signed by $RCT_KEY. sudo stubbed: it
# logs the command and runs it as this user.
R=$T/rct; mkdir -p "$R/bin" "$R/rel"
python3 - "$ROOT/docs/TESTING-RC.md" "$(sed -n 2p "$ROOT/release/minisign.pub")" "$(sed -n 2p "$T/k.pub")" > "$R/block.sh" <<'PY' \
  || fail "docs/TESTING-RC.md's native block (details above)"
import re, sys
b = [b for b in re.findall(r"```bash\n(.*?)```", open(sys.argv[1]).read(), re.S) if "minisign -V -m" in b]
if len(b) != 1: sys.exit(f"docs/TESTING-RC.md: expected one checked native block, found {len(b)}")
b = b[0]
for old, new in ((f"-P {sys.argv[2]} ", f"-P {sys.argv[3]} "), ("V=X.Y.0-rc.N\n", "V=9.9.0-rc.1\n"),
                 (") && sudo ./setup.sh --native\n", ")\n")):
    if b.count(old) != 1: sys.exit(f"docs/TESTING-RC.md's native block has no single {old.strip()!r}")
    b = b.replace(old, new)
print(b)
PY
# shellcheck disable=SC2016  # the stub expands them when it runs
printf '%s\n' '#!/usr/bin/env bash' 'out=""; url=""' \
  'while [ $# -gt 0 ]; do case "$1" in -o) out=$2; shift ;; https://*) url=$1 ;; esac; shift; done' \
  'case "$url" in */releases/download/v9.9.0-rc.1/manifest.json*) cat "$RCT_REL/${url##*/}" > "$out" ;; *) exit 22 ;; esac' \
  > "$R/bin/curl"
# shellcheck disable=SC2016  # the stub expands them when it runs
printf '%s\n' '#!/usr/bin/env bash' 'echo "$*" >> "$RCT_REL/sudo.log"; exec "$@"' > "$R/bin/sudo"
chmod +x "$R/bin/curl" "$R/bin/sudo"
gitr() { git -c user.name=t -c user.email=t@example.invalid -c advice.detachedHead=false "$@"; }
gitr init -q "$R/src" && echo 1 > "$R/src/f" && gitr -C "$R/src" add f && gitr -C "$R/src" commit -q -m old \
  && gitr -C "$R/src" commit -q --allow-empty -m rc
old=$(git -C "$R/src" rev-parse HEAD~1); rc=$(git -C "$R/src" rev-parse HEAD)
gitr -C "$R/src" tag -a v9.9.0-rc.1 -m rc
gitr clone -q --bare "$R/src" "$R/origin.git"
# rct_run COMMIT KEY [VERSION]: a clone of origin on the older commit, without the tag; the block run there with the
# manifest naming COMMIT (and VERSION, default 9.9.0-rc.1), signed by KEY (k or x); its output in $R/out. Prints the
# clone's commit afterwards. With RCT_DIRTY=FILE, FILE is written in the clone first, whose git config hides untracked files.
rct_run() {
  rm -rf -- "$R/clone"; gitr clone -q "$R/origin.git" "$R/clone" && gitr -C "$R/clone" checkout -q --detach "$old" \
    && gitr -C "$R/clone" tag -d v9.9.0-rc.1 > /dev/null
  [ -z "${RCT_DIRTY:-}" ] || { echo 2 > "$R/clone/$RCT_DIRTY"; git -C "$R/clone" config status.showUntrackedFiles no; }
  sed -e "s/^  \"commit\": \"[0-9a-f]*\",\$/  \"commit\": \"$1\",/" \
    -e "s/^  \"version\": \"9.9.0-rc.1\",\$/  \"version\": \"${3:-9.9.0-rc.1}\",/" "$T/rcm/manifest.json" > "$R/rel/manifest.json"
  [ "$(grep -c "^  \"version\": \"${3:-9.9.0-rc.1}\",\$" "$R/rel/manifest.json")" = 1 ] || fail "rct_run: no version line to set"
  rm -f -- "$R/rel/manifest.json.minisig"; minisign -S -s "$T/$2.key" -m "$R/rel/manifest.json" > /dev/null
  ( cd "$R/clone" && PATH="$R/bin:$PATH" RCT_REL="$R/rel" bash "$R/block.sh" ) > "$R/out" 2>&1 && echo ok || echo refused
  git -C "$R/clone" rev-parse HEAD
}
[ "$(rct_run "$rc" k | paste -sd' ')" = "ok $rc" ] \
  || { cat "$R/out" >&2; fail "docs/TESTING-RC.md's native block did not check out the release candidate's signed commit"; }
# As root: after `sudo ./setup.sh --update --native` the clone holds root's folders, where a user's git checkout leaves
# old files behind and exits 0. A user's git also refuses a clone root owns, and can't read a tag fetched with umask 077.
for g in fetch rev-parse checkout status; do
  grep -q "^git .*\b$g " "$R/rel/sudo.log" || fail "docs/TESTING-RC.md's native block does not run git $g with sudo"
done
# In zsh, "$V:r" is $V without its extension, in quotes too.
! grep -n '\$[A-Za-z_][A-Za-z_0-9]*:[a-zA-Z]' "$R/block.sh" \
  || fail "docs/TESTING-RC.md's native block has a \$VAR:letter, which zsh changes: write \${VAR}: there"
for f in f left-behind; do   # a tracked file that differs, an untracked one
  { [ "$(RCT_DIRTY=$f rct_run "$rc" k | paste -sd' ')" = "refused $rc" ] && grep -q "^\( M\|??\) $f\$" "$R/out" \
    && grep -q '^Not installing the release candidate' "$R/out"; } \
    || { cat "$R/out" >&2; fail "docs/TESTING-RC.md's native block goes on in a clone with other files than the release candidate's ($f)"; }
done
[ "$(rct_run "$old" k | paste -sd' ')" = "refused $old" ] && grep -q '^Not installing the release candidate' "$R/out" \
  || { cat "$R/out" >&2; fail "docs/TESTING-RC.md's native block checked out a tag its signed manifest doesn't name"; }
[ "$(rct_run "$rc" x | paste -sd' ')" = "refused $old" ] && grep -q '^Not installing the release candidate' "$R/out" \
  || { cat "$R/out" >&2; fail "docs/TESTING-RC.md's native block took a manifest signed by another key"; }
[ "$(rct_run "$rc" k 9.9.0-rc.0 | paste -sd' ')" = "refused $old" ] && grep -q '^Not installing the release candidate' "$R/out" \
  || { cat "$R/out" >&2; fail "docs/TESTING-RC.md's native block took a signed manifest for another version"; }
echo "release-manifest-check: ok"
