Console extension API: an app (`Application`) has two optional fields, `urlArmeabi` and `urlArm64`, the latest
version's per-CPU APKs, which a version can have instead of a universal one (`url`). The server already sent them.
Adding them changes nothing for existing extensions.
