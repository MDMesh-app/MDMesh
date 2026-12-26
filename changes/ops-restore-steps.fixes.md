Docs: restoring a pre-upgrade dump by hand on Docker (OPERATIONS, Backups and restore) is three numbered steps, and the
old release is built only after the restore printed `Restored.`, so pasting the restore can't build old code
over the upgraded database.
They now also say not to use them to go from 0.7.0 back to 0.6.x, which runs PostgreSQL 14 on its own volume, and point
to "Going back to 14" (UPGRADING, PostgreSQL 18), which says it needs that volume, and how a quick start then gets to
0.6.x.
