Native install: a re-run or update keeps the database password the server already uses. Until now it set a new one
minutes before the deploy, so a run that failed or was stopped in between (a build error, Ctrl-C) left the running
server unable to reach its database after its next restart or reboot, and during every update the server couldn't
open new database connections until the deploy.
