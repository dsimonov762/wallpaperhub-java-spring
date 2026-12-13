#!/usr/bin/env bash
# Docker Desktop publishes container ports from 49153-65535 and then has to bind the same port number on the host. When the host
# also hands out that range for outgoing connections (the Linux default is 32768-60999; a Maven run opens thousands of loopback
# connections), the bind can fail without a word: Docker still lists the mapping, nothing listens on the host, and every connection
# to that port is refused. Found with 100 runs of `./mvnw clean verify` (27 runs hit it, 8 failed), gone with the setting below.
# This only warns. Tests: PORT_RANGE_FILE and the PATH can be replaced.
set -eu
command -v docker >/dev/null 2>&1 || exit 0
docker info 2>/dev/null | grep -q "Operating System: Docker Desktop" || exit 0
read -r low high < "${PORT_RANGE_FILE:-/proc/sys/net/ipv4/ip_local_port_range}" 2>/dev/null || exit 0
if [ "$high" -gt 49152 ]; then
  echo "WARNING: this host uses ports $low-$high for outgoing connections, and Docker Desktop publishes container ports from 49153 up." >&2
  echo "  A published port that the host already uses is refused for the whole life of the container (random test failures)." >&2
  echo "  Fix once:  echo 'net.ipv4.ip_local_port_range = 32768 49152' | sudo tee /etc/sysctl.d/99-docker-ports.conf && sudo sysctl --system" >&2
fi
