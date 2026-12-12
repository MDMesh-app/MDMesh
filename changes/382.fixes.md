Uploading a bundletool `.apks` that has `splits/` next to `standalones/` or `instant/` no longer installs those APKs
as splits, which made the install fail. With splits present, the standalone and instant APKs are left out.
