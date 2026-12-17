Commands and configurations say why they wait. A command the device's agent doesn't report it can run (Clear PIN
lockout before agent 0.5.0, say) gets an amber note instead of "queued", and its history names the missing capability
if it expires. A device that can't apply app permission rules (agent before 0.5.0, or not the device owner) says they
need agent 0.5.0 or later as the device owner, and Retry apply answers `appPermissionsUnsupported`. Configurations
calls out-of-sync devices out of sync, not applying.
