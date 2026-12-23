# shellcheck shell=bash
# Wait for the dev stack's server to finish booting. Source this file; do not execute it. Needs DC (the compose
# command, an array) and API (the server's address). Returns 1 after 5 minutes, printing a dot every 5 seconds.
# docker/entrypoint.sh removes initialized.txt at every start, and the server writes it when its initialization is over
# (with "OK" or the error), so also wait for the API to answer, which it does only after a boot that worked. Both
# probes are silent: while Tomcat boots, refused or reset connections are expected, not errors worth printing.
server_ready() {
  local _
  for _ in $(seq 1 60); do
    "${DC[@]}" exec -T server test -f /opt/mdmesh/initialized.txt >/dev/null 2>&1 \
      && curl -fs -o /dev/null -m 5 "$API/rest/public/auth/options" 2>/dev/null && return 0
    printf '.'; sleep 5
  done
  return 1
}
