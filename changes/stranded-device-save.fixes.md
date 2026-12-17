API: saving a device that an earlier version left on a deleted configuration, with `PUT /rest/private/devices`, is now
refused with `error.configuration.not.found` and changes nothing. Before, it answered OK and changed the device's
groups, but nothing else. A save that moves the device to another configuration goes through.
