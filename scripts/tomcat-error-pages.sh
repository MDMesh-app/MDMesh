#!/usr/bin/env bash
#
# Checks that a running server's Tomcat error pages leave out Tomcat's version (install/tomcat-server.sed): the page for
# a request Tomcat refuses before routing it (/%, 400) and the one for a missing hosted file (/files/..., 404). Prints
# "ok", or a FAIL line and exits 1.
#
# Usage: scripts/tomcat-error-pages.sh BASE_URL    the server's own port, e.g. http://127.0.0.1:8080
set -euo pipefail
[ $# -eq 1 ] || { echo "Usage: $0 BASE_URL" >&2; exit 2; }
for p in /% /files/tomcat-error-pages-check; do
  b=$(curl -s --path-as-is -m 15 "$1$p") || { echo "FAIL: $p: no whole answer (curl exit $?)"; exit 1; }
  [[ "$b" == *"<title>HTTP Status "* ]] || { echo "FAIL: $p did not answer with Tomcat's error page"; exit 1; }
  [[ "$b" != *"Apache Tomcat/"* ]] || { echo "FAIL: Tomcat's error page for $p names its version"; exit 1; }
done
echo ok
