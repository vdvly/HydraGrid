#!/usr/bin/env bash
# Archives centralized log files older than N days into a timestamped tar.gz, then deletes them.
# Usage: cleanup_logs.sh [DAYS]        (default 1)
# Env:   LOG_DIR (default ./central-logs), ARCHIVE_DIR (default ./archive), SYSLOG_HOST (default rsyslog)
# Safe to run twice: a second run finds nothing old and does nothing.
# Cron example (every night at 03:00):
#   0 3 * * * LOG_DIR=/srv/hydragrid/central-logs ARCHIVE_DIR=/srv/hydragrid/archive /srv/hydragrid/scripts/cleanup_logs.sh 1
set -euo pipefail

DAYS="${1:-1}"
LOG_DIR="${LOG_DIR:-./central-logs}"
ARCHIVE_DIR="${ARCHIVE_DIR:-./archive}"
SYSLOG_HOST="${SYSLOG_HOST:-rsyslog}"

[[ "$DAYS" =~ ^[0-9]+$ ]] || { echo "cleanup_logs.sh: DAYS must be a whole number, got '$DAYS'" >&2; exit 1; }
[[ -d "$LOG_DIR" ]] || { echo "cleanup_logs.sh: log directory '$LOG_DIR' does not exist" >&2; exit 1; }
mkdir -p "$ARCHIVE_DIR"

# Log files not modified for more than DAYS days (relative names, sorted).
mapfile -t OLD < <(cd "$LOG_DIR" && find . -maxdepth 1 -type f -name '*.log' -mmin +$((DAYS * 1440)) \
                    | sed 's|^\./||' | sort)

if (( ${#OLD[@]} == 0 )); then
  msg="nothing to archive: no log older than $DAYS day(s) in $LOG_DIR"
else
  archive="$ARCHIVE_DIR/central-logs-$(date -u +%Y%m%d-%H%M%S).tar.gz"
  tar -czf "$archive" -C "$LOG_DIR" "${OLD[@]}"
  tar -tzf "$archive" > /dev/null          # make sure the archive is readable before deleting anything
  (cd "$LOG_DIR" && rm -f -- "${OLD[@]}")
  msg="archived ${#OLD[@]} log file(s) older than $DAYS day(s) into $archive and deleted them: ${OLD[*]}"
fi

echo "$(date -u '+%Y-%m-%d %H:%M:%S') cleanup: $msg"
logger --rfc3164 -n "$SYSLOG_HOST" -P 514 -d -t hydragrid-cleanup -p local0.info "$msg" \
  || echo "cleanup_logs.sh: could not send to syslog at $SYSLOG_HOST:514" >&2
