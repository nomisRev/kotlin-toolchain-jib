#!/bin/sh
# Exercise the Toolchain's project model, which validates outputs before task actions run.
set -eu
cd "$(dirname "$0")/.."
project=$(mktemp -d)
trap 'rm -rf "$project"' EXIT
cp kotlin project.yaml libs.versions.toml "$project/"
mkdir "$project/jib-plugin" "$project/app"
cp -R jib-plugin/src jib-plugin/module.yaml jib-plugin/plugin.yaml "$project/jib-plugin/"
cd "$project"
unset JIB_OVERRIDES
mkdir app/src
echo 'fun main() = println("hello")' > app/src/main.kt
cat > app/module.yaml <<'YAML'
product: jvm/app
plugins:
  jib-plugin:
    enabled: true
    from:
      image: scratch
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
