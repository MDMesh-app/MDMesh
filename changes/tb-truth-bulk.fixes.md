Bulk commands show red when no device got one and amber when some were skipped, not green "queued"; a device that
fails is skipped and the rest still queue. Deploy, a bulk Custom kiosk and **Install configuration apps** say what
wasn't sent (that API answers `{queued, failed}`).
