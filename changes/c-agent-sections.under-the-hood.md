Agent: location, connectivity and app permission rules in a configuration are applied by one shared mechanism, taken
from the application settings work in #221, which is not in this release (thanks @jzelez). An app permission the
configuration dropped stops counting for the kiosk guard as soon as it is released, even when another rule in the
same configuration failed.
