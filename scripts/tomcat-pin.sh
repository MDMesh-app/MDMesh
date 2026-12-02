#!/usr/bin/env bash
#
# tomcat-pin.sh [REF]: prints "IMAGE PIN SHA" for REF (a git revision; the working tree without one): the Tomcat version
# of docker/server.Dockerfile's image, the native installer's TOMCAT_VER and its TOMCAT_SHA, "-" for one it lacks.
# Read by t0-fast (the pin follows the image) and the T2 rig (tests/native/lib/host.sh).
set -euo pipefail
cd "$(dirname "$0")/.."
src() { if [ -n "${REF:-}" ]; then git show "$REF:$1" 2>/dev/null || true; else cat -- "$1" 2>/dev/null || true; fi; }
REF=${1:-}
img=$(src docker/server.Dockerfile | sed -n 's/^FROM tomcat:\([0-9.]*\)-.*/\1/p')
pin=$(src install/install-native.sh | sed -n 's/^TOMCAT_VER=//p')
sha=$(src install/install-native.sh | sed -n 's/^TOMCAT_SHA=//p')
echo "${img:--} ${pin:--} ${sha:--}"
