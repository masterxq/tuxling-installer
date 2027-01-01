# tuxling-installer

Installs tuxling (Linux with Plasma Mobile, based on Mobian) on the Motorola Moto G60s ("lisbon") and the OnePlus 6
("enchilada"). Runs on a Linux PC.

On the Moto G60s, Linux goes onto the slot without the Android that is to stay (a or b). The installer starts an
installer image of its own on that slot and talks to it through fastboot over USB: it writes the firmware of the
slot, the stock data Linux needs to `vendor_boot_<slot>` (from the Android of the phone or from the official stock
package), the root file system in checked chunks and the settings, and last the boot image. After the first start
the phone updates itself through this PC (apt through a proxy of the installer on the USB network of the phone; the
network setup of the PC is not changed). Data of the device (calibration, IMEI, camera EEPROM) stays where it is; the
phone reads it itself.

On the OnePlus 6 the newest Android stays and tuxling gets the other slot. The installer image starts from memory, no
firmware is written and no stock package is needed: tuxling takes the firmware from the Android on the phone at its
first start. Without a phone in fastboot mode the assistant says how to get there.

**tuxling on the OnePlus 6 is a preview**, for people who want to try it: the installation, the start and the way back to
Android are meant to work, everything else is still being worked on, with calls, cameras and standby time first. It
gets better with the normal updates of the phone.

## Download and start
Debian and Ubuntu: `sudo apt install ./tuxling-installer_<version>_all.deb` from the
[releases](https://github.com/masterxq/tuxling-installer/releases), then start `tuxling-installer` (graphical
assistant) or `tuxling-installer --help` (command line). Other distributions: unpack
`tuxling-installer-<version>-linux.tar.gz` (the program, not the source) and run `./tuxling-installer`; it needs
Java 21 or newer, `fastboot` and udev rules that give the user access to fastboot devices.

The installer also needs the phone side of a tuxling release: the tuxling package
`tuxling-<model>-<version>.zip` (installer image, boot image and root file system archive with their checksums). It offers the releases of
https://github.com/masterxq/tuxling-image, downloads the chosen one once to `~/tuxling-installer/images` and checks
it against the sha256 of the release; a package file of your own works as well. On the Moto G60s it needs the stock
data too, either from the Android on the phone or from the
stock package `XT2133-2_LISBON_RETEU_12_S3RLS32.114-25-13_subsidy-DEFAULT_regulatory-DEFAULT_CFC.xml.zip`, which you
get yourself; the installer does not download it and only checks the files it uses. Details: [docs/usage.md](docs/usage.md).

## Build
```sh
./build.sh                    # out/tuxling-installer.jar (JDK 21, no libraries, no downloads)
./build.sh release            # release files in out/: Debian package, tar.gz, jar, SHA256SUMS
./tuxling-installer --help    # start from the checkout
./build.sh check              # checks that need only this repository (formats, slot proposal, update proxy)
tests/pruefen.sh              # checks on the PC (formats, proxy, runs against a simulated bootloader)
tests/enchilada-pruefen.sh    # the same for the OnePlus 6
```
The checks in `tests/` need a checkout of the tuxling image repository (`TUXLING`), for the Moto G60s also the stock
package (`LISBON_STOCK`).

Every commit is built and checked with `./build.sh check` by the workflow [ci](.github/workflows/ci.yml). A release is
made by the workflow [release](.github/workflows/release.yml) when main gets a commit and the version named in the
file `version` has no release yet: it builds the release archive of that commit and publishes it as `v<version>`.

- Usage and flow: [docs/usage.md](docs/usage.md)
- Stock data and components: [docs/components.md](docs/components.md)
- Interface with the phone: [docs/interface.md](docs/interface.md)

## Risk
The installer replaces software of the phone. It needs an unlocked bootloader, and unlocking erases the data of
Android. On the Moto G60s it also writes the firmware partitions of the target slot (modem, TEE, bootloader of the
slot and others, all from the same stock version), and it can change the size of userdata, which erases Android's
data. A failed or interrupted installation can leave the phone unusable until it is repaired. The installer checks
every image before it writes and every chunk after it, never writes the other slot and stops before the first write
if a check fails, but it comes without any warranty: you use it at your own risk. The graphical assistant asks for a
confirmation of this on its first start ("I understand").

Turn off system updates in the Android that stays: an Android update writes to the other slot, which is the Linux slot.

## Way back to Android
- Moto G60s: the other slot keeps its Android. `tuxling-installer back-to-android` (or the button of the same name
  after a stop) finds it by its checksums, makes its slot active and starts it; by hand: in the bootloader (Volume
  down + Power) `fastboot -s <serial> --set-active=<other slot>`, then `fastboot -s <serial> reboot`. If the installer
  changed the size of userdata, Android starts in the factory state.
- OnePlus 6: the slot without tuxling keeps Android; "Start Android" in the app overview of tuxling, or in the bootloader
  `fastboot -s <serial> --set-active=<that slot>`, then `fastboot -s <serial> reboot`.
- A complete return to the stock state (both slots, original partition table) works with the official stock package
  of the manufacturer and its flashing tool. Relocking the bootloader is only safe with complete stock software.

## No affiliation
tuxling and this installer are an independent project with no connection to Motorola, Lenovo, OnePlus, MediaTek,
Qualcomm or Google. Product names are used only to name the supported phones. The installer contains no files of
the manufacturers; it copies the stock files a phone needs from the stock package or from the phone itself, on the
PC of the user. Images, stock packages and extracts are never part of this repository.

## License
GPL-3.0-or-later, see [LICENSE](LICENSE).

Parts of this project were written with the help of AI tools.
