#!/usr/bin/env bash
# HydraGrid alert runner. Every INTERVAL seconds it asks Prometheus (HTTP API, curl + jq) whether
#   (a) a worker container uses more than CPU_THRESHOLD % CPU (100% = one full core), or
#   (b) a worker container is no longer running / reporting metrics.
# Each alert goes to stdout, to ALERT_LOG and to the central rsyslog server.
# Anti-spam: at most one alert per (type, container) every COOLDOWN seconds.
set -uo pipefail   # no -e: one failed query must not stop the loop

PROMETHEUS_URL="${PROMETHEUS_URL:-http://prometheus:9090}"
ALERT_LOG="${ALERT_LOG:-/alerts/alerts.log}"
SYSLOG_HOST="${SYSLOG_HOST:-rsyslog}"
CPU_THRESHOLD="${CPU_THRESHOLD:-90}"
INTERVAL="${INTERVAL:-15}"
COOLDOWN="${COOLDOWN:-120}"
WORKERS="${WORKERS:-hydra-worker1 hydra-worker2 hydra-worker3}"
FRESH_SECONDS="${FRESH_SECONDS:-15}"   # a container not seen by cAdvisor for this long is down

declare -A LAST_SENT   # "TYPE/container" -> epoch seconds of the last alert

# The ONLY place that delivers an alert. To add a channel (Telegram, email...), add it here.
send_alert() {   # $1 = syslog severity (warning|crit), $2 = alert type, $3 = container, $4 = details
  local line
  line="$(date -u '+%Y-%m-%d %H:%M:%S') [${1^^}] $2 $3: $4"
  echo "$line"
  echo "$line" >> "$ALERT_LOG"
  logger --rfc3164 -n "$SYSLOG_HOST" -P 514 -d -t hydragrid-alert -p "local0.$1" "[${1^^}] $2 $3: $4" \
    || echo "alert.sh: could not send alert to syslog at $SYSLOG_HOST:514" >&2
}

# Rate-limited wrapper around send_alert.
alert() {
  local key="$2/$3" now
  now=$(date +%s)
  if (( now - ${LAST_SENT[$key]:-0} >= COOLDOWN )); then
    LAST_SENT[$key]=$now
    send_alert "$@"
  fi
}

# Runs an instant PromQL query and prints the raw JSON answer.
query() {
  curl -fsS --max-time 5 --get "$PROMETHEUS_URL/api/v1/query" --data-urlencode "query=$1"
}

echo "alert.sh: watching [$WORKERS] via $PROMETHEUS_URL every ${INTERVAL}s (CPU > ${CPU_THRESHOLD}%, cooldown ${COOLDOWN}s)"
while true; do
  # Every hydra-* container cAdvisor saw in the last FRESH_SECONDS. cAdvisor keeps exporting stopped
  # containers with an old last_seen timestamp, so "running" means "seen recently".
  if seen=$(query "container_last_seen{name=~\"hydra-.*\"} > time() - $FRESH_SECONDS" | jq -r '.data.result[].metric.name'); then
    if [[ -z "$seen" ]]; then
      echo "alert.sh: no container metrics yet (cAdvisor starting?), skipping this round" >&2
    else
      # (b) worker down
      for w in $WORKERS; do
        grep -qx "$w" <<< "$seen" || alert crit WORKER_DOWN "$w" "container is not running (no metrics from cAdvisor)"
      done
      # (a) CPU above threshold, averaged over the last 30 s
      while read -r name cpu; do
        if awk -v c="$cpu" -v t="$CPU_THRESHOLD" 'BEGIN { exit !(c > t) }'; then
          alert warning HIGH_CPU "$name" "CPU at $(printf '%.0f' "$cpu")% (threshold ${CPU_THRESHOLD}%)"
        fi
      done < <(query 'sum by (name) (rate(container_cpu_usage_seconds_total{name=~"hydra-worker.*"}[30s])) * 100' \
               | jq -r '.data.result[] | "\(.metric.name) \(.value[1])"')
    fi
  else
    echo "alert.sh: could not query Prometheus at $PROMETHEUS_URL" >&2
  fi
  sleep "$INTERVAL"
done
