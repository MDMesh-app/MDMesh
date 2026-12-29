#!/usr/bin/env bash
#
# Checks that a running packaged server's PostgreSQL database contains the representative tables and plugin
# registrations created by every shipped non-core Liquibase changelog (notification, plugin platform, audit,
# deviceinfo, devicelog core + postgres, messaging, push, xtra). Prints an "ok: ..." line, or a FAIL line on stderr
# and exits 1.
#
# Usage: scripts/plugin-schema-check.sh [PSQL_CMD...]
#   With no arguments, queries the dev stack's postgres container via docker compose (--env-file docker/dev.env).
#   With arguments, invokes PSQL_CMD with `-v ON_ERROR_STOP=1 -tA -c <sql>`.
set -euo pipefail

if [ "$#" -gt 0 ]; then
  PSQL=("$@")
else
  PSQL=(docker compose --env-file docker/dev.env exec -T postgres psql -U mdmesh -d mdmesh)
fi

# Representative tables from every shipped non-core Liquibase changelog that creates tables
# (lowercase, matching PostgreSQL's folding of unquoted identifiers):
EXPECTED_TABLES=(
  # notification/src/main/resources/liquibase/notification.changelog.xml
  pushmessages
  pendingpushes
  # plugins/platform/src/main/resources/liquibase/plugin.changelog.xml
  plugins
  pluginsdisabled
  # plugins/audit/src/main/resources/liquibase/audit.changelog.xml
  plugin_audit_log
  plugin_audit_scrub
  # plugins/deviceinfo/src/main/resources/liquibase/deviceinfo.changelog.xml
  plugin_deviceinfo_settings
  plugin_deviceinfo_deviceparams
  # plugins/devicelog/postgres/src/main/resources/liquibase/devicelog.postgres.changelog.xml
  plugin_devicelog_log
  plugin_devicelog_settings
  # plugins/messaging/src/main/resources/liquibase/messaging.changelog.xml
  plugin_messaging_messages
  # plugins/push/src/main/resources/liquibase/push.changelog.xml
  plugin_push_messages
  plugin_push_schedule
)

# Bundled plugins registered in `plugins` (also covers devicelog.changelog.xml and xtra.changelog.xml,
# which register plugin rows without creating tables of their own):
EXPECTED_PLUGINS=(
  audit
  deviceinfo
  devicelog
  messaging
  push
  xtra
)

tables=$("${PSQL[@]}" -v ON_ERROR_STOP=1 -tA -c \
  "SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema() AND table_type = 'BASE TABLE'" \
  | tr -d '\r') || { echo "FAIL: could not query information_schema.tables" >&2; exit 1; }

missing_tables=()
for t in "${EXPECTED_TABLES[@]}"; do
  if ! printf '%s\n' "$tables" | grep -Fxq "$t"; then
    missing_tables+=("$t")
  fi
done

if [ "${#missing_tables[@]}" -gt 0 ]; then
  echo "FAIL: missing expected plugin/notification table(s): ${missing_tables[*]}" >&2
  exit 1
fi

plugins=$("${PSQL[@]}" -v ON_ERROR_STOP=1 -tA -c "SELECT identifier FROM plugins" \
  | tr -d '\r') || { echo "FAIL: could not query plugins table" >&2; exit 1; }

missing_plugins=()
for p in "${EXPECTED_PLUGINS[@]}"; do
  if ! printf '%s\n' "$plugins" | grep -Fxq "$p"; then
    missing_plugins+=("$p")
  fi
done

if [ "${#missing_plugins[@]}" -gt 0 ]; then
  echo "FAIL: missing expected registered plugin(s) in plugins table: ${missing_plugins[*]}" >&2
  exit 1
fi

echo "ok: ${#EXPECTED_TABLES[@]} plugin/notification tables and ${#EXPECTED_PLUGINS[@]} bundled plugins present"
