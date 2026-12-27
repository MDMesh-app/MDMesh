Console: a server that accepts the connection but never answers no longer leaves pages loading forever. After 30
seconds a request counts as unreachable, so each section says it can't reach the server and offers **Retry**. Uploads,
F-Droid searches and update checks get longer.
Extensions: an `apiClient` call with no answer after 30 seconds throws an `ApiError` with `httpStatus` 0, and a
cancelled call rejects with an `AbortError` instead of an `ApiError`
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)).
