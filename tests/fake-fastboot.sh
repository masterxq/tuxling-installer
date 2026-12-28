#!/bin/sh
# Fake fastboot for tests. The phone is in one of three states (file $FAKE_FB_ZUSTAND):
#   lk     bootloader: getvar from $FAKE_FB_VARS (lines "name: value" or "name:value"), flash/erase/set-active/reboot only logged
#          ("FLASH <partition> <sha256> <bytes>", "ERASE <partition>", "AKTIV <slot>"), reboot -> image;
#          boot <image> ("BOOT <sha256>") -> image, after $FAKE_FB_BOOT_HOOK (if set) ran;
#          oem partition sha256 <p> <offset> <bytes> over the file $FAKE_FB_PARTS/<p> (if set) like the Motorola lk
#   off    not connected: "devices" lists nothing
#   image  installer image: every command goes to the real fastboot program at tcp:127.0.0.1:$FAKE_FB_PORT (the
#          fastboot service of the installer image running on the PC); reboot-bootloader -> lk;
#          one get_staged fails like a broken USB transfer per line of the file $FAKE_FB_BREAK (if set)
# Every call is logged to $FAKE_FB_LOG; device commands without -s <serial> are refused.
echo "$*" >> "$FAKE_FB_LOG"
if [ "$1" = devices ]; then
	[ "$(cat "$FAKE_FB_ZUSTAND")" != off ] || exit 0
	printf '%s\t Motorola Fastboot Interface\n' "$FAKE_FB_SERIAL"
	exit 0
fi
if [ "$1" != "-s" ] || [ "$2" != "$FAKE_FB_SERIAL" ]; then
	echo "OHNE-S $*" >> "$FAKE_FB_LOG"
	echo "fake-fastboot: call without -s $FAKE_FB_SERIAL" >&2
	exit 99
fi
shift 2
if [ "$(cat "$FAKE_FB_ZUSTAND")" = image ]; then
	if [ "$1" = reboot-bootloader ]; then
		fastboot -s "tcp:127.0.0.1:$FAKE_FB_PORT" reboot-bootloader; rc=$?
		echo lk > "$FAKE_FB_ZUSTAND"
		exit $rc
	fi
	if [ "$1" = get_staged ] && [ -s "${FAKE_FB_BREAK:-}" ]; then
		sed -i 1d "$FAKE_FB_BREAK"
		echo "Uploading '$2'                              FAILED (Status read failed (Protocol error))" >&2
		echo "fastboot: error: Command failed" >&2
		exit 1
	fi
	exec fastboot -s "tcp:127.0.0.1:$FAKE_FB_PORT" "$@"
fi
case "$1" in
	getvar)
		if [ "$2" = all ]; then
			sed 's/^/(bootloader) /' "$FAKE_FB_VARS" >&2
			echo "all: listed above" >&2
		else
			# "name: value" or "name:value" (abl of the OnePlus 6); fastboot prints "name: value"
			v=$(grep -F "$2:" "$FAKE_FB_VARS" | grep -m1 "^$2:")
			if [ -n "$v" ]; then
				v=${v#"$2:"}
				echo "$2: ${v# }" >&2
			else
				echo "getvar:$2 FAILED (remote: 'unknown variable')" >&2
				exit 1
			fi
		fi
		echo "Finished. Total time: 0.001s" >&2 ;;
	flash)
		echo "FLASH $2 $(sha256sum < "$3" | cut -c1-64) $(stat -c %s "$3")" >> "$FAKE_FB_LOG"
		echo "Writing '$2'  OKAY [  0.010s]" >&2 ;;
	erase)
		echo "ERASE $2" >> "$FAKE_FB_LOG"
		echo "Erasing '$2'  OKAY [  0.010s]" >&2 ;;
	--set-active=*)
		s=${1#--set-active=}
		echo "AKTIV $s" >> "$FAKE_FB_LOG"
		sed -i -E "s/^(current-slot: ?).*/\1$s/" "$FAKE_FB_VARS" ;;
	reboot-bootloader) ;;
	reboot)
		echo image > "$FAKE_FB_ZUSTAND" ;;
	boot)
		echo "BOOT $(sha256sum < "$2" | cut -c1-64)" >> "$FAKE_FB_LOG"
		[ -z "${FAKE_FB_BOOT_HOOK:-}" ] || "$FAKE_FB_BOOT_HOOK" || exit 1
		echo "Booting  OKAY [  0.010s]" >&2
		# abl that says OKAY and then cannot start the image
		[ ! -e "${FAKE_FB_BREAK:-/nonexistent}.boot" ] || exit 0
		echo image > "$FAKE_FB_ZUSTAND" ;;
	oem)
		if [ "$2" = partition ] && [ "$3" = sha256 ] && [ -n "${FAKE_FB_PARTS:-}" ]; then
			# Motorola lk: range line, then the checksum in two lines; $FAKE_FB_VERSATZ: answer to an earlier range
			[ -e "$FAKE_FB_PARTS/$4" ] || { echo "FAILED (remote: 'partition not found')" >&2; exit 1; }
			h=$(tail -c +$(($5 + 1)) "$FAKE_FB_PARTS/$4" | head -c "$6" | sha256sum | cut -c1-64)
			n=$6
			[ -z "${FAKE_FB_VERSATZ:-}" ] || n=$(($6 + 4096))
			printf '(bootloader) %s: offset=0x%x, size=0x%x\n(bootloader) sha256sum: \n(bootloader) %s\n(bootloader) %s\n' \
				"$4" "$5" "$n" "$(echo "$h" | cut -c1-60)" "$(echo "$h" | cut -c61-64)" >&2
		elif [ "$2" = get_unlock_data ]; then
			printf '(bootloader) Unlock data:\n(bootloader) 3A85420784593916#5A59\n(bootloader) 3232434A43\n' >&2
		else
			echo "FAILED (remote: 'unknown command')" >&2; exit 1
		fi ;;
	*)
		echo "fake-fastboot: unbekannt $*" >&2
		exit 1 ;;
esac
exit 0
