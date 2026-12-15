#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

cp app/module.yaml base.yaml
failures=0
expect_rejection() {
    if ./kotlin do imageConfig > inspection.log 2>&1; then
        echo "imageConfig accepted invalid $1" >&2
        failures=$((failures + 1))
    elif ! grep -F "$1" inspection.log; then
        cat inspection.log >&2
        exit 1
    fi
}

export JIB_OVERRIDES='{"to":{"image":"Invalid Repo"}}'
expect_rejection 'to.image'
export JIB_OVERRIDES='{"to":{"tags":["ok","bad tag"]}}'
expect_rejection 'to.tags[1]'
unset JIB_OVERRIDES

cat >> app/module.yaml <<'YAML'
    run:
      environment: { MODE: development }
      environmentFromHost: { MODE: APP_MODE }
YAML
expect_rejection 'run.environmentFromHost'

cp base.yaml app/module.yaml
cat >> app/module.yaml <<'YAML'
    dockerClient:
      environment: { PROXY: local }
    run:
      environmentFromHost: { PROXY: APP_PROXY }
YAML
expect_rejection 'PROXY'

# A preview must not require installed helpers, host tokens or Docker.
cp base.yaml app/module.yaml
cat >> app/module.yaml <<'YAML'
      credHelper: { helper: missing-preview-helper }
    to:
      image: localhost:5000/demo
      auth: { username: preview, passwordFromHost: MISSING_PREVIEW_TOKEN }
    run:
      environmentFromHost: { MODE: MISSING_PREVIEW_MODE }
YAML
./kotlin do imageConfig > inspection.log 2>&1 || { cat inspection.log; exit 1; }
grep -F -- '-e MODE localhost:5000/demo:latest' inspection.log
test "$failures" -eq 0
