Agent: the device-policy writes for the kiosk, camera, screenshots, factory reset, Safe Mode and user restrictions
go through one place, which skips a value that is already set on Android 11 to 16 (each checked by a device test). A
configuration applied again with nothing changed no longer rewrites them, which is less work for a busy device while
it enters the kiosk. Older Android versions still write every value, as before.
