`./setup.sh` now re-runs the duplicate configuration-name check once PostgreSQL 18 starts when the early check could not
connect (such as after `scripts/pg-upgrade-18.sh` leaves the stack stopped), stopping before the pre-update backup,
`.env` version rewrite, or full stack start.
