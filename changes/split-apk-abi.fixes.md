An app version with an APK per CPU (from the upstream project, or uploaded with `arch`) installs the one for each
phone's CPU, else (or when its SHA-256 isn't known) the universal APK; before, 32-bit phones got the 64-bit APK and
failed. With neither, the device's history says which APK to upload; then run **Install configuration apps**. Phones
that gave up before the update aren't retried by themselves
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)).
