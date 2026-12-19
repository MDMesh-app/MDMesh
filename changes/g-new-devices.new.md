Settings → Enrollment sets the configuration for new devices on the server, for every code made with the server
default, shared ones too. A configuration in use can't be deleted: the dialog says what uses it, and can move new
devices or stop codes; setting None stops such codes after a confirm. API: `GET` and
`PUT /rest/private/settings/newDevices`, `GET /rest/private/configurations/{id}/usage`,
`DELETE /rest/private/configurations/{id}?stopCodes=true`.
