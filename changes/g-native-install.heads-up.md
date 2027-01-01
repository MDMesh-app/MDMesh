Native installs ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)): the
installer stops on a new `http://` base URL, which Android 9 and later phones can't enroll against and which can't
change once devices have enrolled. For a lab or test install, set `MDMESH_ALLOW_HTTP=1`. A re-run or update keeps a
current `http://` address. A database password set by hand in `ROOT.xml` with anything but letters and digits is still
replaced on every run. If duplicate configuration names then stop the update, the old password is no longer put back:
rename them with SQL and re-run, so that the server reaches its database again. The summary says that Tomcat's port
listens on every network interface, and how to let only your proxy reach it.
