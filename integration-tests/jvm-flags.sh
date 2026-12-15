#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

JIB_OVERRIDES='{"application":{"jvmFlags":["-Dreview=BUILD_MARKER"]}}' \
    ./kotlin do buildImage > build.log 2>&1 || { cat build.log; exit 1; }
tar -xOf build/tasks/_app_buildImage@jib-plugin/jib-image.tar config.json |
    grep -Fq -- '-Dreview=BUILD_MARKER'
grep -Fq 'JVM flags from JIB_OVERRIDES' build.log

# A user-supplied -cp must not be mistaken for the generated classpath.
cat >> app/module.yaml <<'YAML'
    application:
      jvmFlags: ["-cp", "/CONFIG_MARKER", "-Xmx128m"]
YAML
./kotlin do imageConfig > config.log 2>&1 || { cat config.log; exit 1; }
grep -Fq 'JVM flags from module.yaml' config.log

if grep -E 'BUILD_MARKER|CONFIG_MARKER' build.log config.log; then
    echo 'JVM flag values leaked into task output' >&2
    exit 1
fi
