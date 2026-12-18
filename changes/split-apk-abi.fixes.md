An app version with a separate APK for each CPU (32-bit and 64-bit ARM, carried over from Headwind or uploaded through
the API with `arch`) now installs on each phone the APK for its CPU, and the universal APK only when there is none for
it. Before, the 64-bit APK went to every phone unless the version also had a universal APK, so 32-bit phones failed to
install it. With neither, the install fails and the device's history says which APK to upload; then run **Install
configuration apps** on the device. Phones that gave up on such an app before the update aren't retried by themselves
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)).
