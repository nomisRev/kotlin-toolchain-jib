#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

cat >> app/module.yaml <<'YAML'
    application:
      jvmFlags: ["-Xmx128m"]
YAML
./kotlin do imageConfig > config.log 2>&1 || { cat config.log; exit 1; }

export JIB_OVERRIDES='{"application":{"jvmFlags":["-Xmx512m","-Dmessage=hello world"]}}'
./kotlin do buildImage > build.log 2>&1 || { cat build.log; exit 1; }
tar -xOf build/tasks/_app_buildImage@jib-plugin/jib-image.tar config.json |
    grep -Fq '"Entrypoint":["java","-Xmx512m","-Dmessage=hello world","-cp"'

grep -F 'Entrypoint java -Xmx128m -cp' config.log
grep -F 'Entrypoint java -Xmx512m -Dmessage=hello world -cp' build.log
grep -F 'Container entrypoint set to [java, -Xmx512m, -Dmessage=hello world, -cp,' build.log
