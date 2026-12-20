`./setup.sh` (and `--update`) builds the new images before it backs up the database and writes the new version to
`.env`. A build that fails now stops with the install unchanged: no dump is taken, `.env` still names the version that
runs, and going back to that version's checkout is no longer refused as a downgrade.
