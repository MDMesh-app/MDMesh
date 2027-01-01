Agent: when Android refuses to run its background service in the foreground, the scheduled check-ins go on, instead of
the whole agent closing (thanks @fanstarwars). Credentials it can't save or read during setup no longer crash it.
**GPS (fresh fix)** asks the network provider when GPS has no fix, instead of reporting a position that could be days
old; a check-in can take up to 5 seconds longer (#335). A switch to Always-on takes effect at the check-in that
delivers it. Needs agent 0.7.0.
