Bulk commands show red when no device got one and amber when some were skipped, instead of green "queued". A device
that fails is skipped and the rest are still queued. Deploy, a bulk Custom kiosk and **Install configuration apps**
say how many devices or apps weren't sent, and the Install configuration apps API answers `{queued, failed}`.
