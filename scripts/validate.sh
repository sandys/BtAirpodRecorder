#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT"

# Never put dependency/build caches under $HOME.
export npm_config_cache="$ROOT/.cache/npm"
export npm_config_logs_dir="$ROOT/.cache/npm/_logs"
export GRADLE_USER_HOME="$ROOT/.cache/gradle"

npm run validate:js
npm run validate:native
