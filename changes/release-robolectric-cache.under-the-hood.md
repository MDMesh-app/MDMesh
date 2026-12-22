Releases: the release job takes the agent tests' Robolectric jars from CI's cache, so it no longer downloads them
from Maven Central each time (a Central error failed v0.6.0's first release run).
