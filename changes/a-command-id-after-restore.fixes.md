After a database restore, or a Roll back to 0.7.0 or later, devices no longer skip new commands. Before, a device
could skip one whose number it had already seen, a wipe included, while the console showed it as done
([docs](https://github.com/MDMesh-app/MDMesh/blob/main/docs/RECOVERY.md#commands-after-a-restore)).
