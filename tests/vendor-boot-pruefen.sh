#!/bin/sh
# Checks a vendor_boot.img (content of vendor_boot_<slot>) against docs/interface.md section 1 with system tools (head, sha256sum, tar):
# header lines and order, payload length and sha256, tar readable, manifest complete and correct.
#   tests/vendor-boot-pruefen.sh vendor_boot.img [folder to unpack into]
set -eu
img=$1
d=${2:-$(mktemp -d)}
mkdir -p "$d"
head -c 4096 "$img" | tr -d '\000' > "$d/kopf"
erwartet="LISBON-STOCK 1 format stock installer kompression nutzlast_bytes nutzlast_sha256 komponenten"
ist=$(sed -e '1!s/=.*//' "$d/kopf" | tr '\n' ' ' | sed 's/ $//')
[ "$ist" = "$erwartet" ] || { echo "wrong header: $ist" >&2; exit 1; }
[ "$(sed -n 's/^format=//p' "$d/kopf")" = 1 ] || { echo "format != 1" >&2; exit 1; }
[ "$(sed -n 's/^kompression=//p' "$d/kopf")" = none ] || { echo "kompression != none" >&2; exit 1; }
n=$(sed -n 's/^nutzlast_bytes=//p' "$d/kopf")
s=$(sed -n 's/^nutzlast_sha256=//p' "$d/kopf")
[ $((n + 4096)) -le $(stat -c %s "$img") ] || { echo "payload longer than the image" >&2; exit 1; }
[ $((n + 4096)) -le 67108864 ] || { echo "payload does not fit into 64 MiB" >&2; exit 1; }
tail -c +4097 "$img" | head -c "$n" > "$d/nutzlast.tar"
echo "$s  $d/nutzlast.tar" | sha256sum -c --quiet
rm -rf "$d/baum"
mkdir "$d/baum"
tar -xf "$d/nutzlast.tar" -C "$d/baum"
cd "$d/baum"
head -6 stock.manifest > "$d/man-kopf"
grep -v -e '^nutzlast_' "$d/kopf" | cmp -s - "$d/man-kopf" || { echo "header lines in the manifest differ" >&2; exit 1; }
tail -n +7 stock.manifest | sha256sum -c --quiet
dateien=$(find . -type f ! -name stock.manifest | wc -l)
eintraege=$(tail -n +7 stock.manifest | wc -l)
[ "$dateien" = "$eintraege" ] || { echo "manifest: $eintraege entries, $dateien files" >&2; exit 1; }
[ "$(tar -tf "$d/nutzlast.tar" | head -1)" = stock.manifest ] || { echo "stock.manifest not first" >&2; exit 1; }
echo "vendor_boot good: $(sed -n 's/^stock=//p' "$d/kopf"), $dateien files, payload $n bytes, components $(sed -n 's/^komponenten=//p' "$d/kopf")"
