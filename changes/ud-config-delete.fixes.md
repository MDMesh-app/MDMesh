Configurations: no delete leaves devices on a configuration that is gone, and a save naming one deleted meanwhile says
it was not found. An API save of a device still on a deleted configuration is refused unless it moves the device, and
so is a legacy `POST /rest/private/settings/misc` that would take away a working configuration for new devices while
codes made without one still work (`error.enrollment.default.codes`,
[UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)).
