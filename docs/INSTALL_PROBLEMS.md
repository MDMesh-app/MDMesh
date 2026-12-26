# Install problems

<sub>[← README](../README.md) · [Install](INSTALL.md) · [Updating](UPDATING.md) · [Operations](OPERATIONS.md) · **Install problems**</sub>

What to do when an install stops or refuses to start. Stuck on something else? Ask in
[Discussions](https://github.com/MDMesh-app/MDMesh/discussions).

**On this page:** [The install stopped partway](#the-install-stopped-partway) · [The install directory is
refused](#the-install-directory-is-refused) · [The latest release can't be looked
up](#the-latest-release-cant-be-looked-up) · [The images can't be pulled](#the-images-cant-be-pulled) · [A port is in
use](#a-port-is-in-use)

## The install stopped partway

If the quick start stops after it wrote `.env` (an image pull fails, a port is in use), fix the cause and run it again
with `MDMESH_DIR` set to that directory, as its message says. It finishes the install with the same `.env`.

If it had already seeded the database, it shows a new temporary admin password (the earlier one was never shown),
unless you had set your own.

> [!WARNING]
> Don't delete that `.env` while the install's volumes exist: the database keeps the password in it.

A native install, or one you started with `./setup.sh`, continues when you run the same command again. If the earlier
run had already seeded the database but stopped before it showed the admin password, the next run says the login is
unchanged, and nobody has seen that password. **If this is a new install with nothing in it yet,** start over:

- **Native:** run `sudo ./setup.sh --native`, without `--update` (which never asks and keeps the data), and choose
  **Erase** when it finds existing data. It backs the database up first.
- **`./setup.sh`:** run `docker compose down -v`, which deletes all of this install's data, then `./setup.sh --reset`.

## The install directory is refused

The install directory, and everything the quick start uses in it, must be yours (or root's), not links, and writable
by nobody else. A directory another user made, or one others may write (`/tmp`, say), is refused before anything in
it is read.

A directory of yours left open (by a `0002` umask) is refused too, with the `chmod go-w` to run if nobody else could
have changed it.

## The latest release can't be looked up

If the GitHub API is unreachable or rate-limited, the quick start stops and says so. Run it again later, or name the
release:
`MDMESH_VERSION=X.Y.Z bash <(curl -fsSL https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/vX.Y.Z/quickstart.sh)`

The script itself is not checked then, as in the [unchecked install](INSTALL.md#check-the-script-before-it-runs).

## The images can't be pulled

The quick start needs a published release whose GHCR packages (`mdmesh-server`, `mdmesh-web`, `mdmesh-supervisor`) are
public. If they aren't, run `docker login ghcr.io` first ([RELEASING.md](../RELEASING.md)).

On Arm64, the published images exist from 0.6.0 on. The 0.6.0 and later quick start stops on Arm64 before it pulls
anything when asked for an earlier release (`MDMESH_VERSION`). An earlier release's own quick start doesn't check, and
fails at the image download.

## A port is in use

- **Ports 80 and 443** are usually taken by a web server of yours. Choose
  [Behind your own proxy](HOSTING.md#behind-your-own-proxy) and let it forward to MDMesh.
- **On a native install,** if the chosen port is held by a process the installer didn't start, it stops rather than
  kill that process. Choose another with `MDMESH_HTTP_PORT`.
