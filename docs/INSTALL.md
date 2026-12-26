# Install MDMesh

<sub>[← README](../README.md) · [What is MDMesh](WHAT_IS_MDMESH.md) · **Install** · [How phones reach it](HOSTING.md) · [First sign-in](FIRST_SIGN_IN.md) · [Enroll a device](ENROLL.md)</sub>

One command installs MDMesh with Docker and starts it. You can also build it [from source](#from-source), or install it
[without Docker](#without-docker).

This page follows `main`, which can be ahead of the latest release. For the release you install, read it at
[its tag](https://github.com/MDMesh-app/MDMesh/tags).

## Before you start

You need:

- a Linux machine with Docker, Compose v2, `curl` and OpenSSL 3.0 or newer (or `minisign`);
- a public hostname for the server, such as `mdm.example.com`;
- a choice of [how phones reach it](HOSTING.md): a Cloudflare Tunnel, your own domain, or a proxy you already run.

> [!IMPORTANT]
> Pick an address you can keep. Enrolled phones keep the address they enrolled with until they are factory-reset or
> re-provisioned. To move later, see [Moving to a new BASE_URL](OPERATIONS.md#moving-to-a-new-base_url).

<details>
<summary>x86_64 and Arm64, and OpenSSL versions</summary>

The published Docker images run on x86_64 and Arm64 from 0.6.0 on, and Docker pulls the one that matches the machine.
Before 0.6.0 they are x86_64 (amd64) only. 32-bit Arm is not supported.

The quick start checks the release signature with OpenSSL 3.0 or newer. On a host with OpenSSL 1.1.1 (Ubuntu 20.04,
RHEL/Alma/Rocky 8, Amazon Linux 2), install `minisign` first; the quick start then uses it instead.

</details>

## Quick start

Run this from the directory where you want `./mdmesh` created:

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

The quick start asks how your phones will reach MDMesh, which GitHub repo and GHCR owner to pull from, and the
hostname. Then it creates `./mdmesh`, generates the secrets, starts MDMesh and sets up the database.

At the end it prints the console's address and a temporary admin password. Every install gets its own; there are no
default passwords.

Something went wrong? See [Install problems](INSTALL_PROBLEMS.md).

### Check the script before it runs

The command above runs the latest release's `quickstart.sh` as it is. The script verifies everything it downloads, but
not itself.

To check the script too, install `minisign` and run this block instead. It checks the release's signature and the
script's SHA-256, and runs the script only if both match. It installs exactly the release it checked:

<details>
<summary>Show the checked install</summary>

```bash
(
  R=https://github.com/MDMesh-app/MDMesh/releases
  V=$(curl -fsSLI -o /dev/null -w '%{url_effective}' "$R/latest" | sed -n 's#^https://github\.com/MDMesh-app/MDMesh/releases/tag/v\([0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)$#\1#p')
  d=$(mktemp -d) || exit 1; trap 'rm -f -- "$d"/*; rmdir -- "$d"' EXIT
  for f in quickstart.sh manifest.json manifest.json.minisig; do
    [ -n "$V" ] && curl -fsSL -o "$d/$f" "$R/download/v$V/$f" || V=
  done
  [ -n "$V" ] && minisign -V -m "$d/manifest.json" -P RWQbf0pIhddaWnDsFknIG4X325wHR05pUxEQJmuuQRdBlQm3zi8/Eqcd &&
    grep -qxF "  \"version\": \"$V\"," "$d/manifest.json" &&
    grep -qF "\"quickstart.sh\": \"$(sha256sum "$d/quickstart.sh" | cut -d' ' -f1)\"" "$d/manifest.json" ||
    { echo "Not running quickstart.sh: a download or check failed (see above). Nothing was installed." >&2; exit 1; }
  MDMESH_VERSION="$V" bash "$d/quickstart.sh"
)
```

If a download or check fails, the block says so and nothing runs. It runs in a subshell and removes its temporary
directory afterwards. It needs releases from 0.5.0 on, because earlier ones don't publish `quickstart.sh`.

[How an install is checked](SERVER_SECURITY.md#how-an-install-is-checked) explains each step.

</details>

<details>
<summary>Run it from the release's tag, unchecked</summary>

Without `minisign`, this block looks up the latest release's tag and runs `quickstart.sh` from `refs/tags/<tag>` in the
repository, **without checking it**. It accepts only a `vX.Y.Z` release tag and stops otherwise. What protects that tag
is in [RELEASING.md](../RELEASING.md#how-a-deployment-trusts-a-release).

```bash
(
  t=$(curl -fsSLI -o /dev/null -w '%{url_effective}' https://github.com/MDMesh-app/MDMesh/releases/latest | sed -n 's#^https://github\.com/MDMesh-app/MDMesh/releases/tag/\(v[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)$#\1#p')
  [ -n "$t" ] && q=$(curl -fsSL "https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/$t/quickstart.sh") ||
    { echo "Could not get the latest release's quickstart.sh. Nothing was installed." >&2; exit 1; }
  bash -c "$q" quickstart.sh
)
```

</details>

### Install without questions

Every question can be answered before the installer runs, with an environment variable or a file:
[Answering the questions in advance](SETTINGS.md#answering-the-questions-in-advance).

To skip only the first question, add `--tunnel`, `--domain` or `--proxy` after the command, as in
`bash <(curl …/quickstart.sh) --proxy`, or run `export MDMESH_MODE=proxy` before the checked block.

## From source

This sets up the same thing with images you build yourself, on x86_64 or Arm64. You need `git`, and `openssl` 3.0+ (or
an older `openssl` and `minisign`), besides Docker and `curl`:

```bash
git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
./setup.sh --update      # checks out the newest signed release, then sets it up
```

The wizard asks how your phones will reach MDMesh; `./setup.sh --tunnel`, `--domain` or `--proxy` answers it. It
writes `.env` (mode 600), builds the images, starts MDMesh, and prints the console URL and the **admin** password.

The password is shown only once, so save it.

Run the same command to update later. The clone stays on a release tag, so don't `git pull`.
[How updates work](UPDATE_DETAILS.md#what---update-does) explains what `--update` does.

<details>
<summary>The agent in the QR code, and Arm64</summary>

With `python3`, setup.sh verifies the release's signed manifest and puts the agent's signing checksum in the enrollment
QR. If the manifest doesn't verify, setup.sh keeps the checksum an earlier run verified, or with none the debug
enrollment defaults ([trust chain](SERVER_SECURITY.md#agent-apk-trust-chain)).

The base images cover x86_64 and Arm64. CI builds the images on Arm64, but doesn't test `setup.sh` there.

</details>

## Without Docker

The native install runs MDMesh as systemd services, behind a TLS proxy you run. It needs Debian 12, Debian 13 or Ubuntu
24.04, root, and `git`.

1. Clone the repository and run the installer:

   ```bash
   git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
   sudo ./setup.sh --update --native    # newest signed release, then install/install-native.sh
   ```

2. Type `yes`, then give the base URL (`https://…`) and the HTTP port, 8080 by default.
3. Point your proxy at that port, and let only the proxy reach it:
   [Put a TLS proxy in front](PROXY.md#put-a-tls-proxy-in-front-of-a-native-install).

Run the same command to update later. The other options are in
[Native installer options](SETTINGS.md#native-installer-options), and what gets installed is in
[The services of a native install](OPERATIONS.md#the-services-of-a-native-install).

<details>
<summary>What the native install downloads, and where it is tested</summary>

The only prerequisite is `git`; the rest comes from apt. `sudo ./setup.sh --update --native` first installs `curl` and
`openssl` when they are missing, to check the release.

Two runtimes the distros don't all ship are downloaded into `/opt/mdmesh-runtime`, at pinned versions checked against
SHA-256s:

- **Node 24**, unless a Node 24 that the `mdmesh` service account can run is already on `PATH`. Your system Node is
  left alone.
- **JDK 17**, unless one is found under `/usr/lib/jvm` or `/opt`, or at `JAVA17_HOME`, or apt has `openjdk-17-jdk`.
  Where apt has none (Debian 13), the installer downloads Temurin 17.

Both downloads are pinned for x86_64 and Arm64 (aarch64), and the apt packages the installer uses are built for both.
CI tests the native install on x86_64, on Debian 12, Debian 13 and Ubuntu 24.04 (`tests/native`).

On another 64-bit architecture, install both runtimes yourself first; the native install is untested there.

Use PostgreSQL 15 or newer, as on the tested distros. With an older one already installed, the installer warns: the
install works, but [restoring a backup](RECOVERY.md#backups-and-restore) needs 15 or newer.

The installer never calls `sudo`, so on a root-only host (a Proxmox LXC container, a minimal Debian image) run
`./setup.sh --update --native` as root.

</details>

**Next:** [First sign-in](FIRST_SIGN_IN.md), or if you haven't picked an address yet,
[Choose how phones reach it](HOSTING.md)
