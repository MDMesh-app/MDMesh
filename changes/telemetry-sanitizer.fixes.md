Agent check-in: sanitize untrusted telemetry before storage — strip NUL bytes in JSON before serialization, drop invalid
or non-numeric GPS coordinates from both `device_location` and `device_state.telemetry`, clamp out-of-range battery
readings to null, and clamp non-positive or far-future timestamps (`capturedAt`, `lastBootAt`, and event timestamps) so
a skewed device clock cannot poison location history.
