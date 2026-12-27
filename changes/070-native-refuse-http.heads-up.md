Native install: the installer stops on a new `http://` base URL, which Android 9 and later phones can't enroll
against and which can't change once devices have enrolled, unless `MDMESH_ALLOW_HTTP=1` is set for a lab or test
install; a re-run or update keeps a current `http://` address.
