#!/bin/sh
# Exercise the Toolchain's project model, which validates outputs before task actions run.
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh
cat >> app/module.yaml <<'YAML'
    outputPaths:
      tar: out/demo.tar
      digest: out/demo.digest
      imageId: out/demo.id
      imageJson: out/demo.json
YAML

./kotlin do imageConfig
test ! -e app/out/demo.tar
./kotlin do buildImage
tar -tf app/out/demo.tar | grep -Fx manifest.json
for file in app/out/demo.digest app/out/demo.id; do
    test -s "$file"
    grep -Fq "$(cat "$file")" app/out/demo.json
done
