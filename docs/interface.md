# Interface between the installer and the phone

Holds for the installer (this repository) and the phone side of tuxling (installer image, initramfs, root file
system). A change needs both sides.

## 0. Slot (Moto G60s)
Linux lives on one of the two slots (`<s>` = a or b), the Android that is to stay on the other one. The installer
writes everything to `<partition>_<s>` and activates slot `<s>`. The phone knows its slot from
`androidboot.slot_suffix=_<s>`, which the bootloader adds to the command line at every start; without it the phone
uses neither `vendor_boot_<s>` nor super (no fallback to a fixed slot).

## 1. Stock data in `vendor_boot_<s>`
The bootloader does not use `vendor_boot_<s>` (64 MiB) for boot images with header v2. The installer writes the data
from the stock package there ([components.md](components.md)). The partition holds data only, never instructions
where something goes or what is started; that is up to the phone side.

Layout, format 1:

| Range | Content |
|---|---|
| bytes 0 to 4095 | header: ASCII lines `key=value`, separated by `\n`, the rest filled with `\0` |
| from byte 4096 | payload: tar (POSIX ustar, pax where needed), uncompressed or xz |
| after it | not written or zeros |

The first header line is exactly `LISBON-STOCK 1`, then in this order:

```
LISBON-STOCK 1
format=1
stock=S3RLS32.114-25-13
installer=<version of the installer>
kompression=none|xz
nutzlast_bytes=<length of the payload in bytes>
nutzlast_sha256=<sha256 of the payload, lower case hex>
komponenten=<ids separated by commas>
```

The phone side ignores unknown keys. If the first line, `format` or the checksum is wrong, the partition counts as
empty.

## 2. On the phone: `/run/lisbon-stock/`
The initramfs checks the partition and unpacks the payload to `/run/lisbon-stock/` (tmpfs, read-only for non-root,
kept after the switch to the root file system). Paths in the payload are relative to this folder:

| Path | Component | Content |
|---|---|---|
| `stock.manifest` | (always) | the header lines, then one line `sha256  path` per file of the payload except itself |
| `firmware/<path>` | `firmware-funk`, `firmware-ton`, `firmware-touch` | files for `request_firmware()`, `<path>` as under `/lib/firmware` |
| `kamera/mtkisp50/<sensor>.yaml` | `kamera-tunings` | tunings for libcamera (IPA mtkisp50) |
| `kamera/exemplar.json` | `kamera-tunings` | fixed inputs of the per-unit camera calibration on the phone |
| `sprache/parameter.bin` | `sprachparameter` | speech parameters for the speech DSP |
| `sensoren/mot_sensor_settings.json` | `sensor-einstellungen` | thresholds of the motion gestures, passed to the sensor hub |
| `gnss/` | `gnss-laufzeit` | root tree of the positioning (bionic, vendor library, configuration) |
| `fingerabdruck/` | `fingerabdruck-laufzeit` | root tree of the fingerprint runtime (bionic, TEE client, trusted apps) |
| `fingerabdruck/keymaster/` | `keymaster-laufzeit` | Keymaster HAL with its libraries, and the vbmeta images with the versions it tells the TEE |

The kernel finds firmware through `firmware_class.path=/run/lisbon-stock/firmware` on the command line. If a
component is missing, the part that needs it runs without it (general values or off); nothing else is affected.

Data of the device (nvdata, nvcfg, nvram, protect, camera EEPROM/OTP) does not belong here; the phone reads it itself
at run time.

## 3. Installer image (Moto G60s)
From the bootloader the installer flashes the installer image (a boot image of its own from the tuxling image build)
to `boot_<s>`, activates slot `<s>` (`fastboot --set-active=<s>` if it is not active yet) and restarts. The installer
image shows up over USB as a fastboot device with 22b8:2e80 and the serial number of the phone; `getvar is-userspace`
is `yes` (bootloader: `no`). On the PC everything goes through the fastboot program, without an IP network. Every
call carries `-s <serial>`.

| Command | Effect |
|---|---|
| `getvar all`, `current-slot`, `slot-count`, `partition-size:<p>`, `battery-soc`, `battery-voltage`, `installer-version`, `max-download-size` (256 MiB) | as from the bootloader |
| `flash boot_<s>` | a boot image (`ANDROID!`), own slot only |
| `flash <fw>_<s>` (md1img, scp, sspm, spmfw, tee, dtbo, gz, audio_dsp, cam_vpu1-3, logo, vbmeta, vbmeta_system, lk) | own slot only, raw images only (no sparse), read back after the write |
| `flash vendor_boot_<s>` | stock data after section 1, header checked before and after the write |
| `oem inhalt` | `key=value`: `slot`, `installer`, `vendor_boot_<x>.stock`/`.components` (or `missing`, `empty`), `size.<p>_<x>`, `size.<p>` of every partition without slot suffix, `gpt.*`, `rootfs.location` (`behind-userdata`, `none`, ...), `rootfs.version` (`empty`, `no-filesystem`), `rootfs.kernel`, `rootfs.bytes`, `rootfs.used`, `rootfs.keyhold` (`yes`: the PIN of the user is kept by keyhold and survives an installation that keeps the data), `battery.percent`, `battery.mv` |
| `oem lesen <p> <offset> <bytes>` + `get_staged` | read a range (not userdata, metadata; at most 256 MiB per call; also names with upper case letters such as `utagsBackup`) |
| `oem pruefsumme <p> <offset> <bytes>` | `sha256=` of a range |
| `oem kopieren <fw> <bytes> <sha256>` | firmware from the other slot to the own one, with checksum |
| `oem gpt-userdata <bytes>` | end of userdata in both GPT copies; the new table holds after a `reboot` |
| `stage` + `oem einstellungen` | `key=value`: `name`, `pin`, `ssh_schluessel` (repeatable), `update.<key>` (update order, [usage.md](usage.md)); the file is deleted afterwards |
| `oem protokoll` + `get_staged` | log of the start of the installer image |
| `reboot`, `reboot-bootloader` | restart |

