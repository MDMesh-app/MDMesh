Native install: a database password set by hand in `ROOT.xml` with anything but letters and digits is still replaced
on every run, as before. When duplicate configuration names stop the update, it is no longer put back: rename them
with SQL and re-run, so that the server reaches its database again. An installer-made password (48 hex characters)
is kept.
