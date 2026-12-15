Agent: entering a kiosk no longer reads every installed app's permissions first, which took up to a second on a busy
device. When the kiosk ends, the permissions it fixed are released as before, and MDMesh's apps keep the ones MDMesh
grants them outside a kiosk. A permission fixed before the kiosk started that no permission rule sets, which only an
older agent leaves behind, is now released too. A kiosk already running when the agent updates still ends the old way.
