Docker installs: once the database is on PostgreSQL 18, don't use the usual restore steps to go from 0.7.0 back to
0.6.x. 0.6.x runs PostgreSQL 14 on its own volume, so it wouldn't see what they restore. Follow
[Going back to 14](https://github.com/MDMesh-app/MDMesh/blob/main/docs/POSTGRESQL_18.md#going-back-to-14), which needs
that volume.
