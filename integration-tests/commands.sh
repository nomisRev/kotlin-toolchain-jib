#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

./kotlin show commands > commands.log 2>&1 || { cat commands.log; exit 1; }
awk '$4 == "jib-plugin" {print $2}' commands.log | sort > actual
printf '%s\n' buildImage loadImage publishImage > expected
diff -u expected actual
