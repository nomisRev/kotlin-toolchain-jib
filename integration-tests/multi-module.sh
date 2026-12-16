#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

sed '/^modules:/a\
  - shared
' project.yaml > modules.yaml
mv modules.yaml project.yaml
mkdir -p shared/src app/resources
echo 'product: jvm/lib' > shared/module.yaml
echo 'fun message() = "sibling"' > shared/src/Shared.kt
echo 'resource' > app/resources/example.txt
echo 'dependencies: [../shared]' >> app/module.yaml
cat > app/src/main.kt <<'KT'
fun main() {
    val resource = checkNotNull(ClassLoader.getSystemResource("example.txt")) { "Missing example.txt" }
    println(message() + "-" + resource.readText().trim())
}
KT

build_image() {
    ./kotlin do buildImage > build.log 2>&1 || { cat build.log; exit 1; }
}

# Rebuild the sibling JAR and image from scratch, including Jib's application cache.
image=build/tasks/_app_buildImage@jib-plugin/jib-image.tar
build_image
mv build first-build
build_image
cmp "first-build/${image#build/}" "$image"

mkdir root
tar -tf "$image" | grep '\.tar\.gz$' > layers
while read -r layer; do
    tar -xOf "$image" "$layer" | tar -xzf - -C root
done < layers

# Relocate only the image root so the host JVM can use both generated argument files.
sed 's|/app/|root/app/|g' root/app/jib-classpath-file > classpath
java -cp @classpath @root/app/jib-main-class-file > actual
echo sibling-resource > expected
diff -u expected actual
