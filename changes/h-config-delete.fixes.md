Deleting a configuration no longer leaves devices on it. API clients: a save of a device still on a deleted one is
refused unless it moves the device, and so can be a legacy `POST /rest/private/settings/misc`
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)).
