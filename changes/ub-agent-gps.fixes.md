Agent: with Location reporting on **GPS (fresh fix)**, a device where GPS has no fix (indoors, say) asks the network
provider next, instead of reporting a last known position that could be days old. A check-in can take up to 5 seconds
longer while it waits. Needs agent 0.7.0 (#335).
