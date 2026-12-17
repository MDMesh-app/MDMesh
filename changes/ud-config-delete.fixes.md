Configurations: a configuration is no longer deleted while it is the configuration for new devices or enrollment
codes that still work enroll into it, and no delete leaves devices on a configuration that is gone. Saves and choices
that name a configuration deleted meanwhile answer that it was not found, and the console says so in words. An API
save of a device an earlier version left on a deleted configuration is refused unless it moves the device to another
one. The legacy `POST /rest/private/settings/misc` can't take away a working configuration for new devices (by
turning creating new devices off, or leaving none) while codes made without a configuration still work: it is refused
with `error.enrollment.default.codes`. With several customers, `/misc` always turns creating new devices off, so it
is refused while that customer's such codes work.
