After a database restore, or a Roll back to 0.7.0 or later, devices no longer skip new commands. Before, a device could skip
one whose number it had already seen, a wipe included, while the console showed it as done. A late result from before
the restore no longer closes a new command that is still waiting for its device either. Older agents get this too
([Commands after a restore](https://github.com/MDMesh-app/MDMesh/blob/main/docs/OPERATIONS.md#commands-after-a-restore)).
