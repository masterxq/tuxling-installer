# Stock data and components (Moto G60s)

Linux on the Moto G60s needs some files of the stock Android: firmware for radio, audio and touch, runtime trees for
positioning and the fingerprint sensor, settings of the sensor hub. They cannot be shipped with tuxling. The installer
takes them from the stock package or from the Android on the other slot of the phone, checks every file against its
sha256 and writes them to `vendor_boot_<slot>` ([interface.md](interface.md), section 1). Camera tunings and speech
parameters come from the calibration archive (see below). Data of the single phone (calibration, IMEI, camera EEPROM)
is not part of the stock data; the phone reads it itself.

The payload is an uncompressed tar: `stock.manifest` first, then the files sorted by path; owner root, time stamp 0,
mode 644 or 755. The same inputs give a byte-identical image, from the zip file as from the unpacked folder.

## Components (S3RLS32.114-25-13)

| Component | Source | Target under `/run/lisbon-stock/` |
|---|---|---|
| `firmware-funk` | vendor `/firmware/soc1_0_{patch_mcu,ram_mcu,ram_wifi,ram_bt}_2a_1_hdr.bin`, `WIFI_RAM_CODE_soc1_0_2a_1.bin` | `firmware/` |
| `firmware-ton` | vendor `/firmware/awinic/aw882xx_spk_reg.bin` | `firmware/aw882xx_spk_reg.bin` |
| `firmware-touch` | vendor `/firmware/ILITEK_FW`, `ILITEK_FW_120hz` | `firmware/ilitek/` |
| `kamera-tunings` | calibration archive | `kamera/mtkisp50/{ov64b40,ov16a1q,s5k5e9,s5k4h7}.yaml`, `kamera/exemplar.json` |
| `sprachparameter` | calibration archive | `sprache/parameter.bin` |
| `sensor-einstellungen` | vendor `/etc/motorola/sensors/mot_sensor_settings.json` | `sensoren/mot_sensor_settings.json` |
| `gnss-laufzeit` | ramdisk of `boot.img`: `system/bin/linker64`, `system/lib64/{ld-android,libc,libm,libdl,libc++}.so`; vendor `/lib64/libmnl.so`, `/etc/MNL_Config.xml` | `gnss/system/...`, `gnss/vendor/...` |
| `keymaster-laufzeit` | vendor: Keymaster HAL and 13 libraries; ramdisk of `boot.img`: `system/lib64/{libcrypto,libhardware}.so`; `vbmeta.img`, `vbmeta_system.img` | `fingerabdruck/keymaster/{bin/hw,lib64}/`, `fingerabdruck/keymaster/*.img` |
| `fingerabdruck-laufzeit` | ramdisk of `boot.img` (bionic and base libraries), system `/system/lib64/libgatekeeper.so`, vendor: TEE daemon and client libraries, fingerprint HAL and its libraries, `/app/mcRegistry/*` (trusted apps and drivers), sensor detection `fpc_ident` | `fingerabdruck/system/...`, `fingerabdruck/vendor/...` |

PIN and keys in the security chip (keyhold) need `keymaster-laufzeit` and run in the root of `fingerabdruck-laufzeit`. A phone
that was installed without it takes the same files from its own Android; the list of the phone side is
`devices/lisbon/fingerabdruck/files/usr/lib/lisbon/keymaster.files` in tuxling-base.

The exact file list with checksums is in `res/komponenten/<id>.json`.

- The bionic parts come from the ramdisk of the stock `boot.img` (recovery ramdisk, gzip cpio); the copies in
  `system_a` are other builds.
- The trusted apps under `mcRegistry` belong to the TEE: they fit `tee_<slot>` of the same version, which the
  installer writes along.
- Not in the stock data (the phone side brings them): own programs and scripts of the runtime trees, empty
  directories of the root trees, the per-unit camera calibration.

## Calibration archive
Camera tunings and speech parameters are not plain files of the stock package; they are computed from it by tools
outside this repository. The result is a flat `tar.gz` (default `<work>/calibrations.tar.gz`, switch
`--calibrations`) with the files `ov64b40.yaml`, `ov16a1q.yaml`, `s5k5e9.yaml`, `s5k4h7.yaml`, `exemplar.json` and
`parameter.bin`. The installer checks each file against the sha256 in the component description. Without the archive
the installation goes on with a warning; camera and speech processing then run with general values.

## Description of a component
One `res/komponenten/<id>.json` per component, built into the jar:

```json
{
  "id": "firmware-touch",
  "titel": "Touch firmware of the ILITEK TDDI (60 and 120 Hz)",
  "standard": true,
  "dateien": [
    {"quelle": "ext4:vendor_a:/firmware/ILITEK_FW", "ziel": "firmware/ilitek/ILITEK_FW",
     "sha256": {"S3RLS32.114-25-13": "e810d541..."}}
  ]
}
```

- `quelle` (source): `ext4:<logical partition>:<path>` (file in super; the last part of the path may be a pattern
  with `*`/`?`, then `ziel` ends with `/` and `sha256` names every file per version, the set must match exactly),
  `ramdisk:<image>:<path>` (ramdisk of a boot image in the package), `abbild:<file>` (whole image),
  `kalibrierung:<name>` (file of the calibration archive). Whole files only, unchanged.
- `ziel` (target): path in the payload tree. `modus`: octal, default 644.
- `titel`: title shown by the installer. `standard`: included without a choice.
- `res/komponenten/liste.txt` names the components and their order.

A new component is a new description and a line in `liste.txt`; a further file is an entry in `dateien`.

With `--stock phone` the installer reads super, `vendor_boot` and `boot` of the Android slot through the installer
image and checks every file against the same sha256.

## Version
Supported is S3RLS32.114-25-13. The version of a package is the one whose checksums all match: first the one named in
`flashfile.xml`, then every other known one. For a new package: complete the descriptions where paths changed, run
`java -jar out/tuxling-installer.jar --stock NEW --record-checksums res`, review the differences (`git diff res/`),
build again. The calibration archive stays valid only if the stock files it was computed from are unchanged.
