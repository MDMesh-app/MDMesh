Kiosk: route `setStatusBarDisabled` through `DpmWrites` around lock-task transitions when system info and
notifications are hidden, and restore the status bar on kiosk exit, setup-wizard hold, and boot-without-kiosk
recovery so the notification shade is never left locked outside kiosk (stock Android 9–15 lock task still displays
transient bars on edge swipe).
