Apps: uploading an APK, split bundle, or link for a package already in your Library now adds or updates a version on
that app instead of silently failing with a duplicate-application error, preserving `sha256` and split-bundle `parts`
so configurations following latest versions pick up the new release. Roles without `edit_application_versions` are told
the upload is hosted for one-off deploy only.
