Agent: the device-policy writes for the kiosk, camera, screenshots, factory reset, Safe Mode, Wi-Fi, location settings,
app permissions and user restrictions go through one place, which skips a value that is already set on Android 11 to 16.
A configuration applied again with nothing changed no longer rewrites them, which is less work for a busy device while
it enters the kiosk. Older Android versions write every value: on Android 7 to 10 the kiosk now also rewrites its
uninstall blocks and restrictions on each apply, where it used to skip those already set.
