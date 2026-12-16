API: `GET` and `PUT /rest/private/settings/newDevices` read and set the configuration for new devices, and
`GET /rest/private/configurations/{id}/usage` says what keeps a configuration from being deleted.
`DELETE /rest/private/configurations/{id}?stopCodes=true` stops the enrollment codes that name it first. Clearing the
configuration for new devices while codes made without a configuration still work is refused with their number,
unless the `PUT` sends `"stopCodes": true`: then it stops them in the same step.
