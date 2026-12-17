Docker installs: the edge can log every request it answers, also those that never reach the server, once `.env` says
`EDGE_ACCESS_LOG=1` (kept 30 days by default). It keeps no header but the user agent, and replaces secrets in URLs
with `REDACTED`. A quick start set up before 0.7.0 needs two lines added to its compose file first
([OPERATIONS.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/OPERATIONS.md#access-log), #303, thanks
@Przemek-Magic).
