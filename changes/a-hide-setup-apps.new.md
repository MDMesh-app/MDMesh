Enrollment: a QR code can name system apps for the agent to hide during setup on Android 12 and later, such as an
OEM's setup pages (`com.mdmesh.HIDE_PACKAGES`), so setup finishes with no tap after Wi-Fi. They stay hidden until a
factory reset, and a launcher comes back if no other is left. Seen working on a Lenovo TB311XU; the console can't add
the key yet. Needs agent 0.7.0
([agent README](https://github.com/MDMesh-app/MDMesh/blob/main/agent-android/README.md#real-provisioning-production);
thanks @alessfi).
