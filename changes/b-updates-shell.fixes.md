Native installs: an update, or Erase, backs up the database before it changes the install, and a failed backup leaves
the old release in place. An interrupted update no longer leaves the running server with the wrong database password,
as long as that password is only letters and digits, like the ones the installer writes
([going back a release](https://github.com/MDMesh-app/MDMesh/blob/main/docs/RECOVERY.md#go-back-to-the-previous-release-on-a-native-install)).
From source: a build that fails during `./setup.sh --update` leaves the install unchanged, and the check for duplicate
configuration names also runs when the database was stopped.
