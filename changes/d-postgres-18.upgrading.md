Docker installs: PostgreSQL 18 replaces PostgreSQL 14, which is end of life. New installs start on 18. An existing
install keeps running on 14 until you move its database once with `scripts/pg-upgrade-18.sh` (a few minutes offline).
The 14 volume is kept for going back. The script needs about 2.5 times the 14 volume's size free on Docker's disk,
and checks that before it changes anything. A quick start downloads the script with a block that needs minisign and
runs it only when it matches the signed release manifest. Until a quick start has moved, copy only the `cloudflared`
`image:` line when you update images by hand. From source, `./setup.sh --update` stops until you have moved
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#postgresql-18); thanks
@clepoittevin).
