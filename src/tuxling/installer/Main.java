package tuxling.installer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Command line; without arguments the GUI starts. Every decision of the GUI has a switch (docs/usage.md). */
public final class Main {
    private Main() { }

    static final String HILFE = """
            tuxling-installer %s - tuxling (Linux) on the Moto G60s (lisbon) and the OnePlus 6 (enchilada)

            Without arguments the graphical interface starts.

            Commands:
              check                   describe the phone (read only): in the bootloader what lies on both slots
                                      (checksums), the proposal for the target slot and the stock data; the chosen
                                      files
              unlock-data             unlock data of the bootloader for the unlock page of Motorola
              unlock KEY              unlock the bootloader (erases userdata, needs --yes or a confirmation);
                                      OnePlus 6: without KEY, the phone asks on its display
              content                 content of both slots (the installer image must run)
              backup                  back up partitions of the target slot to the PC (--backup)
              install                 new installation
              repair                  write firmware, stock data and boot image again; root file system, apps and
                                      data stay
              log [FILE]              fetch the log of the installer image
              images [--clean]        releases of tuxling and the packages downloaded to <work>/images; --clean
                                      deletes the downloaded packages
              back-to-android         after a stop: back to the bootloader, make the Android slot active, start
                                      Android (--erase-userdata after a changed partition table)
              back-to-bootloader      after a stop: restart the installer image into the bootloader
              transfer-test MIB       send test data in checked chunks (nothing is written)

            Phone:
              --phone SERIAL          phone (fastboot -s); without: the only phone in fastboot mode
              --model lisbon|enchilada  phone model (default lisbon)
              --slot a|b              target slot; without it the proposal of the check (only if no unknown content
                                      is overwritten). back-to-android: the Android slot
              --fastboot PATH         fastboot program (default /usr/bin/fastboot)

            Stock data:
              --stock phone|FILE      from the Android slot of the phone (only with a matching Android version) or
                                      from the stock package %s
              --calibrations FILE     calibration archive (default <work>/calibrations.tar.gz)
              --no-calibrations       without camera tunings and speech parameters

            Firmware: the target slot gets every partition of the stock package except boot from the same version
            (%s), lk last (read back afterwards), never anything on the other slot.
              --firmware FOLDER       own images <partition>.img (default <work>/firmware); each replaces the one
                                      from the package or the phone, only with a known sha256: stock image of the
                                      version or line "<partition> <sha256> <version> [text]" in FOLDER/bekannt.txt;
                                      otherwise the run stops

            tuxling:
              --tuxling latest|VERSION|FILE
                                      tuxling package tuxling-<model>-<version>.zip (installer image, boot image and
                                      root file system with their checksums): the newest release, the release
                                      VERSION, or a file. A release is downloaded once to <work>/images and checked
                                      against the sha256 of the release (command images)
              Single files instead of --tuxling:
              --installer-image FILE  installer image (written to boot_<slot> when the phone is in the bootloader;
                                      replaces an older installer image that runs already)
              --boot FILE             our boot image for boot_<slot>
              --rootfs FILE           root file system archive (tar.gz)

            Installation:
              --android-gib N         set userdata (Android) to N GiB, the rest is for tuxling
              --no-android            userdata 1 GiB (Android no longer usable)
                                      without both: partition table unchanged
              --name NAME             phone name (host name)
              --pin-file FILE|-       PIN from a file or stdin
              --ssh-key PUB|none      public key for root
              --backup FOLDER         back up before writing, into FOLDER/<serial>/
              --backup-partitions LIST  default %s (the device-specific partitions: calibration, radio and
                                      security data of this phone, in no stock package); also partition names
                                      (firmware and vendor_boot of the target slot) and rootfs for /mobian as
                                      tar.gz; every content once as FOLDER/<serial>/<partition>-<sha256>.img, per
                                      run only SHA256SUMS with references

            Update after the first start (through this PC: HTTP proxy only on the USB network of the phone, the
            network setup of the PC is not changed; without it the phone keeps the state of the image):
              --no-upgrade            no apt upgrade
              --apps A,B              apps from the package repositories
              --components A,B        Debian components the phone adds to its package sources for these apps
                                      (contrib, non-free; the app list names them per app)
              --apps-list URL|FILE    app list (default: package repository, without network the built-in one)
              --debs FOLDER           own .deb packages (default <work>/debs if present)
              --update-wait S         wait at most S seconds for the phone after its restart (default 600)

            Run:
              --yes                   write without asking
              --json                  machine-readable output (check, content, progress)
              --work FOLDER           working folder (default ~/tuxling-installer)
              --log FILE              log on the PC (default <work>/log-<time>.txt)
              --erase-userdata        back-to-android: erase userdata and metadata first (after the size of
                                      userdata changed)

            OnePlus 6 (--model enchilada): tuxling goes to one slot, the other one is never written. Without --slot
            the installer image reads both: the newest complete Android stays, tuxling gets the other slot (an older
            Android would load an update, which is written over tuxling). The installer image starts from memory
            (fastboot boot), firmware is not written, dtbo_<slot> is emptied. Without stock data and calibrations.
              --android-gib N         required with the stock table (userdata up to the end): userdata N GiB, the
                                      rest linux
              --clean                 create the file system in linux anew (default: keep user data)
              --no-backup             do not back up the old root file system as tar.gz first (default: backup to
                                      --backup FOLDER or <work>/backups)
              --replace-android       go on although the only Android that can start is on the target slot (before the
                                      first write both slots are read: boot image, system and vendor)
              --copy-firmware         copy the firmware from the other slot, only when the bootloader reports the
                                      target slot as not bootable (with a confirmation)

            Exit codes: 0 good, 1 error, 2 usage, 3 no phone, 4 check failed, 5 not confirmed, 6 the phone reports
            an error.

            Maintenance (with --stock FILE):
              --lp | --lp-get PART FILE | --ext4-list PART PATH | --ext4-get PART PATH TARGET
              --record-checksums RES  record the checksums of the stock package in RES/
              --record-image FILE KIND VERSION  add a boot image (KIND android, tuxling or installer) to
                                      <work>/known-images.txt, so that the check recognises it on a slot

            Risk: this replaces software of your phone. A failed installation can leave the phone unusable until
            it is repaired; Android can be restored with the stock package of Motorola. tuxling has no connection
            to Motorola, Lenovo, OnePlus, MediaTek or Qualcomm.
            """;

