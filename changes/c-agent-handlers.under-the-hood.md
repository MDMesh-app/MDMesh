Agent: an app hidden with `setApplicationHidden` counts as installed, and a command handler that times out reports its
command failed instead of stopping the check-in (thanks @fanstarwars). Location, connectivity and app permission rules
share one mechanism from the application settings work in #221, not in this release (thanks @jzelez).
