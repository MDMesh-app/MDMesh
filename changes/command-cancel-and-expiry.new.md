Device command history now shows a live expiry countdown and a Cancel action for pending commands, plus one-click
Re-send (with confirmations preserved) for expired or failed lock, ring, reboot, and app-scan commands and Retry apply
for failed configuration applies. Also fixes command `issuedAt` formatting so the server sends ISO-8601 timestamps and
the Android agent enforces command TTLs against both ISO-8601 and legacy epoch-millisecond timestamps.