    public static final String STOCK_DATEI = "XT2133-2_LISBON_RETEU_12_S3RLS32.114-25-13_subsidy-DEFAULT_regulatory-DEFAULT_CFC.xml.zip";

    public static void main(String[] args) {
        if (args.length == 0) {
            Gui.starte();
            return;
        }
        int rc;
        try {
            rc = lauf(args, System.out);
        } catch (Ablauf.Abbruch e) {
            System.err.println("ERROR: " + e.getMessage());
            rc = e.code;
        } catch (Fastboot.Abgelehnt e) {
            System.err.println("ERROR (phone): " + e.getMessage());
            rc = Ablauf.TELEFON;
        } catch (IllegalArgumentException e) {
            System.err.println("ERROR: " + e.getMessage());
            rc = Ablauf.AUFRUF;
        } catch (IOException e) {
            System.err.println("ERROR: " + e.getMessage());
            rc = Ablauf.FEHLER;
        }
        System.exit(rc);
    }

    static List<String> liste(String s) {
        List<String> r = new ArrayList<>();
        for (String t : s.split(",")) if (!t.isBlank() && !r.contains(t.trim())) r.add(t.trim());
        return r;
    }

    private static String wert(String[] a, int i, String opt) {
        if (i >= a.length) throw new IllegalArgumentException(opt + " needs a value");
        return a[i];
    }

    private static int zahl(String[] a, int i, String opt) {
        try {
            return Integer.parseInt(wert(a, i, opt));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(opt + " needs a number");
        }
    }

    /** Secrets only from a file or stdin ("-"), first line. */
    private static BufferedReader stdin;

    static String geheim(Path p) throws IOException {
        if (p.toString().equals("-")) {
            if (stdin == null) stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String z = stdin.readLine();
            if (z == null) throw new IllegalArgumentException("stdin ends before the secret");
            return z;
        }
        List<String> l = Files.readAllLines(p, StandardCharsets.UTF_8);
        if (l.isEmpty()) throw new IllegalArgumentException(p + " is empty");
        return l.get(0);
    }

