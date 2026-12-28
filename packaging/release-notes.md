Installs tuxling (Linux) on the Moto G60s and the OnePlus 6 from a PC. How to use it: [README](README.md) and [docs/usage.md](docs/usage.md).

## Which file do I need?

| File | What it is |
|---|---|
| `tuxling-installer_@VERSION@_all.deb` | The program as a package for Debian and Ubuntu. Install it with `sudo apt install ./tuxling-installer_@VERSION@_all.deb`, then start **tuxling-installer** from the menu or a terminal. Java and fastboot are installed with it. |
| `tuxling-installer-@VERSION@-linux.tar.gz` | The program for other Linux distributions (not the source code): the jar, a start script and the README. Unpack it and run `./tuxling-installer`. Needs Java 21 or newer and `fastboot`. |
| `tuxling-installer-@VERSION@.jar` | Only the program file, for `java -jar tuxling-installer-@VERSION@.jar`. |
| `SHA256SUMS` | Checksums of the three files above. |

The two "Source code" entries below are the source of this version; they are not needed to install tuxling.
