Configurations and applications: `autoUpdate` on a configuration now follows each new latest app version (excluding
apps set to Remove) and wakes affected devices via configuration-update events; `PUT /private/applications/versions`
now accepts and validates `sha256` and split-bundle `parts`, and rejects uploaded APKs whose package ID does not match
the target application.