    static int lauf(String[] args, PrintStream aus) throws IOException {
        Auftrag a = new Auftrag();
        List<String> frei = new ArrayList<>();
        List<String> pflege = null;
        String befehl = null;
        boolean debsGesetzt = false;
        String tuxling = null;
        for (int i = 0; i < args.length; i++) {
            String x = args[i];
            switch (x) {
                case "--help", "-h" -> {
                    aus.printf(HILFE, Ablauf.version(), STOCK_DATEI, String.join(", ", Firmware.POSITIV), String.join(",", Auftrag.standardSicherung()));
                    return 0;
                }
                case "--phone" -> a.telefon = wert(args, ++i, x);
                case "--model" -> a.modell = wert(args, ++i, x);
                case "--slot" -> {
                    a.slot = wert(args, ++i, x);
                    if (!a.slot.equals("a") && !a.slot.equals("b")) throw new IllegalArgumentException("--slot a|b");
                }
                case "--installer-image" -> a.installerImage = Path.of(wert(args, ++i, x));
                case "--tuxling" -> tuxling = wert(args, ++i, x);
                case "--erase-userdata" -> a.userdataLoeschen = true;
                case "--record-image" -> pflege = List.of(x, wert(args, ++i, x), wert(args, ++i, x), wert(args, ++i, x));
                case "--fastboot" -> a.fastboot = wert(args, ++i, x);
                case "--stock" -> a.stock = wert(args, ++i, x);
                case "--calibrations" -> a.kalibrierungen = Path.of(wert(args, ++i, x));
                case "--no-calibrations" -> a.ohneKalibrierungen = true;
                case "--firmware" -> a.firmware = Path.of(wert(args, ++i, x));
                case "--boot" -> a.boot = Path.of(wert(args, ++i, x));
                case "--rootfs" -> a.rootfs = Path.of(wert(args, ++i, x));
                case "--android-gib" -> a.androidGib = zahl(args, ++i, x);
                case "--no-android" -> a.ohneAndroid = true;
                case "--apps" -> a.pakete = liste(wert(args, ++i, x));
                case "--components" -> a.komponenten = liste(wert(args, ++i, x));
                case "--apps-list" -> a.appsListe = wert(args, ++i, x);
                case "--debs" -> { a.debs = Path.of(wert(args, ++i, x)); debsGesetzt = true; }
                case "--no-upgrade" -> a.upgrade = false;
                case "--update-wait" -> a.updateWarten = zahl(args, ++i, x);
                case "--name" -> a.name = wert(args, ++i, x);
                case "--pin-file" -> a.pinDatei = Path.of(wert(args, ++i, x));
                case "--ssh-key" -> a.sshSchluessel = wert(args, ++i, x);
                case "--backup" -> a.sicherung = Path.of(wert(args, ++i, x));
                case "--backup-partitions" -> a.sicherungPartitionen = new LinkedHashSet<>(liste(wert(args, ++i, x)));
                case "--clean" -> a.sauber = true;
                case "--no-backup" -> a.ohneSicherung = true;
                case "--replace-android" -> a.androidErsetzen = true;
                case "--copy-firmware" -> a.firmwareKopieren = true;
                case "--yes" -> a.ja = true;
                case "--json" -> a.json = true;
                case "--work" -> a.arbeit = Path.of(wert(args, ++i, x));
                case "--log" -> a.protokoll = Path.of(wert(args, ++i, x));
                case "--wait" -> a.warteSekunden = zahl(args, ++i, x);
                case "--lp" -> pflege = List.of(x);
                case "--lp-get", "--ext4-list" -> pflege = List.of(x, wert(args, ++i, x), wert(args, ++i, x));
                case "--ext4-get" -> pflege = List.of(x, wert(args, ++i, x), wert(args, ++i, x), wert(args, ++i, x));
                case "--record-checksums" -> pflege = List.of(x, wert(args, ++i, x));
                default -> {
                    if (x.startsWith("--")) throw new IllegalArgumentException("unknown option " + x + " (--help)");
                    if (befehl == null) befehl = x;
                    else frei.add(x);
                }
            }
        }
        if (pflege != null && pflege.get(0).equals("--record-image")) return bildAufnehmen(pflege, a, aus);
        if (pflege != null) return pflege(pflege, a, Meldung.KONSOLE);
        if (befehl == null) throw new IllegalArgumentException("command missing (--help)");
        if (befehl.equals("images")) return images(a, aus);
        if (!a.modell.equals("lisbon") && !Enchilada.ist(a)) throw new IllegalArgumentException("model " + a.modell + " is not supported");
        if (!Enchilada.ist(a) && (a.sauber || a.ohneSicherung || a.firmwareKopieren || a.androidErsetzen))
            throw new IllegalArgumentException("--clean, --no-backup, --copy-firmware, --replace-android only with --model enchilada");
        if (a.ohneAndroid && a.androidGib != null) throw new IllegalArgumentException("--android-gib or --no-android");
        if (a.pinDatei != null) a.pin = geheim(a.pinDatei);
        if (!debsGesetzt && Files.isDirectory(a.arbeit.resolve("debs"))) a.debs = a.arbeit.resolve("debs");
        a.befehl = befehl;
        Meldung log = a.json ? jsonMeldung(aus) : Meldung.KONSOLE;
        if (tuxling != null) {
            boolean wahl = Bezug.istWahl(tuxling) && !Files.exists(Path.of(tuxling));
            a.tuxling = wahl ? Bezug.waehle(tuxling, a.modell, a.arbeit, log) : Path.of(tuxling);
        }
        switch (befehl) {
            case "check", "content" -> {
                Fastboot fb = new Fastboot(a.fastboot, Ablauf.serial(a), a.json ? Meldung.STILL : log);
                Meldung still = a.json ? Meldung.STILL : log;
                Geraet g = Enchilada.ist(a) ? Enchilada.geraet(fb, a.arbeit, still) : Ablauf.geraet(fb, a.arbeit, still);
                if (befehl.equals("content") && !g.userspace())
                    throw new Ablauf.Abbruch(Ablauf.AUFRUF, "the phone is in the bootloader: start the installer image first (install, repair or backup)");
                Erkennung.Ergebnis e = null;
                List<Dateien.Befund> dateien = new ArrayList<>();
                if (befehl.equals("check")) {
                    if (!Enchilada.ist(a) && (g.userspace() || Ablauf.pruefeBootloader(g, a.modell).isEmpty())) e = Ablauf.erkenne(fb, g, a, still);
                    if (a.tuxling != null) dateien.add(Dateien.tuxling(a.tuxling, a.modell));
                    if (a.installerImage != null) dateien.add(Dateien.installer(a.installerImage, a.modell));
                    if (a.boot != null) dateien.add(Dateien.boot(a.boot, a.modell));
                    if (a.rootfs != null) dateien.add(Dateien.rootfs(a.rootfs));
                    Dateien.Befund st = Enchilada.ist(a) ? null : Dateien.stock(a.stock, a.arbeit);
                    if (st != null) dateien.add(st);
                }
                Map<String, SlotLeser.Inhalt> slots = Enchilada.ist(a) && g.userspace()
                        ? SlotLeser.beide(SlotLeser.telefon(new Telefon(fb, a.arbeit.resolve("uebertragung"), Meldung.STILL), Meldung.STILL), Meldung.STILL) : null;
                boolean dateiFehler = dateien.stream().anyMatch(Dateien.Befund::fehler);
                if (a.json) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("phone", g.serial());
                    m.put("installer_image", g.userspace());
                    if (slots != null) {
                        Map<String, Object> sl = new LinkedHashMap<>();
                        for (SlotLeser.Inhalt x : slots.values())
                            sl.put(x.slot(), new LinkedHashMap<String, Object>(Map.of("content", x.art().name().toLowerCase(java.util.Locale.ROOT),
                                    "complete", x.vollstaendig(), "system", x.system(), "vendor", x.vendor(), "text", x.text())));
                        m.put("slots", sl);
                        m.put("proposal", SlotLeser.vorschlag(slots, g.var("current-slot")));
                    }
                    m.put("variables", new LinkedHashMap<String, Object>(g.vars()));
                    if (g.userspace()) m.put("content", new LinkedHashMap<String, Object>(g.inhalt()));
                    else m.put("deviations", new ArrayList<Object>(Ablauf.pruefeBootloader(g, a.modell)));
                    if (e != null) m.putAll(e.json());
                    if (!dateien.isEmpty()) {
                        List<Object> l = new ArrayList<>();
                        for (Dateien.Befund b : dateien) l.add(new LinkedHashMap<String, Object>(Map.of("field", b.feld(), "result", b.stufe(), "text", b.text())));
                        m.put("files", l);
                    }
                    aus.println(Json.schreibe(m));
                } else {
                    for (String z : Enchilada.ist(a) ? Enchilada.beschreibung(g) : Ablauf.beschreibung(g, e)) aus.println(z);
                    if (slots != null) {
                        for (SlotLeser.Inhalt x : slots.values()) aus.println("  Slot " + x.slot() + ": " + x.text());
                        String ziel = a.slot != null ? a.slot : SlotLeser.vorschlag(slots, g.var("current-slot"));
                        aus.println("  Slot for tuxling: " + ziel);
                        for (String z : SlotLeser.urteil(slots, ziel)) aus.println("  " + z);
                    }
                    if (!g.userspace()) for (String z : Ablauf.pruefeBootloader(g, a.modell)) aus.println("DEVIATION: " + z);
                    for (Dateien.Befund b : dateien) aus.println((b.fehler() ? "FILE ERROR: " : b.stufe().equals(Dateien.WARNUNG) ? "FILE WARNING: " : "File: ") + b.feld() + ": " + b.text());
                }
                return !g.userspace() && !Ablauf.pruefeBootloader(g, a.modell).isEmpty() ? Ablauf.PRUEFUNG : dateiFehler ? Ablauf.AUFRUF : 0;
            }
            case "back-to-android", "back-to-bootloader" -> {
                if (Enchilada.ist(a)) Enchilada.beginne(a);
                Meldung m = mitDatei(log, a);
                Fastboot fb = new Fastboot(a.fastboot, Ablauf.serial(a), m);
                if (befehl.equals("back-to-android")) Ablauf.zuAndroid(fb, a, m);
                else Ablauf.zumBootloader(fb, a, m);
                return 0;
            }
            case "unlock-data" -> {
                Fastboot fb = new Fastboot(a.fastboot, Ablauf.serial(a), log);
                if (fb.istUserspace()) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "only in the bootloader");
                aus.println(Ablauf.entsperrdaten(fb));
                return 0;
            }
            case "unlock" -> {
                boolean op6 = Enchilada.ist(a);
                if (op6 ? !frei.isEmpty() : frei.size() != 1) throw new IllegalArgumentException(op6 ? "unlock (no key on the OnePlus 6)" : "unlock KEY");
                Fastboot fb = new Fastboot(a.fastboot, Ablauf.serial(a), log);
                if (fb.istUserspace()) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "only in the bootloader");
                if (!a.ja && !frage(List.of("Unlock the bootloader of " + fb.serial),
                        List.of("Unlocking resets the phone: all data in Android (userdata) is erased")))
                    throw new Ablauf.Abbruch(Ablauf.NICHT_BESTAETIGT, "not confirmed");
                for (String z : op6 ? Enchilada.entsperre(fb) : fb.pruefe(120, false, "oem", "unlock", frei.get(0))) aus.println(z);
                if (op6) aus.println("Confirm on the phone: volume keys to select, power button to continue. It erases userdata and restarts.");
                return 0;
            }
            case "install", "repair" -> {
                Meldung m = mitDatei(log, a);
                try {
                    Ablauf.lauf(a, m, Main::frage, Ablauf.Schritte.KEINE);
                } catch (IOException | RuntimeException x) {
                    if (x instanceof Ablauf.Abbruch ab && ab.code == Ablauf.NICHT_BESTAETIGT) throw x;
                    List<String> titel = Ablauf.schritte(a);
                    if (a.json) aus.println(Json.schreibe(a.lage.json(titel, x)).replace("\n", " "));
                    else for (String z : a.lage.bericht(titel, x)) m.info(z);
                    if (!a.json) {
                        m.info("Retry: the same command again. Back to Android: " + PROGRAMM + " back-to-android --phone "
                                + (a.telefon != null ? a.telefon : "<serial>") + (Enchilada.ist(a) ? " --model enchilada --slot " + Enchilada.androidSlot(a.lage) : "")
                                + (a.lage.loeschenNoetig() ? " --erase-userdata" + (Enchilada.ist(a) ? " with the same --tuxling or --installer-image" : "") : "")
                                + ". Back to the bootloader: " + PROGRAMM + " back-to-bootloader" + (Enchilada.ist(a) ? " --model enchilada" : "") + ".");
                    }
                    throw x;
                }
                return 0;
            }
            case "backup" -> {
                if (a.sicherung == null) throw new IllegalArgumentException("backup needs --backup FOLDER");
                Meldung m = mitDatei(log, a);
                Fastboot fb = new Fastboot(a.fastboot, Ablauf.serial(a), m);
                Geraet g = Enchilada.ist(a) ? Enchilada.geraet(fb, a.arbeit, m) : Ablauf.geraet(fb, a.arbeit, m);
                if (Enchilada.ist(a)) {
                    if (!g.userspace()) {
                        List<String> ab = Enchilada.pruefeBootloader(g);
                        if (!ab.isEmpty()) throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "check failed: " + String.join("; ", ab));
                        if (!a.ja && !frage(List.of("Start the installer image from memory (nothing is written)"), List.of()))
                            throw new Ablauf.Abbruch(Ablauf.NICHT_BESTAETIGT, "not confirmed");
                        Enchilada.starteInstallerImage(fb, g, Dateien.teile(a, m).installer(), a, m);
                    }
                    Telefon t = new Telefon(fb, a.arbeit.resolve("uebertragung"), m);
                    Enchilada.sichere(a, t, Enchilada.hatRootfs(t.inhalt()), m);
                    m.info("The installer image keeps running (back: fastboot -s " + fb.serial + " reboot-bootloader)");
                    return 0;
                }
                String slot = g.userspace() ? g.var("current-slot") : a.slot;
                Dateien.Teile teile = Dateien.teile(a, m);
                if (!g.userspace()) {
                    Erkennung.Ergebnis e = Ablauf.erkenne(fb, g, a, m);
                    if (slot == null && e != null && e.empfehlung().eindeutig()) slot = e.empfehlung().ziel();
                    if (slot == null) throw new IllegalArgumentException("in the bootloader backup needs --slot (no proposal)");
                    List<String> w = new ArrayList<>();
                    Ablauf.slotWarnungen(e, slot, w);
                    w.addAll(Ablauf.bootWarnung(slot, e));
                    if (!a.ja && !frage(List.of("boot_" + slot + " gets the installer image, slot " + slot + " becomes active"), w))
                        throw new Ablauf.Abbruch(Ablauf.NICHT_BESTAETIGT, "not confirmed");
                    Ablauf.starteInstallerImage(fb, g, slot, teile.installer(), a, m);
                } else {
                    Ablauf.ersetzeAeltereImage(fb, g, slot, teile.installer(), a, m);
                }
                Ablauf.sichern(a, new Telefon(fb, a.arbeit.resolve("uebertragung"), m), slot, m);
                m.info("The installer image keeps running (back: fastboot -s " + fb.serial + " reboot-bootloader)");
                return 0;
            }
            case "log" -> {
                Fastboot fb = new Fastboot(a.fastboot, Ablauf.serial(a), log);
                if (!fb.istUserspace()) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "the installer image is not running");
                Path z = frei.isEmpty() ? Files.createDirectories(a.arbeit).resolve("phone-log-" + Ablauf.zeit() + ".txt") : Path.of(frei.get(0));
                new Telefon(fb, a.arbeit.resolve("uebertragung"), log).protokoll(z);
                aus.println(z);
                return 0;
            }
            case "transfer-test" -> {
                if (frei.size() != 1) throw new IllegalArgumentException("transfer-test MIB");
                Fastboot fb = new Fastboot(a.fastboot, Ablauf.serial(a), log);
                if (!fb.istUserspace()) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "the installer image is not running");
                Telefon t = new Telefon(fb, a.arbeit.resolve("uebertragung"), log);
                Path d = a.arbeit.resolve("uebertragung").resolve("test.bin");
                long n = Long.parseLong(frei.get(0)) << 20;
                byte[] b = new byte[1 << 20];
                java.util.Random r = new java.util.Random();
                try (OutputStream out = Files.newOutputStream(d)) {
                    for (long i = 0; i < n; i += b.length) { r.nextBytes(b); out.write(b); }
                }
                long t0 = System.currentTimeMillis();
                try {
                    for (String z : t.strom("test", d, Telefon.sha256(d, log, "Checksum"), "Test")) log.info(z);
                } finally {
                    Files.deleteIfExists(d);
                }
                long ms = System.currentTimeMillis() - t0;
                log.info(String.format("%d MiB in %.1f s (%.1f MiB/s)", n >> 20, ms / 1000.0, (n >> 20) * 1000.0 / Math.max(1, ms)));
                return 0;
            }
            default -> throw new IllegalArgumentException("unknown command " + befehl + " (--help)");
        }
    }

    static boolean frage(List<String> plan, List<String> warnungen) {
        for (String p : plan) System.out.println("  " + p);
        for (String w : warnungen) System.out.println("  WARNING: " + w);
        System.out.print("Write to the phone now? [y/N] ");
        System.out.flush();
        try {
            if (stdin == null) stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String z = stdin.readLine();
            return z != null && (z.trim().equalsIgnoreCase("y") || z.trim().equalsIgnoreCase("yes"));
        } catch (IOException e) {
            return false;
        }
    }

    static Meldung jsonMeldung(PrintStream aus) {
        return new Meldung() {
            private long zuletzt;

            private synchronized void zeile(Map<String, Object> m) { aus.println(Json.schreibe(m).replace("\n", " ")); }

            public void info(String text) { zeile(new LinkedHashMap<>(Map.of("type", "info", "text", text))); }

            public void warnung(String text) { zeile(new LinkedHashMap<>(Map.of("type", "warning", "text", text))); }

            public void status(String text, int schritt, int von) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("type", "status");
                m.put("text", text);
                m.put("step", (long) schritt);
                m.put("of", (long) von);
                zeile(m);
            }

            public void fortschritt(String was, long jetzt, long gesamt) {
                long t = System.currentTimeMillis();
                if (t - zuletzt < 1000 && jetzt < gesamt) return;
                zuletzt = t;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("type", "progress");
                m.put("what", was);
                m.put("done", jetzt);
                m.put("total", gesamt);
                zeile(m);
            }
        };
    }

    /** Messages also into the log file on the PC. */
    static Meldung mitDatei(Meldung m, Auftrag a) throws IOException {
        Path p = a.protokoll != null ? a.protokoll : Files.createDirectories(a.arbeit).resolve("log-" + Ablauf.zeit() + ".txt");
        PrintStream f = new PrintStream(Files.newOutputStream(p), true, StandardCharsets.UTF_8);
        f.println("tuxling-installer " + Ablauf.version() + ": " + String.join(" ", a.befehl()));
        m.info("Log: " + p);
        return new Meldung() {
            private String zeit() { return java.time.LocalTime.now().withNano(0).toString(); }

            public void info(String text) { f.println(zeit() + " " + text); m.info(text); }

            public void warnung(String text) { f.println(zeit() + " WARNING: " + text); m.warnung(text); }

            public void fortschritt(String was, long jetzt, long gesamt) { m.fortschritt(was, jetzt, gesamt); }

            public void prozent(String was, int prozent) { m.prozent(was, prozent); }

            public void status(String text, int schritt, int von) { f.println(zeit() + " " + text); m.status(text, schritt, von); }
        };
    }

    static final String PROGRAMM = "java -jar tuxling-installer.jar";

    /** images: releases and downloaded packages; with --clean the downloaded packages are deleted. */
    private static int images(Auftrag a, PrintStream aus) throws IOException {
        Path o = Bezug.ordner(a.arbeit);
        if (a.sauber) {
            aus.println("Deleted " + Hilfe.groesse(Bezug.aufraeumen(a.arbeit, null)) + " in " + o);
            return 0;
        }
        try {
            List<Bezug.Ausgabe> l = Bezug.liste(a.modell, a.arbeit);
            for (Bezug.Ausgabe x : l) aus.println(x.text());
            if (l.isEmpty()) aus.println("no release with a package for " + a.modell);
        } catch (IOException e) {
            aus.println("WARNING: release list not loaded (" + e.getMessage() + ")");
        }
        aus.println("Downloaded packages: " + o + " (" + Hilfe.groesse(Bezug.belegt(a.arbeit)) + ")");
        for (Path p : Bezug.vorhanden(a.modell, a.arbeit)) aus.println("  " + p.getFileName() + ", " + Hilfe.groesse(Files.size(p)));
        return 0;
    }

    /** --record-image FILE KIND VERSION: entry in <work>/known-images.txt. */
    static int bildAufnehmen(List<String> p, Auftrag a, PrintStream aus) throws IOException {
        String art = p.get(2);
        if (!List.of(Abbilder.ANDROID, Abbilder.TUXLING, Abbilder.INSTALLER).contains(art))
            throw new IllegalArgumentException("--record-image FILE android|tuxling|installer VERSION");
        if (!p.get(3).matches("[A-Za-z0-9._+-]+")) throw new IllegalArgumentException("VERSION: letters, digits and ._+- only");
        Path f = Path.of(p.get(1));
        if (!Files.isRegularFile(f)) throw new IllegalArgumentException(f + " missing");
        new BootImage(Files.readAllBytes(f));
        Abbilder.Bekannt b = Abbilder.ausDatei(f, art, p.get(3), "boot");
        aus.println(Abbilder.aufnehmen(a.arbeit, b) ? "recorded in " + a.arbeit.resolve(Abbilder.DATEI) + ": " + b.zeile()
                : "known already: " + b.zeile());
        return 0;
    }

    static int pflege(List<String> p, Auftrag a, Meldung log) throws IOException {
        if (a.stock.equals("phone")) throw new IllegalArgumentException(p.get(0) + " needs --stock FILE");
        try (Paket pk = new Paket(Path.of(a.stock), a.arbeit, log)) {
            switch (p.get(0)) {
                case "--lp" -> {
                    System.out.println(pk.softwareVersion());
                    for (Lp.Partition x : pk.lp().values())
                        System.out.printf("%-16s %12d bytes  %s%n", x.name(), x.groesse(), x.ausdehnungen());
                }
                case "--lp-get" -> {
                    Blockquelle q = pk.logisch(List.of(p.get(1))).get(p.get(1));
                    byte[] b = new byte[1 << 20];
                    try (OutputStream out = Files.newOutputStream(Path.of(p.get(2)))) {
                        for (long pos = 0; pos < q.groesse(); pos += b.length) {
                            int n = (int) Math.min(b.length, q.groesse() - pos);
                            q.lies(pos, b, 0, n);
                            out.write(b, 0, n);
                            log.fortschritt(p.get(1), pos + n, q.groesse());
                        }
                    }
                }
                case "--ext4-list" -> {
                    Ext4 fs = pk.ext4(p.get(1));
                    Ext4.Inode d = fs.suche(p.get(2));
                    if (d == null) throw new IOException(p.get(2) + " missing");
                    List<Ext4.DirEintrag> l = d.istVerzeichnis() ? fs.liste(d) : List.of(new Ext4.DirEintrag(p.get(2), d.nr(), 0));
                    for (Ext4.DirEintrag e : l) {
                        Ext4.Inode in = fs.inode(e.inode());
                        System.out.printf("%7d %6o %5d %5d %9d %s%s%n", in.nr(), in.modus(), in.uid(), in.gid(), in.groesse(), e.name(),
                                in.istLink() ? " -> " + fs.link(in) : "");
                    }
                }
                case "--ext4-get" -> {
                    Ext4 fs = pk.ext4(p.get(1));
                    Ext4.Inode d = fs.suche(p.get(2));
                    if (d == null) throw new IOException(p.get(2) + " missing");
                    Path ziel = Path.of(p.get(3));
                    int n = holen(fs, d, ziel.resolve(Path.of(p.get(2)).getFileName() == null ? "root" : Path.of(p.get(2)).getFileName().toString()));
                    System.out.println(n + " files to " + ziel);
                }
                case "--record-checksums" -> aufnehmen(pk, Path.of(p.get(1)), a, log);
                default -> throw new IllegalArgumentException(p.get(0));
            }
        }
        return 0;
    }

    static int holen(Ext4 fs, Ext4.Inode in, Path ziel) throws IOException {
        if (in.istVerzeichnis()) {
            Files.createDirectories(ziel);
            int n = 0;
            for (Ext4.DirEintrag e : fs.liste(in)) n += holen(fs, fs.inode(e.inode()), ziel.resolve(e.name()));
            return n;
        }
        if (in.istLink()) {
            Files.createSymbolicLink(ziel, Path.of(fs.link(in)));
            return 1;
        }
        if (!in.istDatei()) return 0;
        try (OutputStream out = Files.newOutputStream(ziel)) { fs.lies(in, out); }
        return 1;
    }

    /** Writes the checksums of this package into the descriptions (maintenance, for a new stock version). */
    static void aufnehmen(Paket pk, Path res, Auftrag a, Meldung log) throws IOException {
        String f = pk.fassung();
        if (f.isEmpty()) throw new IOException("version not recognisable from flashfile.xml");
        log.info("Version " + f);
        Path fl = res.resolve("flash.json");
        Map<String, Object> fj = Json.objekt(Json.lies(Files.readString(fl)), "flash.json");
        for (Object x : Json.liste(fj.get("partitionen"), "partitionen")) {
            Map<String, Object> m = Json.objekt(x, "flash.json");
            byte[] d = pk.lies(Json.text(m, "datei", null));
            Map<String, Object> sha = new LinkedHashMap<>(m.containsKey("sha256") ? Json.objekt(m.get("sha256"), "") : Map.of());
            sha.put(f, Hilfe.sha256(d));
            m.put("sha256", sha);
            Map<String, Object> by = new LinkedHashMap<>(m.containsKey("bytes") ? Json.objekt(m.get("bytes"), "") : Map.of());
            by.put(f, (long) d.length);
            m.put("bytes", by);
        }
        Files.writeString(fl, Json.schreibe(fj));
        Kalibrierungen kal = Ablauf.kalibrierungen(a, log);
        for (String id : Komponente.ids()) {
            Path kp = res.resolve("komponenten").resolve(id + ".json");
            Map<String, Object> kj = Json.objekt(Json.lies(Files.readString(kp)), id);
            Komponente k = new Komponente(kj);
            if (!kal.verfuegbar(k)) { log.warnung(id + ": calibrations missing, skipped"); continue; }
            Map<Komponente.Eintrag, Object> ist = Nutzlast.istPruefsummen(pk, List.of(k), kal.dateien);
            List<Object> dateien = Json.liste(kj.get("dateien"), id);
            for (int i = 0; i < dateien.size(); i++) {
                Map<String, Object> e = Json.objekt(dateien.get(i), id);
                Map<String, Object> sha = new LinkedHashMap<>(e.containsKey("sha256") ? Json.objekt(e.get("sha256"), "") : Map.of());
                Object w = ist.get(k.eintraege.get(i));
                sha.put(f, w instanceof Map<?, ?> m ? new LinkedHashMap<>(m) : w);
                e.put("sha256", sha);
            }
            Files.writeString(kp, Json.schreibe(kj));
            log.info(id + ": " + dateien.size() + " entries recorded");
        }
    }
}
