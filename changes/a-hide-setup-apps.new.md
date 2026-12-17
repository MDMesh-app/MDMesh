Enrollment: a QR code can name system apps for the agent to hide during setup on Android 12 and later, such as an
OEM's own setup pages (`com.mdmesh.HIDE_PACKAGES`), and the setup wizard then finishes with no tap after the Wi-Fi
step. Hidden apps stay hidden until a factory reset, and a launcher comes back if no other is left. Seen working on a
Lenovo TB311XU so far. The console can't add the key to its QR codes yet. Needs agent 0.7.0
([agent README](https://github.com/MDMesh-app/MDMesh/blob/main/agent-android/README.md#real-provisioning-production);
thanks @alessfi).
