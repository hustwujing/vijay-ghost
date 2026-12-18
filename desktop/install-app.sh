#!/bin/bash
set -euo pipefail
export PATH=/usr/bin:/bin:/usr/sbin:/sbin
exec /usr/bin/python3 -I "$(dirname "$0")/install_app.py" "$@"
