API: the legacy `POST /rest/private/settings/misc` no longer takes away a working configuration for new devices, by
turning creating new devices off or leaving no configuration, while enrollment codes made without a configuration still
work. Those codes would still be listed as working but could no longer enroll. It is refused with
`error.enrollment.default.codes` and their number, as the `PUT /rest/private/settings/newDevices` clear is, and nothing
changes. A save that keeps new devices off or without a configuration, as a client saving other settings sends them
back, goes through as before. On an install with several customers `/misc` always turns creating new devices off, so it
is refused while that customer's codes made without a configuration still work.