`erase` and `set_active` are refused in the installer image, as is every write to the other slot. A write lifts the
write protection of the one partition only and sets it again afterwards.

Streams for data larger than `max-download-size` (root file system, backup):

```
oem strom-start <kind> <bytes> <sha256>     answer INFO naechstes=<i> empfangen=<bytes>
stage <chunk i>; oem strom-stueck <i> <bytes> <sha256>
oem strom-ende                              waits for the target
oem strom-stand | strom-abbrechen
oem lesestrom-start rootfs; oem lesestrom <i> <max> + get_staged   INFO bytes=<n> sha256=<x> ende=0|1
```

The phone checks each chunk for length and sha256 before it passes it on; the installer sends a refused chunk again.
After a broken connection `strom-start` with the same length and checksum names the next expected chunk. `<kind>`:
`rootfs` (tar.gz into the root file system area of slot `<s>`, created when needed) or `test` (counts only).

Errors come as `FAILED (remote: '<text>')`. After an error the installer image keeps running; the installer can start
again.

Order of an installation: firmware except lk, partition table (with a restart into the installer image),
`vendor_boot_<s>`, root file system, settings, `boot_<s>` with the normal boot image, `lk_<s>` (then `oem pruefsumme
lk_<s>` by the PC); after a change of the partition table `erase metadata` and `erase userdata` in the bootloader.

`getvar installer-version` is `<name> <git describe> kernel=<release> built=<commit time, UTC>`, the same line as
`etc/lisbon-installer-version` in the ramdisk of the image file. A running installer image that is not the chosen one
(checksum of `boot_<s>` over the length of the chosen file) is replaced unless its build time is later.

## 4. Check of the connected phone (Moto G60s)
In the bootloader the installer asks only (read only):

- `oem partition sha256 boot_a 0 <n>` with a random length first: the answer must name exactly that range
  (`boot_a: offset=0x0, size=0x<n>`, then `sha256sum:` and the value over two lines). Otherwise the bootloader
  answers shifted after an interrupted call; the installer stops before anything else and asks for a restart of the
  bootloader. A bootloader without the command gives no recognition (target slot by hand),
- `getvar all`: `product` is `lisbon`, the bootloader is unlocked (`securestate` = `flashing_unlocked`, else
  `unlocked` = yes), `slot-count` is 2, the active slot, `ro.build.fingerprint` (Android started last, for comparison),
- `oem partition sha256 boot_<x> 0 4096` and over the length of every known image with that head
  ([usage.md](usage.md), "What lies on the slots"); for Android of a supported version
  `oem partition sha256 <fw>_<x> 0 <bytes>` of the 15 firmware partitions (bytes and sha256 from `res/flash.json`).
  Every answer must name the range asked for.

The target slot is the proposal or the choice of the user (`--slot`).

In the installer image it then checks sizes, space behind userdata, battery (at least 25 %) and, for stock data from
the phone, the checksums of the firmware of the other slot. If something differs, it stops before the first write
(exit code 4).

## 5. OnePlus 6
The bootloader (abl) starts the installer image of the OnePlus 6 from memory (`fastboot boot`); it is never flashed.
USB 18d1:d00d, serial number of the phone, same streams and `oem inhalt`/`lesen`/`pruefsumme`/`einstellungen`/
`protokoll` as above, plus `oem firmware` (comparison of slot a against b) and `oem firmware-kopieren <name>`.
tuxling lives in the partition `linux` behind userdata and starts from one slot; the other slot is never written. No stock data.

## 6. tuxling package
One zip file per version, `tuxling-<model>-<version>.zip`, built by `build/image.sh` of the repository tuxling-image.
Entries stored without compression (zip64 allowed), any order:

| Entry | Content |
|---|---|
| `tuxling-package.json` | manifest, below |
| `installer.img` | installer image (section 3) |
| `boot.img` | boot image for `boot_<s>` (header v2, on the OnePlus 6 v0) |
| `rootfs.tar.gz` | root file system archive for the stream `rootfs` |

```json
{"format": 1, "device": "lisbon", "version": "DK77",
 "parts": {"installer_image": {"file": "installer.img", "bytes": 14614528, "sha256": "...", "version": "<version line>"},
           "boot_image": {"file": "boot.img", "bytes": 15665152, "sha256": "...", "version": "DK77"},
           "rootfs": {"file": "rootfs.tar.gz", "bytes": 1476893313, "sha256": "...", "version": "DK77"}}}
```

The installer uses the parts in place (ranges of the zip file); installer image and boot image are checked against
`sha256` when they are unpacked into `<work>/package/`, the root file system before the first write of the
installation. Unknown keys are ignored; `format` other than 1 is refused.
