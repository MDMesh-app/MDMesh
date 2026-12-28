Device reachability and interactive fast-sync: the device state endpoint now reports whether each device currently
holds an open live wake channel (`wsConnected`), shown as a live-channel status badge on both the device page and the
device inspector drawer. **Sync now** on the device page and inspector drawer requests an interactive fast-sync wake
(`POST /rest/private/agent/v1/devices/{id}/sync?mode=interactive`) so connected agents check in rapidly while you wait.
