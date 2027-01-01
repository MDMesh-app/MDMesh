REST API: new `/rest/private/settings/newDevices` and `/rest/private/configurations/{id}/usage`, and `stopCodes=true`
on `DELETE /rest/private/configurations/{id}`. `POST /rest/private/agent/v1/bulk/sync` wakes many devices, and
`PUT /rest/private/applications/versions` takes `sha256` and split-bundle `parts`. Dates in command history are
ISO-8601.
