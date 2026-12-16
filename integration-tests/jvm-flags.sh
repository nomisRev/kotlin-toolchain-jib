#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

cat >> app/module.yaml <<'YAML'
    to:
      image: localhost:5000/demo:configured
      auth: { username: ci, passwordFromHost: MISSING_PUSH_TOKEN }
    application:
      root: /srv/app
      mainClass: demo.Main
      jvmFlags: ["-Xmx128m", "-Dmessage=hello world"]
    container:
      args: ["--verbose"]
      environment: { MODE: test }
      user: "1000:1000"
      workingDirectory: /srv
      labels: { stage: test }
YAML

# A stale CI variable must not redirect the image or change the launch command.
export JIB_OVERRIDES='{"to":{"image":"localhost:5000/demo:stale"},"application":{"jvmFlags":["-Xmx512m"]}}'
./kotlin do buildImage > build.log 2>&1 || { cat build.log; exit 1; }

image=build/tasks/_app_buildImage@jib-plugin/jib-image.tar
tar -xOf "$image" manifest.json | grep -F '"localhost:5000/demo:configured"'
tar -xOf "$image" config.json > config.json
grep -Fq '"Entrypoint":["java","-Xmx128m","-Dmessage=hello world","-cp","@/srv/app/jib-classpath-file","demo.Main"]' config.json
grep -Fq '"Cmd":["--verbose"]' config.json
grep -Fq '"MODE=test"' config.json
grep -Fq '"User":"1000:1000"' config.json
grep -Fq '"WorkingDir":"/srv"' config.json
grep -Fq '"stage":"test"' config.json

if grep -F "Entrypoint java " build.log; then
    echo "Duplicate entrypoint log from the plugin" >&2
    exit 1
fi
grep -F 'Container entrypoint set to [java, -Xmx128m, -Dmessage=hello world, -cp,' build.log
