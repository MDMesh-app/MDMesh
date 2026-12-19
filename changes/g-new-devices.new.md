Settings → Enrollment sets the configuration for new devices on the server: codes made with the server default enroll
into it, including codes already shared, and Enroll's first option names it. Before you delete a configuration, the
dialog says what still uses it: devices, the configuration for new devices (which it can change), or enrollment codes
that still work (which it can stop). Setting the configuration for new devices to None while codes made with the
server default still work asks you to confirm, then stops those codes. API: `GET` and
`PUT /rest/private/settings/newDevices`, `GET /rest/private/configurations/{id}/usage`, and
`DELETE /rest/private/configurations/{id}?stopCodes=true`.
