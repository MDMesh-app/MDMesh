A server that can't start now recovers by itself: it waits up to a minute for the database, clears the migration lock a
killed server left behind, and exits if it still fails, so that Docker or systemd starts it again. Before, it answered
404 until someone restarted it. The Docker server has a health check. After the server's clock ran ahead and was
corrected, devices' state, capabilities, agent version and locations update again at once, as long as the phone's own
clock was right. `scripts/pg-upgrade-18.sh` no longer runs during an update.
