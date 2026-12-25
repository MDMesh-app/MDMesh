Native installs: an update backs up the database before it changes anything else. If the backup fails, the old release
stays installed and is started again; before, the new release was left in place with the server stopped. Erase
(`REPLACE_DATA=yes`) now writes the same backup to `/opt/mdmesh/backups/` before it drops the data.
