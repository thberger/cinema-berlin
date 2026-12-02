#!/bin/sh
# Starts the command it is given as the unprivileged user "app".
#
# Railway mounts a volume as root. If the container starts as root, this hands the data directory to
# "app" first and then gives up root for good. `exec` replaces this script, so the app is process 1
# and gets SIGTERM on a redeploy.
set -e
data="${DATA_DIR:-$RAILWAY_VOLUME_MOUNT_PATH}"
if [ "$(id -u)" = 0 ]; then
    if [ -n "$data" ]; then
        mkdir -p "$data"
        chown app: "$data"
    fi
    exec setpriv --reuid=app --regid=app --clear-groups --no-new-privs "$@"
fi
exec "$@"
