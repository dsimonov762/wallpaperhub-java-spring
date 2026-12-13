#!/bin/sh
# usage: mvnw-retry <arguments of ./mvnw>      (run in the directory of mvnw, as in the Dockerfiles)
#
# Maven Central answers 429 (too many requests) to the shared addresses of CI runners, for minutes at a time, and nothing is cached
# on a fresh runner: the wrapper cannot download Maven, and a loop of the same request cannot outwait it. So the second attempt goes
# through Google's mirror of Maven Central (the distribution through MVNW_REPOURL, every artifact through a settings.xml mirror),
# the third through Central again, and so on, with growing pauses.
# Only a download problem is tried again: a compile error or a failed test ends the script at once, with the exit code of Maven.
set -u
MIRROR="https://maven-central.storage-download.googleapis.com/maven2"
MAX=4
PAUSE=${MVNW_RETRY_PAUSE:-20}   # seconds, times the number of the attempt; the tests of this script set it to 0
NETWORK='429|Too Many Requests|Could not transfer artifact|Connection reset|Connection timed out|Read timed out|Failed to fetch|UnknownHostException|Temporary failure in name resolution|Network is unreachable|Premature end of Content-Length|Server returned HTTP response code: 5|Connection refused|ConnectException|Connect timed out|SocketTimeoutException'

log=$(mktemp)
settings=$(mktemp)
printf '%s\n' "<settings><mirrors><mirror><id>central-mirror</id><mirrorOf>central</mirrorOf><url>$MIRROR</url></mirror></mirrors></settings>" > "$settings"

attempt=1
while :; do
  if [ $((attempt % 2)) -eq 1 ]; then
    ./mvnw "$@" > "$log" 2>&1
    rc=$?
  else
    MVNW_REPOURL="$MIRROR" MAVEN_ARGS="-s $settings" ./mvnw "$@" > "$log" 2>&1
    rc=$?
  fi
  cat "$log"
  [ "$rc" -eq 0 ] && exit 0
  # a failure of the build itself is final; but only an attempt through Central can say so: a mirror may lack an artifact that
  # was published a minute ago, and then Central, once it answers again, is the one to ask
  if [ $((attempt % 2)) -eq 1 ]; then grep -qiE "$NETWORK" "$log" || exit "$rc"; fi
  [ "$attempt" -ge "$MAX" ] && exit "$rc"
  if [ $((attempt % 2)) -eq 1 ]; then next="through the Google mirror"; else next="through Maven Central again"; fi
  echo "mvnw-retry: download problem (attempt $attempt of $MAX), next $next after $((attempt * PAUSE)) s" >&2
  sleep $((attempt * PAUSE))
  attempt=$((attempt + 1))
done
