#!/bin/sh
# Builds out/tuxling-installer.jar with javac/jar of JDK 21, no downloads, no third-party libraries. The jar carries
# no stock files and no generator results (those come from the stock package, the phone and the calibration
# archive at run time).
#   ./build.sh          build
#   ./build.sh check    build and run the checks that need nothing but this repository (formats, slot proposal,
#                       update proxy); the continuous integration runs these on every commit
#   ./build.sh pruefen  build and run the checks in tests/ (tests/pruefen.sh)
#   ./build.sh release  build and pack out/tuxling-installer-<version>-linux.tar.gz (jar, start script, README,
#                       LICENSE) and out/SHA256SUMS; only from a checkout without uncommitted changes
# Version: from the tag v<x.y.z> (git describe), else 0+<commits>.<commit>. File times in the jar and in the archive
# are the commit time: the same commit gives the same files.
set -eu
cd "$(dirname "$0")"
B=build
if [ "${1:-}" = release ] && [ -n "$(git status --porcelain 2>/dev/null)" ]; then
	echo "build.sh release: the checkout has uncommitted changes" >&2
	exit 1
fi
rm -rf "$B/cls" "$B/jar" "$B/check"
mkdir -p "$B/cls" "$B/jar" out
javac -encoding UTF-8 -Xlint:all -Werror --release 21 -d "$B/cls" src/tuxling/installer/*.java
cp -r res/. "$B/jar/"
v=$(git describe --tags --match 'v[0-9]*' --dirty 2>/dev/null) && v=${v#v} \
	|| v="0+$(git rev-list --count HEAD 2>/dev/null || echo 0).$(git describe --always --dirty 2>/dev/null || echo unknown)"
echo "$v" > "$B/jar/version.txt"
t=$(git log -1 --format=%cI 2>/dev/null || date -u +%Y-%m-%dT%H:%M:%SZ)
jar --create --date="$(date -u -d "$t" +%Y-%m-%dT%H:%M:%SZ)" --file out/tuxling-installer.jar \
	--main-class tuxling.installer.Main -C "$B/cls" . -C "$B/jar" .
echo "out/tuxling-installer.jar ($v)"
case "${1:-}" in
check)
	javac -encoding UTF-8 -Xlint:all -Werror -cp "$B/cls" -d "$B/check" test/tuxling/installer/pruef/*.java
	exec java -cp "$B/cls:$B/check" tuxling.installer.pruef.Pruefungen ;;
pruefen)
	exec tests/pruefen.sh ;;
release)
	n=tuxling-installer-$v-linux
	rm -rf "$B/release" "out/$n.tar.gz"
	mkdir -p "$B/release/$n"
	cp out/tuxling-installer.jar README.md LICENSE "$B/release/$n/"
	install -m 755 tuxling-installer "$B/release/$n/"
	tar -C "$B/release" --sort=name --owner=0 --group=0 --numeric-owner --mtime="$t" -cf - "$n" | gzip -9n > "out/$n.tar.gz"
	(cd out && sha256sum "$n.tar.gz" > SHA256SUMS)
	cat out/SHA256SUMS ;;
esac
