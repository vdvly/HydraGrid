#!/bin/sh
# Start cron in the background (log cleanup), then run the alert loop as the main process.
set -e
crond -b -l 8
echo "entrypoint: crond started, cleanup schedule:"
grep -v '^#' /etc/crontabs/root
exec bash /alerts/alert.sh
