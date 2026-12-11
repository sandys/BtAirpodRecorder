#!/bin/sh
set -eu

ROOT=$(git rev-parse --show-toplevel 2>/dev/null) || {
  echo "error: initialize or clone this as a Git repository first." >&2
  exit 1
}
cd "$ROOT"
chmod +x .githooks/pre-commit scripts/validate.sh scripts/validate-native.sh
git config core.hooksPath .githooks
echo "Installed commit hooks from $ROOT/.githooks"
