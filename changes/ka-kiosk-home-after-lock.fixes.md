Kiosk: entering a kiosk, or going back into one, tells other apps that the home app changed only once the kiosk has
locked, so they no longer put their own screen over it (#344). A kiosk that doesn't lock is shown again once the
screen is on and unlocked, and gets the home app 30 seconds later if it still hasn't locked. Needs agent 0.7.0.
