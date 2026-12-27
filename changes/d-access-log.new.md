Docker installs: with `EDGE_ACCESS_LOG=1` in `.env`, the edge logs every request it answers, also those that never
reach the server, for 30 days by default, keeping no header but the user agent and replacing secrets in URLs with
`REDACTED`. A quick start set up before 0.7.0 needs two lines added to its compose file first
([OPERATIONS.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/OPERATIONS.md#access-log), #303, thanks
@Przemek-Magic).
