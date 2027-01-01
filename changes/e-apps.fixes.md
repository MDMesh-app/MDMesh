Apps: uploading an APK, split bundle or link for an app already in the Library adds a version to it instead of
failing. For a role without `edit_application_versions`, such an upload is for a one-off deploy only. Bulk **Install
app** updates devices that already have the app, instead of answering "downgrade blocked". A new install of an app
replaces the one a device still has waiting (shown as expired).
