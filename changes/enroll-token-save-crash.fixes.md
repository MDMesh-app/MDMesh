Agent: during setup, a failed save of the QR's enrollment code (Android 12 and later) and saved credentials that can't
be read no longer crash the agent. It logs the failure and keeps trying. Until the storage can be read, the agent's
screen shows "…" as the Device ID, or "Enrolling…" with the last error. If that stays, factory-reset the device and
scan a QR code again.
