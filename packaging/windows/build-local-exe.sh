#!/bin/sh
set -eu

SCRIPT_DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
PROJECT_ROOT="$(CDPATH= cd -- "$SCRIPT_DIR/../.." && pwd)"

cd "$PROJECT_ROOT"
mvn -q -Pwindows-exe-local -DskipTests clean package

echo
echo "Готово: $PROJECT_ROOT/target/BCLauncher.exe"
