Agent protocol 1.13, 1.14 and 1.15, all additive. 1.15 adds the connectivity schedule. The server now sends a
command's `issuedAt` as ISO-8601, as the protocol says. Agent 0.7.0 drops a command older than its positive
`ttlSeconds` value (the server sets none yet), and still reads the epoch milliseconds that older servers send
([VERSIONING](https://github.com/MDMesh-app/MDMesh/blob/main/proto/VERSIONING.md)).
