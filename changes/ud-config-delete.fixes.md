Configurations: a configuration is no longer deleted while it is the configuration for new devices or enrollment
codes that still work enroll into it, and no delete leaves devices on a configuration that is gone. A device save,
bulk move, copy, enrollment code or choice of the configuration for new devices that names a configuration deleted
meanwhile answers that it was not found, not a general error. A code made without a configuration is refused while
there is no configuration for new devices, rather than failing every enrollment, and the legacy launcher no longer
creates devices without a configuration.
