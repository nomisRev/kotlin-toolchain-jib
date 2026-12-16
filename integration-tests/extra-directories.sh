#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./integration-tests/fixture.sh

# Only this isolated scratch build has fixed environment and base-image inputs.
# Enable avoidance here to prove the Toolchain tracks the conventional directory.
awk '
    /^@TaskAction/ { annotation = $0; next }
    annotation {
        if (/^fun buildImage\(/) { print "@TaskAction"; found = 1 }
        else print annotation
        annotation = ""
    }
    { print }
    END { if (!found) exit 1 }
' jib-plugin/src/Jib.kt > Jib.kt
mv Jib.kt jib-plugin/src/Jib.kt

mkdir app/jib
echo keep > app/jib/keep.txt
echo skip > app/jib/skip.txt
cp app/module.yaml defaults.yaml

# Check every layer so a second copy at the default destination also fails.
check_files() {
    ./kotlin do buildImage > build.log 2>&1 || { cat build.log; exit 1; }
    image=build/tasks/_app_buildImage@jib-plugin/jib-image.tar
    tar -tf "$image" > entries
    grep '\.tar\.gz$' entries > layers
    : > paths
    while read -r layer; do
        tar -xOf "$image" "$layer" | tar -tzf - >> paths
    done < layers
    actual=$(sed -nE '/(^|\/)(keep|skip)\.txt$/p' paths | sort)
    if [ "$actual" != "$1" ]; then
        echo "Expected [$1], got [$actual]" >&2
        exit 1
    fi
}

cat >> app/module.yaml <<'YAML'
    extraDirectories:
      paths:
        - from: jib
          into: /srv
          excludes: ["skip.txt"]
      permissions:
        "/srv/*.txt": "600"
        "/srv/keep.txt": "750"
YAML
check_files "srv/keep.txt"
# The exact image path takes precedence over the earlier glob.
while read -r layer; do
    tar -xOf "$image" "$layer" | tar -tvzf -
done < layers | grep -E '^-rwxr-x---.* srv/keep[.]txt$'

cp defaults.yaml app/module.yaml
check_files "keep.txt
skip.txt"

# Changing only the conventional directory must trigger a fresh image.
mv app/jib/skip.txt app/skip.txt
check_files "keep.txt"

# Identical inputs should skip containerization. An edit with the same byte count must invalidate it.
check_files "keep.txt"
if grep -Fq 'Tarball ' build.log; then
    echo "Unchanged image was rebuilt" >&2
    exit 1
fi
echo edit > app/jib/keep.txt
check_files "keep.txt"
while read -r layer; do
    tar -xOf "$image" "$layer" | tar -tzf - > contents
    if grep -Fxq keep.txt contents; then
        tar -xOf "$image" "$layer" | tar -xzOf - keep.txt > actual.txt
    fi
done < layers
cmp app/jib/keep.txt actual.txt

echo '    extraDirectories: { paths: [] }' >> app/module.yaml
check_files ""
