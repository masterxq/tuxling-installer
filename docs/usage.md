# Usage

## Requirements
- JDK 21, `fastboot` (default `/usr/bin/fastboot`, other path with `--fastboot`), Linux for now.
- The tuxling package of the version to install, `tuxling-lisbon-<version>.zip` (installer image, boot image with
  header v2 and the root file system archive, each with its sha256 in the manifest; built by the tuxling image
  build). The installer offers the releases of https://github.com/masterxq/tuxling-image, newest first, downloads
  the chosen one once to `<work>/images` and checks it against the sha256 of the release; a broken download is
  continued. `--tuxling latest` or `--tuxling <version>` does the same on the command line, `--tuxling FILE` takes a
  file of your own. `images` lists releases and downloaded packages, `images --clean` deletes the downloads (in the
  interface: "Clean up"); nothing is deleted by itself. On the command line the three parts can be given singly
  instead (`--installer-image`, `--boot`, `--rootfs`).
- Stock data: either from the phone itself (Android on the other slot with a supported version) or the stock package
  `XT2133-2_LISBON_RETEU_12_S3RLS32.114-25-13_subsidy-DEFAULT_regulatory-DEFAULT_CFC.xml.zip`, which the user gets
  himself (zip file or unpacked folder). The sha256 of the images and files used are checked, not the one of the
  zip file; a package of another region with the same images works as well.
- Optional own firmware images in the firmware folder (default `<work>/firmware`, see below).
- Optional own `.deb` packages in `<work>/debs` (or `--debs`), installed by the update after the first start.
- Phone in the bootloader (Volume down + Power), connected over USB, bootloader unlocked (`unlock-data`, `unlock`).

The working folder `<work>` is `~/tuxling-installer` unless `--work` says otherwise; logs go there as
`log-<time>.txt` and `phone-log-<time>.txt`.

