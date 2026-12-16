Kiosk: entering a kiosk, or going back into one, tells other apps that the home app changed only once the kiosk has
locked, so they no longer put their own screen over it (#344). A kiosk that doesn't lock is shown again once the
screen is on and unlocked. If 30 seconds later it still hasn't locked and the screen is on and unlocked, it gets the
home app anyway. Needs agent 0.7.0.
