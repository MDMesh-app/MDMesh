# Updater/recovery supervisor — decoupled from the server so it survives a broken update.
# Node 24 LTS (zero npm deps) + the minisign binary for manifest verification; the release public key is
# baked in so only properly-signed releases are ever trusted.
FROM node:24-alpine
# Deliberately root: the supervisor drives the host Docker daemon through /var/run/docker.sock (see
# docker-compose.yml), which is host-root-equivalent regardless of the in-container uid.
# minisign verifies the signed manifest; docker-cli + the compose plugin let the supervisor drive
# `docker compose pull/up` against the host daemon (socket mounted in compose) to apply updates.
# postgresql-client gives apply.sh pg_dump/psql for the pre-update backup + rollback restore.
RUN apk add --no-cache minisign docker-cli docker-cli-compose postgresql-client bash curl
WORKDIR /app
COPY supervisor/ /app/
COPY release/minisign.pub /app/minisign.pub
# MDMesh's licence and NOTICE (with the source offer for the image's GPL software).
COPY LICENSE NOTICE /usr/share/doc/mdmesh/
RUN chmod +x /app/apply.sh /app/rollback.sh
EXPOSE 9000
# The helper that updates the supervisor (self-update.sh) waits for this before it counts the new one as started.
HEALTHCHECK --interval=10s --start-period=30s --retries=3 CMD curl -fsS http://127.0.0.1:9000/healthz
# Absolute on purpose (#27): older compose files (<= v0.3.0) set working_dir /project, and a relative path
# would resolve against it. The entrypoint must not depend on the container's working directory.
CMD ["node", "/app/server.js"]
