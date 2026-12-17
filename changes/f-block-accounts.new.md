Configurations can block adding and removing accounts (Security → **Accounts**), so nobody adds a second Google
account to a managed phone or removes the one it was set up with. Accounts already on the device stay, and an app
that manages its own accounts can still add them itself. Not managed lifts a block the configuration set, and
existing configurations leave accounts unmanaged. Needs agent 0.7.0 (#141, thanks @MastermanT).
