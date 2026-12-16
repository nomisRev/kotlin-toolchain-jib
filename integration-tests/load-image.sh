#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

# Capture the image Jib streams to the configured client without a Docker daemon.
cat > client <<'CLIENT'
#!/bin/sh
set -eu
case "${1:-}" in
    info) echo '{"OSType":"linux","Architecture":"amd64"}' ;;
    load) cat > "$CAPTURE" ;;
    *) exit 1 ;;
esac
CLIENT
chmod +x client
cat >> app/module.yaml <<YAML
    to:
      image: localhost:5000/demo:local
    dockerClient:
      executable: "$PWD/client"
      environment: { CAPTURE: "$PWD/loaded.tar" }
YAML

./kotlin do loadImage > load.log 2>&1 || { cat load.log; exit 1; }
tar -xOf loaded.tar manifest.json | grep -Fq '"localhost:5000/demo:local"'
grep -F 'Next ' load.log | grep -F "$PWD/client run --rm localhost:5000/demo:local" || { cat load.log; exit 1; }
