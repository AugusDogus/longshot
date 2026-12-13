#!/usr/bin/env sh
# Runs the scroll-motion model with Tear. Needs TEAR_HOME (a Tear checkout) and `tear` on PATH.
# Extra arguments go to `tear test`, for example --runs 2000, --plant-bug or --replay <token>.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
: "${TEAR_HOME:?Set TEAR_HOME to a checkout of https://github.com/anomalyco/tear}"
"$TEAR_HOME/hosts/kotlin/gradlew" -q -p "$here" installDist
exec tear test --host "$here/build/install/capture-model/bin/capture-model" "$@"
