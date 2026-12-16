#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

# A preview must not require installed helpers, host tokens or Docker.
cat >> app/module.yaml <<'YAML'
      credHelper: { helper: missing-preview-helper }
    to:
      image: localhost:5000/demo
      auth: { username: preview, passwordFromHost: MISSING_PREVIEW_TOKEN }
YAML
./kotlin do imageConfig > inspection.log 2>&1 || { cat inspection.log; exit 1; }
grep -F 'localhost:5000/demo:latest' inspection.log
if grep -F 'runDocker' inspection.log; then
    echo "Unexpected container launch command in image preview" >&2
    exit 1
fi
