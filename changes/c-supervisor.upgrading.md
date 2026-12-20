Quick starts: after this update, start the new updater (the `supervisor` service) once, with
`docker compose up -d supervisor` or by moving to PostgreSQL 18. A plain version you set by hand in
`SUPERVISOR_VERSION` is never moved: change it first. The 0.6.x updater applies this update and can't move itself,
and Settings → Updates reminds you until the new one runs. From then on, a one-click update moves the updater too,
with no command on the host. If the new one doesn't start, the previous one is put back and Settings → Updates says
why ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#updating-from-06x)).
