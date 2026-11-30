#!/usr/bin/env bash
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then
    echo 'Run this script with sudo.' >&2
    exit 1
fi
. /etc/os-release
if [ "$ID" != ubuntu ] || [ "$VERSION_ID" != 24.04 ]; then
    echo 'This bootstrap targets Ubuntu 24.04 LTS only.' >&2
    exit 1
fi
if ! command -v docker >/dev/null 2>&1; then
    export DEBIAN_FRONTEND=noninteractive
    apt-get update
    # Ubuntu archive signatures are verified by APT, including when using Tencent's configured mirror.
    apt-get install -y ca-certificates curl docker.io docker-compose-v2
fi
if ! docker compose version >/dev/null 2>&1; then
    echo 'Docker is installed but the Compose v2 plugin is missing; inspect the existing installation before changing packages.' >&2
    exit 1
fi
systemctl enable --now docker
docker version --format '{{.Server.Version}}'
docker compose version
