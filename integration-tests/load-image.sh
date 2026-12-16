#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

# Capture the image Jib streams to the configured client without a Docker daemon.
cat > client <<'CLIENT'
#!/bin/sh
set -eu
case "${1:-}" in
    info) cat "$CAPTURE.info" ;;
    load) cat > "$CAPTURE" ;;
    *) exit 1 ;;
esac
CLIENT
chmod +x client
cat >> app/module.yaml <<YAML
      platforms:
        - { os: linux, architecture: arm64 }
        - { os: linux, architecture: amd64 }
    to:
      image: localhost:5000/demo:local
    dockerClient:
      executable: "$PWD/client"
      environment: { CAPTURE: "$PWD/loaded.tar" }
YAML

check_load() {
    printf '{"OSType":"linux","Architecture":"%s"}\n' "$1" > loaded.tar.info
    ./kotlin do loadImage > load.log 2>&1 || { cat load.log; exit 1; }
    tar -xOf loaded.tar manifest.json | grep -Fq '"localhost:5000/demo:local"'
    tar -xOf loaded.tar config.json | grep -Fq "\"architecture\":\"$2\""
    grep -F 'Detected multi-platform configuration' load.log
}

# Prefer the engine's architecture, falling back to the first image when neither matches.
check_load amd64 amd64
check_load s390x arm64
grep -F 'Next ' load.log | grep -F "$PWD/client run --rm localhost:5000/demo:local" || { cat load.log; exit 1; }
