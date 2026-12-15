Quick starts: a one-click update now moves the updater (the `supervisor` service) to the new release too, with no
command on the host. If the new one doesn't start, the previous one is put back and Settings → Updates says why. The
update from 0.6.x to 0.7.0 is still applied by the old updater: afterwards, start the new one once with
`docker compose up -d supervisor`, or move to PostgreSQL 18, and Settings → Updates reminds you until you do.
