API: the legacy `POST /rest/private/settings/misc` no longer turns creating new devices off, or leaves no configuration
for new devices, while enrollment codes made without a configuration still work. Those codes would still be listed as
working but could no longer enroll. It is refused with `error.enrollment.default.codes` and their number, as the
`PUT /rest/private/settings/newDevices` clear is, and nothing changes.
