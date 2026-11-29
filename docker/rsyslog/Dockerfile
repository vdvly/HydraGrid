# Central log server: receives syslog on UDP/TCP 514, writes one file per host.
FROM alpine:3.20
RUN apk add --no-cache rsyslog
COPY rsyslog.conf /etc/rsyslog.conf
# -n: stay in the foreground (required in a container)
CMD ["rsyslogd", "-n", "-f", "/etc/rsyslog.conf"]
