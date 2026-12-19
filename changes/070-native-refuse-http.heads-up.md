Native install: the installer stops on a new `http://` base URL, which Android 9 and later phones can't enroll
against, unless `MDMESH_ALLOW_HTTP=1` is set for a lab or test install; a re-run or update keeps a current `http://`
address. The summary says that Tomcat's port listens on every interface, and how to let only your proxy reach it.
