Installers: a new `BASE_URL` or hostname that the server can't use, such as `192.168.1.010`, stops the install with
the reason ([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)). The
Cloudflare Tunnel token is hidden as you type it, and a failed step shows its error and what to check. Tomcat's error
pages no longer show its version, unless a native `server.xml` already names an `ErrorReportValve`.
