Native installs: an update backs up the database before it changes the install. If the backup fails, the old release
stays installed, and its server is started again if it was running, or the installer says why not; before, the new
release was left in place with the server stopped. Erase (`REPLACE_DATA=yes`) now writes the same backup to
`/opt/mdmesh/backups/` before it drops the data, and that backup stays there.
