#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

cat >> app/module.yaml <<'YAML'
    to:
      image: localhost:5000/demo:configured
    application:
      jvmFlags: ["-Xmx128m", "-Dmessage=hello world"]
YAML

# A stale CI variable must not redirect the image or change the launch command.
export JIB_OVERRIDES='{"to":{"image":"localhost:5000/demo:stale"},"application":{"jvmFlags":["-Xmx512m"]}}'
./kotlin do imageConfig > config.log 2>&1 || { cat config.log; exit 1; }
./kotlin do buildImage > build.log 2>&1 || { cat build.log; exit 1; }

image=build/tasks/_app_buildImage@jib-plugin/jib-image.tar
tar -xOf "$image" manifest.json | grep -F '"localhost:5000/demo:configured"'
tar -xOf "$image" config.json | grep -Fq '"Entrypoint":["java","-Xmx128m","-Dmessage=hello world","-cp"'

grep -F 'localhost:5000/demo:configured' config.log
grep -F 'Entrypoint java -Xmx128m -Dmessage=hello world -cp' config.log
grep -F 'Entrypoint java -Xmx128m -Dmessage=hello world -cp' build.log
grep -F 'Container entrypoint set to [java, -Xmx128m, -Dmessage=hello world, -cp,' build.log
