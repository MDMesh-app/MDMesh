Android agent: a device that loses contact with the server for 30 minutes under a custom Private DNS hostname now falls
back to automatic Private DNS, reports it, and gets the hostname again at its next check-in. The agent also keeps its
wake alarm and its process when startup, storage or Android itself fails, removes the install session of a failed
update, and receives a queued update of itself during quiet hours.
