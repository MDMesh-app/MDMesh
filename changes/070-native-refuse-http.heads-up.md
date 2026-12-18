Native install: the installer stops on a new `http://` base URL, because Android 9 and later phones can't enroll
against it and the address can't change once devices have enrolled. For a lab or test install, set
`MDMESH_ALLOW_HTTP=1`. A re-run or update keeps an install's current `http://` address without it.
