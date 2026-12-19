Settings → Enrollment sets the configuration for new devices on the server, for every code made with the server
default, shared ones too; setting it to None stops those codes, after a confirm. A configuration in use can't be
deleted: the dialog says what uses it, and can move new devices or stop codes. API: `GET` and
`PUT /rest/private/settings/newDevices`, `GET /rest/private/configurations/{id}/usage`,
`DELETE /rest/private/configurations/{id}?stopCodes=true`.
