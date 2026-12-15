# Sourced from the repository root. Runs the test inside a disposable project.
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
YAML
