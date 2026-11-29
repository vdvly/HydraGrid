# Alert runner: alert.sh loop (foreground) + cron for the log cleanup script.
FROM alpine:3.20
# logger = util-linux logger (supports -n/-P for remote syslog; busybox's does not)
RUN apk add --no-cache bash curl jq logger tar findutils
COPY crontab /etc/crontabs/root
COPY entrypoint.sh /entrypoint.sh
CMD ["sh", "/entrypoint.sh"]
