#!/usr/bin/env bash
# fill.sh DIR TAG: runs docker/server.Dockerfile's build stage online with DIR as its m2 context, then copies the
# repository it filled back into DIR. DIR is left as it was when the build fails.
set -euo pipefail
dir=$1 tag=$2
docker build --target build --build-context m2="$dir" -f docker/server.Dockerfile -t "$tag" .
id=$(docker create "$tag")
trap 'docker rm "$id" >/dev/null; docker rmi "$tag" >/dev/null' EXIT
docker cp "$id:/root/.m2/repository/." "$dir/"
# Records of failed lookups are no cache: Maven would not retry them for a day (as tests/native/lib/host.sh).
find "$dir" -type f \( -name '*.lastUpdated' -o -name resolver-status.properties \) -delete
du -sh "$dir"