## Files
The chosen files are checked as soon as they are chosen (assistant) or before anything else (command line, also
`check`): path, existence and kind. A tuxling package must hold its manifest and the three parts stored without
compression, the installer image must be an installer image (`lisbon.installer` on its command line), the boot image
a boot image with header v2, the root file system a tar.gz archive. A stock package is recognised by the version in
its `flashfile.xml`: another version than the supported one is named right away ("stock package S3RLS32.114-25-3
found, only S3RLS32.114-25-13 is supported"). Relative paths count from the folder the installer was started in;
the messages show the full path. The checksums of a tuxling package are checked before the first write.

## What lies on the slots
The bootloader of the Moto G60s does not show where Android lives, and `ro.build.fingerprint` only names the Android
started last. The installer therefore recognises the content of `boot_a` and `boot_b` by checksums, without reading
anything out: `fastboot oem partition sha256 boot_<x> 0 4096` narrows the known images, a second checksum over the
length of a candidate confirms it (about 1 s per 32 MiB). Known images: the stock boot images in `res/known-images.txt`
(S3RLS32.114-25-13, S3RLS32.114-25-3, S3RL32.114-25), the installer image and the boot image of the chosen package or
files, and `<work>/known-images.txt` (every boot image the installer has written is added there; more with
`--record-image FILE android|tuxling|installer VERSION`). For Android of the supported version the firmware of its
slot is compared with `res/flash.json` as well (15 checksums); only then can the stock data come from the phone. The
fingerprint is shown for comparison only.

Proposal: the slot with Android stays (with several, the one of the supported version with matching firmware, then
the active one), tuxling goes to the other slot; without Android to the slot with tuxling or an installer image. The
installer says it in one sentence ("Android S3RLS32.114-25-13 is on slot a and stays; tuxling goes to slot b.") and
names the stock data: from the phone, or the stock package is needed (Android of another version, other firmware, no
Android). Unknown content on the target slot is a warning: it cannot be restored from a stock package. Without
`--slot` the command line takes the proposal, but only if it carries no warning; `check` shows it. The assistant
preselects it; another choice shows what it overwrites.

After an interrupted fastboot call the Motorola bootloader can answer the following commands shifted (each command
gets the answer of an earlier one). The checksum answers name partition and range, so the installer notices it before
anything is written and asks for a restart of the bootloader (Volume down + Power, or `fastboot -s <serial>
reboot-bootloader`). Do not cut fastboot output short (`| head`): that interrupts the call and shifts the answers.

## Flow
1. In the bootloader (read only): order of the answers, `getvar all`, model, unlock state, `slot-count`, active slot;
   the content of both slots and the proposal (above).
2. Confirmation: this step writes `boot_<slot>` already. lisbon cannot start an image from memory, so the installer
   image has to go to `boot_<slot>` of the target slot; that content cannot be backed up before (a stock boot image is
   part of the stock package, an unknown one is lost). `boot_<other>` stays untouched. Then the installer image to
   `boot_<slot>`, activate the slot, restart; the installer says what happens and how long it waits. The phone shows
   up again in fastboot with the same serial number, now with `is-userspace: yes` ([interface.md](interface.md),
   section 3). If an installer image runs already, the installer starts here; the target slot is then the running
   one. If that image is not the chosen one, the installer replaces it (restart into the bootloader, write
   `boot_<slot>`, start), unless the running one is newer by its build time.
3. Preparation: stock data for `vendor_boot_<slot>` (from the Android slot of the phone or from the
   package, [components.md](components.md)), check firmware images and own images against `res/flash.json` or
   `bekannt.txt`, images against the partition sizes, settings and the update order, space and battery (at least
   25 %).
4. Backup (`--backup FOLDER`): by default the device-specific partitions, the data of this one phone that no stock
   package holds (calibration, radio, IMEI and security data: every partition without slot suffix the installer image
   lists, except userdata, metadata, super and flashinfo; e.g. proinfo, nvram, nvcfg, nvdata, protect1/2, persist,
   prodpersist, seccfg, efuse, otp, md_udc, hw, utags, utagsBackup, cid, carrier). The firmware of the slots is not
   backed up by default: it is part of the public stock package, and `boot_<slot>` holds the installer image then.
   `--backup-partitions` takes `device`, partition names (firmware and `vendor_boot` mean those of the target slot)
   and `rootfs` (`/mobian` as tar.gz). Everything goes into the folder of the serial number, `FOLDER/<serial>/`, every
   content once as `<partition>-<sha256>.img` (`rootfs-<sha256>.tar.gz`), each file compared with the checksum from
   the phone; with a file of this content there already, the partition is not read. The folder of the run
   (`FOLDER/<serial>/<time>/`) holds only `SHA256SUMS` with references `../<file>` (`sha256sum -c` there checks the
   images). Without `--backup` nothing is read.
5. Write: firmware of the whole slot from one version (see below; copied from the other slot when the stock data
   come from the phone, else from the package), partition table (only with `--android-gib`/`--no-android`, then a
   restart into the installer image), `vendor_boot_<slot>`, root file system as a stream in checked chunks,
   settings with the update order, `boot_<slot>` with the boot image, last `lk_<slot>`.
6. If userdata was shrunk: restart into the bootloader, `erase metadata` and `erase userdata` (Android then starts in
   the factory state). Then restart into tuxling.
7. Update through this PC (below). A failure here is a warning: the phone is installed and keeps the state of the
   image.

`repair` writes only firmware, stock data and the boot image (and lk last); root file system, apps and data stay.

## Update after the first start
The phone updates itself right after the installation, with this PC as the only way out:

- The installer puts an order into the new root file system (`/var/lib/tuxling/installer/update.conf`): port, the
  address of the PC on the USB network, a random token, `apt upgrade` yes or no (`--no-upgrade`), the chosen apps
  (`--apps`) and the own packages with their sha256 (`--debs`).
- After the restart the phone brings up its USB network; the PC gets its address there by DHCP like on any USB
  network device (NetworkManager), the installer changes nothing in the network setup of the PC. The addresses
  follow from the serial number (the same derivation as on the phone).
- The installer waits for that address (`--update-wait`, default 600 s) and then offers on port 48011, bound to that
  address only, an HTTP proxy for the phone: `CONNECT` only to port 443, plain `GET`/`HEAD` only to port 80, nothing
  else. Besides the proxy it answers `/tuxling/hello`, `/tuxling/status` and `/tuxling/debs/<file>`, each only with
  the token of the order.
- On the phone `tuxling-installer-update.service` runs apt through the proxy (update, upgrade, install of apps and own
  packages) and reports its progress, which the installer shows. The order is removed afterwards whatever the
  result; without the installer the phone keeps the state of the image and updates later through apt or Discover.
- The phone does this always, also with `--no-upgrade` and without apps: it fetches the scripts for its tuning from GitHub
  and runs them on files of its Android (`update-camera-tuning`; on the Moto G60s also `update-speech-tuning` for the speech
  in calls). Without them the cameras work with general values, and calls on
  the Moto G60s have no sound. The next update of the package tuxling-lisbon
  or tuxling-enchilada tries again; the same commands with `sudo` on the phone do it at once.

The app list comes from the package repository (`apps.list`), without network from the copy in the jar
(`res/apps.list`): per line package, name, description, models, preselected (`yes`/`no`), separated by tabs. An
optional sixth field names Debian components (`contrib`, `non-free`) that the app needs: the installer shows it at
the app and the phone adds them to its package sources before installing (on the command line `--components`).
The preselected apps are installed unless others are chosen; the command line does the same without `--apps`, and
`--apps none` installs none.

## Firmware of the target slot
The target slot gets every partition with slot suffix that the stock package writes in `flashfile.xml`, except boot:
`md1img`, `scp`, `sspm`, `spmfw`, `tee`, `dtbo`, `gz`, `audio_dsp`, `cam_vpu1`, `cam_vpu2`, `cam_vpu3`, `logo`,
`vbmeta`, `vbmeta_system`, `lk`, all from the version of the stock data (checksums in `res/flash.json`). Never
written: preloader, gpt, super, userdata, metadata, nvdata and anything on the other slot.

`lk_<slot>` (bootloader of the slot) comes last, after `boot_<slot>`. Then the installer reads its checksum back; if
it differs, it writes once more, else it stops. The installer image keeps running then: do not restart, run again.

Own images: a file `<partition>.img` in the firmware folder (`--firmware FOLDER`, default `<work>/firmware`) replaces
the image from the package or the phone. It is allowed only with a known sha256:

- the stock image of this partition in the version of the stock data, or
- a line in `bekannt.txt` in the same folder:
  ```
  # partition sha256 version text
  lk 0123…cdef S3RLS32.114-25-13 own change
  ```
  The version must be the one of the stock data.

Any other `.img` file (unknown checksum, other version, no firmware partition) stops the run before the first write
(exit code 4). Other files in the folder are ignored.

## After a stop
The installer reports the state of the phone in plain words: what is written (per step: installer image, firmware,
partition table, `vendor_boot`, root file system, settings, boot image, lk), what was interrupted, what is not written,
that the Android slot is untouched (and whether the size of userdata changed), and a recommendation. Then three ways:

- Retry (command line: the same command again): continues; written parts are checked or written again, the root
  file system resumes at the next expected chunk. If lk was interrupted: do not restart the phone, retry.
- Back to Android (`back-to-android`): restart into the bootloader if needed, find the Android slot by its checksums
  (or `--slot`), make it active and start it. After a changed partition table `--erase-userdata` (the button asks)
  erases userdata and metadata first, else Android does not start.
- Back to the bootloader (`back-to-bootloader`): restart the installer image into the bootloader; the check starts
  again.

Every fastboot call carries `-s <serial>`. Without `--phone` the installer takes the only phone in
`fastboot devices` and stops if there are several.

## Command line
```sh
J="java -jar out/tuxling-installer.jar"
$J images                                        # releases and the packages in <work>/images
$J check --tuxling latest                        # phone, content of the slots, proposal, files
$J check --json --stock STOCK.zip                 # the same as JSON (slots, proposal, files)
$J install --tuxling latest                      # newest release, proposed slot, stock data from the phone, asks
$J install --tuxling tuxling-lisbon-V.zip        # a package file of your own
$J install --tuxling T.zip --stock PACKAGE.zip --slot b --android-gib 7 --apps weiler,linauto-ui \
   --name tuxling-1234 --pin-file - --backup ~/backup --yes   # PIN from stdin
$J install --installer-image I.img --boot boot.img --rootfs mobian.tar.gz --slot a   # single files
$J install ... --no-upgrade                      # package lists, apps and own packages only
$J install ... --apps none                       # without the preselected apps
$J repair --tuxling T.zip
$J content --json                                # content of both slots (installer image running)
$J backup --backup ~/backup                      # device-specific partitions into ~/backup/<serial>/
$J backup --backup ~/backup --backup-partitions device,tee,rootfs
$J back-to-android [--erase-userdata]            # after a stop
$J back-to-bootloader
$J --record-image boot-DK77-mainline-mobian.img tuxling DK77   # recognise an own state on a slot
$J repair --boot boot.img --stock PACKAGE.zip --firmware ~/own-firmware   # lk.img + bekannt.txt there
$J transfer-test 600                             # 600 MiB in checked chunks, nothing is written
$J log                                           # log of the installer image
```
All switches: `--help`. Every decision of the assistant has a switch; secrets (PIN) only from a file or stdin.
`--json` prints messages and results as JSON lines (`info`, `warning`, `progress`, `status` with what happens now and
what the user waits for, `stopped` with the state report). Exit codes: 0 good, 1 error, 2 usage, 3 no phone, 4 check
failed, 5 not confirmed, 6 the phone reports an error.

PIN: a phone that has keyhold set up keeps its PIN when its data stays. The assistant then says "Your PIN stays as it is."
instead of asking, and `--pin-file` is not used.

## OnePlus 6 (`--model enchilada`)
```sh
$J --model enchilada check                       # abl: unlocked, product, slots with slot-unbootable/-successful/-retry-count
$J --model enchilada unlock                      # the phone asks on its display and erases userdata
$J --model enchilada install --tuxling latest --android-gib 7 --yes   # stock phone
$J --model enchilada install --tuxling latest                         # again, data stay
$J --model enchilada repair --tuxling latest                          # dtbo and boot of the slot of tuxling only
$J --model enchilada backup --tuxling latest --backup ~/backup        # root file system as tar.gz
$J --model enchilada back-to-android --slot a    # the slot of Android, after a stop
$J --model enchilada back-to-android --slot a --erase-userdata --tuxling latest   # table was changed: new, empty storage of Android
```
Instead of `--tuxling` the single files: `--installer-image`, `--boot`, `--rootfs`.

tuxling goes to one slot, the other one is never written. Without `--slot` the installer image reads both slots and
the installer decides: the slot that holds tuxling already, else the one without a complete Android, else the one with
the older Android, else the one that is not active. The newest Android has to stay: an older one loads an update sooner
or later, and Android writes updates to the other slot, over tuxling. `check` and `content` name the slot
(`proposal` with `--json`). Before the first write the installer checks the
model in the installer image (abl: `androidboot.project_codename=enchilada`, `project_name=17819`; `getvar product`
is `sdm845` on the 6T as well). The installer image starts from memory (`fastboot boot`); the
target slot is made active first if it is not, and the bootloader starts again. No stock data.
- What lies on the slots is read in the installer image, before anything is written; abl cannot tell it. The boot
  image decides which system starts: an Android system next to a Linux boot image is a remainder. Android counts as
  complete when its boot image is undamaged (checksum in the header or the verified-boot footer, recomputed) and
  boot, system and vendor are of the same build. When the only complete Android is on the target slot, the run stops before
  the first write; `--replace-android` goes on.
- Stock table (userdata up to the end, abl knows no partition `linux`): `--android-gib N` (or `--no-android`) is
  required. After the new table abl clears userdata, the installer image starts again and
  creates the empty file system of Android (OxygenOS does not start with an erased userdata). `repair` does it as well.
- Default: keep the user data (`/home`, `/root`, SSH host keys, networks, Bluetooth, vigil); `--clean` creates the
  file system anew. Another userdata size with an existing `linux` partition needs `--clean`.
- Before the first write the installer backs up the data of this one phone into `--backup FOLDER` (default
  `<work>/backups`), subfolder `<serial>`: `persist` (sensor and WiFi calibration), `modemst1/2`, `fsg`, `fsc` (radio,
  IMEI) and the small partitions beside them, about 60 MiB. tuxling writes none of them. The old root file system
  follows as `rootfs-<sha256>.tar.gz`; `--no-backup` turns off only that. Every content is kept once; the folder of
  the run holds only `SHA256SUMS` with the references. If the backup fails, nothing is written.
- Firmware is not written; the comparison of a against b is only reported. `--copy-firmware` (from the other slot, only the
  partitions that differ, with a confirmation) exists only when abl reports the target slot as not bootable. It is needed
  only without Linux on that slot: "Start Android" of tuxling and failed starts set the same mark, the installer removes
  it.
- `dtbo_<slot>` is emptied when it holds Android overlays. The update after the first start works as above.

## Graphical assistant
Without arguments. On the first start it shows the risks and goes on only after "I understand". Pages: model, mode
(new installation or repair, the tuxling package, checked when it is chosen), connect the phone (check, what lies on the slots with the progress of the checksums, proposal with
the preselected target slot, stock data: from the phone or the stock package, required right there when the phone
has no supported Android; confirmation before `boot_<slot>` is written; status line while the installer image is
written and started), then in the installer image: content and backup of the device-specific partitions, stock data
(phone or package), partitions, packages (apt upgrade, apps, own packages), settings, summary with the
equivalent command, installation with steps, update progress and log. A stop shows the state report with Retry, Back
to Android and Back to the bootloader. From the start of the installer image on, "Cancel" leads back to the
bootloader. Paths of the last
run are filled in at the next start (`~/.config/tuxling-installer/last-used.properties`, only paths, slot, model and
the confirmation of the risks).

OnePlus 6: there is no page for stock data. The content page shows both slots, the choice of the slot for tuxling with the
recommended one selected, whether to keep the
data of an installed tuxling, and the backup of its root file system. Until the summary nothing is written.

## Maintenance
- `--lp`, `--lp-get PART FILE`, `--ext4-list PART PATH`, `--ext4-get PART PATH TARGET` (with `--stock`): look at
  super and ext4 of the package (own readers, without simg2img/lpunpack/debugfs).
- `--record-checksums res`: record checksums and sizes of a new package in the descriptions
  ([components.md](components.md)).
- `--record-image FILE KIND VERSION`: add a boot image to `<work>/known-images.txt`; a new stock version goes into
  `res/known-images.txt` (kind, version, partition, bytes, sha256, sha256 of the first 4096 bytes).
