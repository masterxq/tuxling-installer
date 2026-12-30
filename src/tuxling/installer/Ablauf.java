package tuxling.installer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The runs of the installer (docs/interface.md, docs/usage.md). In the bootloader only getvar, the unlock
 * commands and the start of the installer image are used: boot_<s> gets the installer image, slot <s> becomes active,
 * reboot. Everything else runs in the installer image: reading, backup, firmware of the whole slot from one stock
 * version, partition table, stock data (vendor_boot_<s>), root file system as a checked stream, settings with the
 * update order, boot_<s> with our boot image, lk_<s> last (read back), reboot. When the partition table changed, the
 * bootloader erases userdata and metadata at the end (Android then starts like new). After the restart the phone
 * updates itself through the installer (Aktualisierung).
 */
public final class Ablauf {
    /** Exit codes of the command line. */
    public static final int OK = 0, FEHLER = 1, AUFRUF = 2, KEIN_TELEFON = 3, PRUEFUNG = 4, NICHT_BESTAETIGT = 5, TELEFON = 6;

    /** Error with an exit code. */
    public static class Abbruch extends IOException {
        private static final long serialVersionUID = 1L;
        public final int code;

        public Abbruch(int code, String text) {
            super(text);
            this.code = code;
        }
    }

    /** Questions to the user (console or GUI). */
    public interface Rueckfrage {
        boolean bestaetigen(List<String> plan, List<String> warnungen);
    }

    /** Progress of the steps (GUI list); index into the list from schritte(). */
    public interface Schritte {
        void schritt(int nr, String zustand);

        Schritte KEINE = (n, z) -> { };
    }

    private Ablauf() { }

    public static String version() {
        try {
            String v = Komponente.ressourceText("version.txt");
            return v == null ? "development" : v.trim();
        } catch (IOException e) {
            return "development";
        }
    }

    public static String anderer(String slot) { return "a".equals(slot) ? "b" : "b".equals(slot) ? "a" : null; }

    /** The serial of the phone: the given one (must be connected), or the only device in fastboot mode. */
    public static String serial(Auftrag a) throws IOException {
        if (a.telefon != null && a.telefon.startsWith("tcp:")) return a.telefon;
        List<String> g = Fastboot.geraete(a.fastboot);
        if (a.telefon != null) {
            if (!g.contains(a.telefon)) throw new Abbruch(KEIN_TELEFON, "phone " + a.telefon + " not in fastboot mode");
            return a.telefon;
        }
        if (g.isEmpty()) throw new Abbruch(KEIN_TELEFON, "no phone in fastboot mode (bootloader: Volume down + Power)");
        if (g.size() > 1) throw new Abbruch(KEIN_TELEFON, "several phones (" + String.join(", ", g) + "): give --phone");
        return g.get(0);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // reading
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Everything known about the connected phone without writing. In the bootloader the order of its answers is
     * checked first (Erkennung.synchron): after an interrupted fastboot call the Motorola bootloader answers shifted.
     */
    public static Geraet geraet(Fastboot fb, Path arbeit, Meldung log) throws IOException {
        boolean us = fb.istUserspace();
        boolean sha = false;
        if (!us) sha = Erkennung.synchron(fb);
        Map<String, String> v = fb.alle();
        Map<String, String> inhalt = Map.of();
        if (us) inhalt = new Telefon(fb, arbeit.resolve("uebertragung"), log).inhalt();
        Map<String, String> vv = new java.util.LinkedHashMap<>(v);
        if (!us) vv.put(PRUEFSUMMEN, sha ? "yes" : "no");
        return new Geraet(fb.serial, us, vv, inhalt);
    }

    /** Pseudo variable: the bootloader knows "oem partition sha256" (recognition of the slots possible). */
    static final String PRUEFSUMMEN = "tuxling-installer:checksums";

    /** Partitions replaced by valid own images of the firmware folder (not compared on the phone). */
    static java.util.Set<String> eigeneFw(Auftrag a) {
        java.util.Set<String> r = new java.util.TreeSet<>();
        try {
            for (Firmware.Befund b : Firmware.pruefeEigene(a.firmwareOrdner(), Firmware.liste(), null))
                if (b.fehler() == null) r.add(b.eigenes().partition());
        } catch (IOException e) {
            // a broken folder stops the run later; here nothing is excluded
        }
        return r;
    }

    /**
     * Recognition of the slots (Erkennung): in the bootloader both slots, in the installer image the other slot
     * (its own boot holds the installer image). null if the bootloader cannot compute checksums.
     */
    public static Erkennung.Ergebnis erkenne(Fastboot fb, Geraet g, Auftrag a, Meldung log) throws IOException {
        List<Abbilder.Bekannt> liste = Abbilder.alle(a.arbeit, Dateien.bekannte(a));
        if (!g.userspace()) {
            if (!"yes".equals(g.var(PRUEFSUMMEN))) {
                log.warnung("the bootloader does not compute checksums (oem partition sha256): the content of the slots is unknown");
                return null;
            }
            return Erkennung.erkenne(Erkennung.lk(fb), liste, List.of("a", "b"), g.aktiverSlot(), g.androidFassung(), eigeneFw(a), log);
        }
        String s = g.var("current-slot");
        Telefon t = new Telefon(fb, a.arbeit.resolve("uebertragung"), log);
        return Erkennung.erkenne(Erkennung.image(t), liste, List.of(anderer(s)), s, g.androidFassung(), eigeneFw(a), log);
    }

    /** check: lines for the console. */
    public static List<String> beschreibung(Geraet g) { return beschreibung(g, null); }

    public static List<String> beschreibung(Geraet g, Erkennung.Ergebnis e) {
        List<String> l = new ArrayList<>();
        l.add("Phone " + g.serial() + ": " + (g.userspace() ? "installer image (" + g.inhalt().getOrDefault("installer", "?") + ")" : "bootloader"));
        if (!g.userspace()) {
            l.add("  Model: " + g.var("product") + " " + g.var("sku"));
            l.add("  Bootloader: " + (g.entsperrt() ? "unlocked" : "locked") + " (" + g.var("securestate") + ")");
            l.add("  Slots: active " + g.aktiverSlot() + ", a " + g.slotText("a") + ", b " + g.slotText("b"));
            l.add("  Android last started: " + (g.fingerprint().isEmpty() ? "unknown" : g.fingerprint()));
            String ak = g.akku();
            if (!ak.isEmpty()) l.add("  Battery: " + ak);
        } else {
            for (var x : g.inhalt().entrySet()) l.add("  " + x.getKey() + ": " + x.getValue());
        }
        if (e != null) {
            for (Erkennung.SlotInhalt x : e.slots().values())
                if (x.geprueft()) l.add("  Slot " + x.slot() + ": " + x.text() + (x.fwAbweichungen() == null ? ""
                        : x.fwAbweichungen().isEmpty() ? ", firmware " + x.boot().fassung()
                        : ", firmware differs from " + x.boot().fassung() + ": " + String.join(", ", x.fwAbweichungen())));
            l.add("  Proposal: " + e.empfehlung().text());
            for (String w : e.empfehlung().warnungen()) l.add("  WARNING: " + w);
        } else if (!g.userspace()) {
            l.add("  Target slot: choose it (--slot a|b): the content of the slots is not known");
        }
        return l;
    }

    /** Checks of the bootloader before the installer image is started; returns the reasons to stop. */
    public static List<String> pruefeBootloader(Geraet g, String modell) {
        if (Enchilada.MODELL.equals(modell)) return Enchilada.pruefeBootloader(g);
        List<String> ab = new ArrayList<>();
        if (!g.var("product").equals(modell)) ab.add("model is " + g.var("product") + ", expected " + modell);
        if (!g.entsperrt()) ab.add("bootloader locked (to unlock: unlock-data, then unlock <key>)");
        if (!g.var("slot-count").equals("2")) ab.add("slot-count is " + g.var("slot-count") + ", expected 2");
        if (anderer(g.aktiverSlot()) == null) ab.add("active slot unknown (current-slot " + g.var("current-slot") + ")");
        return ab;
    }

    /** Unlock data of the Motorola bootloader as one string (the bootloader prints it in pieces). */
    public static String entsperrdaten(Fastboot fb) throws IOException {
        StringBuilder b = new StringBuilder();
        for (String z : fb.pruefe(60, false, "oem", "get_unlock_data")) {
            String t = z.trim();
            if (t.isEmpty() || t.contains(" ") || t.endsWith(":")) continue;
            b.append(t);
        }
        if (b.length() == 0) throw new IOException("no unlock data received");
        return b.toString();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // installation and repair
    // ---------------------------------------------------------------------------------------------------------------

    /** Titles of the steps of a run (GUI list, progress). */
    public static List<String> schritte(Auftrag a) {
        if (Enchilada.ist(a)) return Enchilada.schritte(a);
        List<String> l = new ArrayList<>();
        l.add("Start the installer image");
        l.add("Prepare the stock data");
        if (a.sicherung != null) l.add("Backup");
        l.add("Write the firmware");
        if (a.neu() && a.userdataBytes() >= 0) l.add("Partition table");
        l.add("Stock data to vendor_boot");
        if (a.neu()) {
            l.add("Transfer the root file system");
            if (hatEinstellungen(a)) l.add("Settings");
        }
        l.add("Write the boot image");
        l.add("Bootloader lk (last)");
        l.add("Restart");
        if (Aktualisierung.noetig(a)) l.add("Update through this PC");
        return l;
    }

    static boolean hatEinstellungen(Auftrag a) {
        return a.name != null || a.pin != null || (a.sshSchluessel != null && !a.sshSchluessel.equals("none")) || Aktualisierung.noetig(a);
    }

    /** Plan text for the confirmation. */
    public static List<String> plan(Auftrag a, String slot) {
        if (Enchilada.ist(a)) return Enchilada.plan(a);
        List<String> p = new ArrayList<>();
        String s = slot != null ? slot : "<slot>";
        p.add((a.neu() ? "Installation" : "Repair") + " on slot " + s + " (Android on slot " + (slot != null ? anderer(slot) : "<other>") + " stays)");
        String boot = a.tuxling != null ? "the boot image of " + a.tuxling.getFileName() : a.boot != null ? a.boot.getFileName().toString() : "the boot image";
        p.add("boot_" + s + " gets the installer image first, at the end " + boot);
        p.add("Stock data and firmware: " + (a.stock.equals("phone") ? "from the phone (Android slot)" : a.stock));
        p.add("Firmware: all " + Firmware.POSITIV.size() + " partitions of slot " + s + " from the same version, lk_" + s + " last");
        try {
            List<String> eigene = Firmware.eigeneDateien(a.firmwareOrdner());
            if (!eigene.isEmpty()) p.add("Own firmware from " + a.firmwareOrdner() + ": " + String.join(", ", eigene));
        } catch (IOException e) {
            p.add("Own firmware: " + a.firmwareOrdner() + " not readable (" + e.getMessage() + ")");
        }
        if (a.sicherung != null) p.add("Backup to " + a.sicherung);
        if (a.neu()) {
            if (a.ohneAndroid) p.add("Partitions: without Android (userdata 1 GiB), the rest for tuxling");
            else if (a.androidGib != null) p.add("Partitions: Android " + a.androidGib + " GiB, the rest for tuxling");
            else p.add("Partitions: unchanged");
            p.add("Root file system: " + (a.tuxling != null ? "from " + a.tuxling.getFileName() : a.rootfs != null ? a.rootfs.getFileName() : "?"));
            p.addAll(Ablauf.planUpdate(a));
            if (a.name != null || a.pin != null || (a.sshSchluessel != null && !a.sshSchluessel.equals("none")))
                p.add("Settings:" + (a.name != null ? " name " + a.name : "") + (a.pin != null ? ", PIN" : "")
                        + (a.sshSchluessel != null && !a.sshSchluessel.equals("none") ? ", SSH key" : ""));
        }
        return p;
    }

    public static List<String> warnungen(Auftrag a, String slot) {
        List<String> w = new ArrayList<>();
        String s = slot != null ? slot : "<slot>";
        if (a.neu()) w.add("The system in the tuxling area is replaced (/home and /root of an existing root file system stay)");
        if (a.neu() && a.userdataBytes() >= 0)
            w.add("If the size of userdata changes, Android starts with empty storage (userdata and metadata are erased)");
        w.add("lk_" + s + " (bootloader of slot " + s + ") is written last: do not unplug the cable then");
        w.add("Android: turn off automatic system updates, an update writes to slot " + s + " and overwrites tuxling");
        return w;
    }

    /**
     * Text of the confirmation before the installer image is written to boot_<s> (the first write of a run): what is
     * written, why it cannot wait, whether the old content can be restored.
     */
    public static List<String> bootWarnung(String slot, Erkennung.Ergebnis e) {
        String o = anderer(slot);
        List<String> l = new ArrayList<>();
        l.add("Attention: this step already writes the chosen boot slot boot_" + slot + ". It can only be undone by writing the"
                + " original boot image again, for example from a downloaded image. There is no guarantee that the phone stays"
                + " usable; this is your responsibility.");
        l.add("Details: the Moto G60s (lisbon) cannot start an image from memory, so boot_" + slot + " of the target slot must"
                + " get the Linux starter (the installer image) now; it cannot be backed up before. boot_" + o + " stays untouched.");
        Erkennung.SlotInhalt z = e == null ? null : e.slot(slot);
        if (z != null && z.geprueft()) {
            if (z.boot() == null)
                l.add("boot_" + slot + " holds an unknown boot image (not in the list of known images): it is lost and cannot be"
                        + " restored from a stock package.");
            else if (z.android())
                l.add("boot_" + slot + " holds the stock boot image of " + z.boot().name() + ". It is part of the stock package "
                        + z.boot().fassung() + " and needs no backup.");
            else l.add("boot_" + slot + " holds " + z.boot().name() + ".");
        }
        return l;
    }

    /** Lines of the bootloader check plus the warnings of a target slot that differs from the proposal. */
    static void slotWarnungen(Erkennung.Ergebnis e, String slot, List<String> w) {
        if (e != null) for (String x : e.warnungenFuer(slot)) if (!w.contains(x)) w.add(x);
    }

    /** Installation or repair, from the bootloader or from a running installer image. */
    public static void lauf(Auftrag a, Meldung log, Rueckfrage r, Schritte st) throws IOException {
        if (Enchilada.ist(a)) {
            Enchilada.lauf(a, log, r, st);
            return;
        }
        List<String> titel = schritte(a);
        Schritte mit = (nr, z) -> {
            if (nr < titel.size()) a.lage.schritt(titel.get(nr), z);
            st.schritt(nr, z);
        };
        pruefeDateien(a);
        String serial = serial(a);
        Fastboot fb = new Fastboot(a.fastboot, serial, log);
        log.info("Phone " + serial + ", tuxling-installer " + version());
        Geraet g = geraet(fb, a.arbeit, log);
        a.lage.modus = g.userspace() ? "installer image" : "bootloader";
        Erkennung.Ergebnis e = null;
        String slot;
        List<String> warn = new ArrayList<>();
        if (!g.userspace()) {
            List<String> ab = pruefeBootloader(g, a.modell);
            if (!ab.isEmpty()) {
                for (String x : beschreibung(g)) log.info(x);
                throw new Abbruch(PRUEFUNG, "check failed: " + String.join("; ", ab));
            }
            e = erkenne(fb, g, a, log);
            for (String x : beschreibung(g, e)) log.info(x);
            if (a.slot != null) slot = a.slot;
            else if (e != null && e.empfehlung().eindeutig()) {
                slot = e.empfehlung().ziel();
                log.info("target slot " + slot + " (proposal)");
            } else
                throw new Abbruch(AUFRUF, "--slot a|b missing: " + (e == null ? "the content of the slots is not known"
                        : e.empfehlung().ziel() == null ? "no proposal" : "the proposal needs a confirmation") + " ("
                        + (e == null ? "active is " + g.aktiverSlot() : e.empfehlung().text() + " " + String.join(" ", e.empfehlung().warnungen())) + ")");
            if (e == null && slot.equals(g.aktiverSlot()))
                warn.add("target slot " + slot + " is the active slot: right only if tuxling is there");
            slotWarnungen(e, slot, warn);
            warn.addAll(bootWarnung(slot, e));
        } else {
            slot = g.var("current-slot");
            if (a.slot != null && !a.slot.equals(slot))
                throw new Abbruch(AUFRUF, "the installer image runs on slot " + slot + ", chosen is " + a.slot
                        + " (back to the bootloader: fastboot -s " + serial + " reboot-bootloader)");
            e = erkenne(fb, g, a, log);
        }
        a.lage.slot = slot;
        a.lage.android = anderer(slot);
        Erkennung.SlotInhalt and = e == null ? null : e.slot(anderer(slot));
        a.lage.androidFassung = and != null && and.android() ? and.boot().fassung() : null;
        if (a.stock.equals("phone") && and != null && and.geprueft()) {
            String grund = null;
            if (!and.android()) grund = "slot " + and.slot() + " holds " + and.text();
            else if (!Dateien.unterstuetzt().contains(and.boot().fassung())) grund = "Android on slot " + and.slot() + " is " + and.boot().fassung();
            else if (and.fwAbweichungen() != null && !and.fwAbweichungen().isEmpty())
                grund = "the firmware of slot " + and.slot() + " differs from " + and.boot().fassung() + " (" + String.join(", ", and.fwAbweichungen()) + ")";
            if (grund != null)
                throw new Abbruch(PRUEFUNG, "stock data from the phone are not possible: " + grund + ". Give the stock package "
                        + String.join(", ", Dateien.unterstuetzt()) + " (--stock " + Main.STOCK_DATEI + "). Nothing was written.");
        }
        for (String x : warn) log.warnung(x);
        List<String> w = warnungen(a, slot);
        w.addAll(0, warn);
        if (!a.ja && (r == null || !r.bestaetigen(plan(a, slot), w)))
            throw new Abbruch(NICHT_BESTAETIGT, "not confirmed, nothing written");
        Dateien.Teile teile = Dateien.teile(a, log);
        mit.schritt(0, "running");
        if (!g.userspace()) {
            starteInstallerImage(fb, g, slot, teile.installer(), a, log);
        } else {
            log.info("the installer image runs already on slot " + slot);
            ersetzeAeltereImage(fb, g, slot, teile.installer(), a, log);
        }
        a.lage.modus = "installer image";
        mit.schritt(0, "ok");
        Telefon t = new Telefon(fb, a.arbeit.resolve("uebertragung"), log);
        installiereImImage(a, teile, t, slot, log, mit, 1);
    }

    /** Checks of files and choices before anything is read from or written to the phone. */
    static void pruefeDateien(Auftrag a) throws IOException {
        if (Enchilada.ist(a)) {
            Enchilada.pruefeDateien(a);
            return;
        }
        pruefeAbbilder(a);
        if (a.firmware != null && !Files.isDirectory(a.firmware)) throw new Abbruch(AUFRUF, a.firmware + " is not a folder");
        Firmware.eigene(a.firmwareOrdner(), Firmware.liste(), null);
        if (a.androidGib != null && (a.androidGib < 2 || a.androidGib > 100)) throw new Abbruch(AUFRUF, "--android-gib 2 to 100");
        if (a.neu()) einstellungen(a, "", List.of());
    }

    /** The package or the single files, the stock package and the folder with own packages (every model). */
    static void pruefeAbbilder(Auftrag a) throws IOException {
        if (a.tuxling != null && (a.installerImage != null || a.boot != null || a.rootfs != null))
            throw new Abbruch(AUFRUF, "--tuxling or the single files (--installer-image, --boot, --rootfs), not both");
        if (a.tuxling == null && a.boot == null) throw new Abbruch(AUFRUF, "--tuxling missing (tuxling package), or --boot with --installer-image and --rootfs");
        if (a.tuxling == null && a.neu() && a.rootfs == null) throw new Abbruch(AUFRUF, "--rootfs missing (root file system archive)");
        for (Dateien.Befund b : Dateien.alle(a)) {
            if (b.feld().equals("installer image") && a.installerImage == null) continue;
            if (b.fehler()) throw new Abbruch(AUFRUF, b.feld() + ": " + b.text());
        }
        if (a.debs != null && !Files.isDirectory(a.debs)) throw new Abbruch(AUFRUF, a.debs + " is not a folder");
    }

    /** In the bootloader: boot_<s> gets the installer image, slot <s> becomes active, reboot, wait. */
    public static void starteInstallerImage(Fastboot fb, Geraet g, String slot, Path image, Auftrag a, Meldung log) throws IOException {
        if (image == null) throw new Abbruch(AUFRUF, "--installer-image missing (the phone is in the bootloader)");
        long n = Files.size(image);
        log.status("Writing the installer image to boot_" + slot + " (" + Hilfe.groesse(n) + ", a few seconds) …", 1, 4);
        log.info("boot_" + slot + " <- installer image " + image.getFileName());
        fb.flash("boot_" + slot, image);
        if (!slot.equals(g.aktiverSlot())) {
            log.status("Making slot " + slot + " active …", 2, 4);
            log.info("activate slot " + slot + " (before: " + g.aktiverSlot() + "; back: fastboot -s " + fb.serial
                    + " --set-active=" + g.aktiverSlot() + ")");
            fb.setActive(slot);
        }
        log.status("Restarting the phone into the installer image …", 3, 4);
        fb.reboot();
        pause(5);
        log.info("waiting for the installer image (at most " + a.warteSekunden + " s)");
        fb.warte(true, a.warteSekunden, "Waiting for the installer image to start (usually 15 to 30 s)", log);
        String s = fb.getvar("current-slot").orElse("?");
        if (!s.equals(slot)) throw new Abbruch(TELEFON, "the installer image runs on slot " + s + " instead of " + slot);
        log.status("The installer image runs (slot " + slot + ")", 4, 4);
        log.info("the installer image runs (slot " + slot + ")");
    }

    /**
     * The installer image runs already: if boot_<s> holds another installer image than the chosen one, the chosen one
     * replaces it (restart into the bootloader, write boot_<s>, start). A running image that is newer by its build
     * time is kept.
     */
    public static boolean ersetzeAeltereImage(Fastboot fb, Geraet g, String slot, Path image, Auftrag a, Meldung log) throws IOException {
        if (image == null) return false;
        String gewaehlt = Dateien.installerFassung(image), laeuft = g.inhalt().getOrDefault("installer", fb.getvar("installer-version").orElse(""));
        Telefon t = new Telefon(fb, a.arbeit.resolve("uebertragung"), log);
        String ist = t.pruefsumme("boot_" + slot, 0, Files.size(image));
        if (ist.equals(Ausschnitt.ganz(image).sha256(Meldung.STILL, ""))) {
            log.info("the running installer image is the chosen one (" + (gewaehlt.isEmpty() ? image.getFileName() : gewaehlt) + ")");
            return false;
        }
        java.time.Instant tl = Dateien.gebaut(laeuft), tg = Dateien.gebaut(gewaehlt);
        if (tl != null && tg != null && tl.isAfter(tg)) {
            log.warnung("the running installer image (" + laeuft + ") is newer than the chosen one (" + gewaehlt + "): it is kept");
            return false;
        }
        log.info("the phone runs the installer image " + (laeuft.isEmpty() ? "unknown" : laeuft) + ", chosen is "
                + (gewaehlt.isEmpty() ? image.getFileName() : gewaehlt) + ": it is replaced");
        log.status("Restarting into the bootloader to replace the installer image …", 0, 4);
        fb.rebootBootloader();
        pause(3);
        fb.warte(false, a.warteSekunden, "Waiting for the bootloader", log);
        Geraet lk = geraet(fb, a.arbeit, log);
        starteInstallerImage(fb, lk, slot, image, a, log);
        return true;
    }

    /** Everything after the start of the installer image. */
    static void installiereImImage(Auftrag a, Dateien.Teile teile, Telefon t, String slot, Meldung log, Schritte st, int nr) throws IOException {
        String android = anderer(slot);
        Map<String, String> inhalt = t.inhalt();
        log.info("Content: stock data slot " + slot + " " + inhalt.getOrDefault("vendor_boot_" + slot + ".stock", "empty")
                + ", root file system " + inhalt.getOrDefault("rootfs.location", "?") + " " + inhalt.getOrDefault("rootfs.version", ""));
        Path tmp = Files.createTempDirectory(Files.createDirectories(a.arbeit), "lauf-");
        try {
            // ---- prepare everything before the first write in the installer image
            st.schritt(nr, "running");
            Kalibrierungen kal = kalibrierungen(a, log);
            List<Komponente> alle = Komponente.alle(), ks = new ArrayList<>();
            for (Komponente k : alle) if (k.standard && kal.verfuegbar(k)) ks.add(k);
            Map<String, String> betroffen = kal.betroffen(alle);
            if (!betroffen.isEmpty())
                log.warnung("without calibrations (" + String.join(", ", kal.fehlend(alle)) + "): " + String.join("; ", betroffen.values())
                        + " work with general values only");
            List<Firmware.Abbild> fw = Firmware.liste();
            Path vb;
            String fassung;
            List<FwZiel> fwZiele = new ArrayList<>();
            try (Stockquelle q = a.stock.equals("phone") ? new TelefonQuelle(t, android, log) : new Paket(Path.of(a.stock), tmp, log)) {
                log.info("Stock data from: " + q.beschreibung());
                Nutzlast.Ergebnis n = Nutzlast.baue(q, ks, kal.dateien, version(), log);
                fassung = n.fassung();
                vb = Files.write(tmp.resolve("vendor_boot.img"), n.abbild());
                log.info("vendor_boot: " + n.dateien().size() + " files, " + Hilfe.groesse(n.abbild().length) + ", version " + fassung
                        + ", components " + String.join(",", n.komponenten()));
                Map<String, Firmware.Eigenes> eigene = Firmware.eigene(a.firmwareOrdner(), fw, fassung);
                for (Firmware.Eigenes e : eigene.values())
                    log.info("  " + e.partition() + "_" + slot + " from " + e.datei() + " (" + e.herkunft() + ", sha256 " + e.sha256() + ")");
                if (q instanceof Paket p) {
                    String f = Firmware.pruefe(p, fw, log);
                    if (!f.equals(fassung)) throw new IOException("firmware (" + f + ") and stock data (" + fassung + ") from different versions");
                } else {
                    List<Firmware.Abbild> vomTelefon = new ArrayList<>();
                    for (Firmware.Abbild x : fw) if (!eigene.containsKey(x.partition())) vomTelefon.add(x);
                    Firmware.pruefeTelefon(t, android, fassung, vomTelefon, log);
                }
                for (Firmware.Abbild x : fw) {
                    Firmware.Eigenes e = eigene.get(x.partition());
                    if (e != null) {
                        fwZiele.add(new FwZiel(x.partition(), e.datei(), e.bytes(), e.sha256(), e.datei().toString()));
                    } else if (q instanceof Paket p) {
                        Path k = tmp.resolve(x.partition() + ".img");
                        Files.write(k, p.lies(x.datei()));
                        fwZiele.add(new FwZiel(x.partition(), k, Files.size(k), (String) x.sha256().get(fassung), x.datei()));
                    } else {
                        fwZiele.add(new FwZiel(x.partition(), null, Firmware.bytes(x, fassung), (String) x.sha256().get(fassung),
                                x.partition() + "_" + android));
                    }
                }
            }
            List<String> zuGross = new ArrayList<>();
            for (FwZiel z : fwZiele) {
                long g = Long.parseLong(inhalt.getOrDefault("size." + z.partition() + "_" + slot, "-1"));
                if (g >= 0 && z.bytes() > g) zuGross.add(z.partition() + "_" + slot + " (" + z.bytes() + " > " + g + " bytes)");
            }
            if (!zuGross.isEmpty()) throw new Abbruch(PRUEFUNG, "images larger than the partition: " + String.join(", ", zuGross));
            List<Aktualisierung.Deb> debs = a.neu() ? Aktualisierung.debs(a.debs, log) : List.of();
            String einstellungen = a.neu() && hatEinstellungen(a) ? einstellungen(a, t.fb.serial, debs, inhalt, log) : null;
            long userdata = a.neu() ? a.userdataBytes() : -1;
            if (userdata >= 0) {
                long max = Long.parseLong(inhalt.getOrDefault("gpt.max_userdata_bytes", "0"));
                long ist = Long.parseLong(inhalt.getOrDefault("gpt.userdata_bytes", "-1"));
                if (max - userdata < (4L << 30)) throw new Abbruch(AUFRUF, "less than 4 GiB would be left for tuxling");
                if (ist == userdata) {
                    log.info("userdata has " + Hilfe.groesse(userdata) + " already, the table stays");
                    userdata = -1;
                }
            }
            String akku = inhalt.getOrDefault("battery.percent", "");
            if (akku.matches("\\d+") && Integer.parseInt(akku) < 25)
                throw new Abbruch(PRUEFUNG, "battery " + akku + " %: charge to at least 25 % before writing");
            String rootfsSha = null;
            if (a.neu()) {
                if (teile.rootfs() == null) throw new Abbruch(AUFRUF, "root file system archive missing");
                log.status("Checksum of the root file system (" + Hilfe.groesse(teile.rootfs().bytes()) + ") …", 0, 0);
                rootfsSha = teile.rootfs().sha256(log, "Checksum root file system");
                if (teile.rootfsSha256() != null && !rootfsSha.equals(teile.rootfsSha256()))
                    throw new Abbruch(PRUEFUNG, teile.rootfs().name() + " has sha256 " + rootfsSha + ", the manifest of the package says "
                            + teile.rootfsSha256() + " (damaged download?). Nothing was written in this run.");
            }
            st.schritt(nr++, "ok");

            // ---- backup
            if (a.sicherung != null) {
                st.schritt(nr, "running");
                sichern(a, t, slot, log);
                st.schritt(nr++, "ok");
            }
            // ---- firmware
            st.schritt(nr, "running");
            FwZiel lk = null;
            for (FwZiel z : fwZiele) {
                if (z.partition().equals(Firmware.LK)) lk = z;
                else schreibe(t, slot, z, log);
            }
            st.schritt(nr++, "ok");
            // ---- partition table
            boolean loeschen = false;
            if (a.neu() && a.userdataBytes() >= 0) {
                st.schritt(nr, "running");
                if (userdata >= 0) {
                    for (String z : t.gptUserdata(userdata)) log.info("  " + z);
                    loeschen = true;
                    log.info("restart of the installer image (bootloader and kernel read the new table)");
                    t.fb.reboot();
                    pause(5);
                    t.fb.warte(true, a.warteSekunden);
                    Map<String, String> neu = t.inhalt();
                    if (!Long.toString(userdata).equals(neu.get("gpt.userdata_bytes")))
                        throw new Abbruch(TELEFON, "userdata after the restart " + neu.get("gpt.userdata_bytes") + " bytes instead of " + userdata);
                }
                st.schritt(nr++, "ok");
            }
            // ---- stock data
            st.schritt(nr, "running");
            t.flash("vendor_boot_" + slot, vb);
            st.schritt(nr++, "ok");
            if (a.neu()) {
                st.schritt(nr, "running");
                for (String z : t.strom("rootfs", teile.rootfs(), rootfsSha, "Root file system")) log.info("  " + z);
                st.schritt(nr++, "ok");
                if (einstellungen != null) {
                    st.schritt(nr, "running");
                    if (!einstellungen.isEmpty()) for (String z : t.einstellungen(einstellungen)) log.info("  " + z);
                    st.schritt(nr++, "ok");
                }
            }
            // ---- boot image, end
            st.schritt(nr, "running");
            t.flash("boot_" + slot, teile.boot());
            st.schritt(nr++, "ok");
            try {
                Abbilder.Bekannt b = Abbilder.ausDatei(teile.boot(), Abbilder.TUXLING, teile.stand(), "boot");
                if (Abbilder.aufnehmen(a.arbeit, b)) log.info("boot image " + teile.stand() + " recorded in " + a.arbeit.resolve(Abbilder.DATEI));
            } catch (IOException e) {
                log.warnung("boot image not recorded in " + Abbilder.DATEI + ": " + e.getMessage());
            }
            // ---- lk of the target slot, last
            st.schritt(nr, "running");
            schreibeLk(t, slot, lk, log);
            st.schritt(nr++, "ok");
            st.schritt(nr, "running");
            try {
                Path pt = a.arbeit.resolve("phone-log-" + zeit() + ".txt");
                t.protokoll(pt);
                log.info("Log of the phone: " + pt);
            } catch (IOException e) {
                log.warnung("log of the phone not fetched: " + e.getMessage());
            }
            if (loeschen) {
                log.info("bootloader: erase userdata and metadata (new size)");
                t.fb.rebootBootloader();
                pause(5);
                t.fb.warte(false, a.warteSekunden);
                t.fb.erase("metadata");
                t.fb.erase("userdata");
            }
            t.fb.reboot();
            a.lage.modus = "tuxling";
            st.schritt(nr++, "ok");
            log.info("Written. The phone starts tuxling on slot " + slot + ".");
            if (Aktualisierung.noetig(a)) {
                st.schritt(nr, "running");
                st.schritt(nr, Aktualisierung.bediene(a, t.fb.serial, debs, log) ? "ok" : "warning");
            }
            log.info("Done.");
        } finally {
            try (Stream<Path> s = Files.walk(tmp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** One firmware partition of the target slot: written from datei, or copied from the Android slot (datei null). */
    record FwZiel(String partition, Path datei, long bytes, String sha256, String quelle) { }

    static void schreibe(Telefon t, String slot, FwZiel z, Meldung log) throws IOException {
        if (z.datei() == null) {
            log.info(z.quelle() + " -> " + z.partition() + "_" + slot);
            t.kopieren(z.partition(), z.bytes(), z.sha256());
        } else {
            log.info(z.partition() + "_" + slot + " <- " + z.quelle());
            t.flash(z.partition() + "_" + slot, z.datei());
        }
    }

    /**
     * lk_<slot> after everything else; the PC reads the checksum back. Written again once if it differs; never the
     * other slot. The installer image keeps running on a failure, so the run can be repeated before a restart.
     */
    static void schreibeLk(Telefon t, String slot, FwZiel lk, Meldung log) throws IOException {
        if (lk == null) throw new IOException("lk missing in the firmware list");
        String n = Firmware.LK + "_" + slot, ist = null;
        for (int v = 0; v < 2; v++) {
            try {
                schreibe(t, slot, lk, log);
            } catch (IOException e) {
                if (v == 1) throw e;
                log.warnung(n + ": " + e.getMessage() + ", writing again");
                continue;
            }
            ist = t.pruefsumme(n, 0, lk.bytes());
            if (ist.equals(lk.sha256())) {
                log.info(n + ": read back, sha256 " + ist + " matches");
                return;
            }
            log.warnung(n + ": read back sha256 " + ist + " instead of " + lk.sha256() + ", writing again");
        }
        throw new Abbruch(TELEFON, n + " differs after the write (sha256 " + ist + "). Do not restart the phone:"
                + " the installer image keeps running, repeat the run (repair)");
    }

    static Kalibrierungen kalibrierungen(Auftrag a, Meldung log) throws IOException {
        if (a.ohneKalibrierungen) return Kalibrierungen.keine();
        Path p = a.kalibrierungen != null ? a.kalibrierungen : a.arbeit.resolve("calibrations.tar.gz");
        if (!Files.isRegularFile(p)) {
            if (a.kalibrierungen != null) throw new Abbruch(AUFRUF, p + " missing");
            log.warnung("no calibration archive (" + p + ")");
            return Kalibrierungen.keine();
        }
        Kalibrierungen k = Kalibrierungen.lies(p);
        log.info("Calibrations: " + p + " (" + k.dateien.size() + " files)");
        return k;
    }

    /** Plan lines of the update after the first start. */
    static List<String> planUpdate(Auftrag a) {
        List<String> p = new ArrayList<>();
        if (!Aktualisierung.noetig(a)) {
            p.add("Update: none (the phone keeps the state of the image)");
            return p;
        }
        List<String> was = new ArrayList<>();
        if (a.upgrade) was.add("apt upgrade");
        if (!a.pakete.isEmpty()) was.add("apps " + String.join(", ", a.pakete));
        if (!a.komponenten.isEmpty()) was.add("Debian " + String.join(", ", a.komponenten) + " enabled");
        if (a.debs != null) was.add("own packages from " + a.debs);
        if (Enchilada.ist(a)) was.add("camera tuning");
        p.add("Update after the first start through this PC (USB, HTTP proxy of the installer): " + String.join(", ", was));
        return p;
    }

    /**
     * Whether the phone keeps its PIN: keyhold is set up in the installed system (rootfs.keyhold of oem inhalt) and its data
     * stays. The root file system then brings the PIN along, and one from here would never be valid.
     */
    static boolean pinBleibt(Auftrag a, Map<String, String> inhalt) {
        return a.neu() && !a.sauber && "yes".equals(inhalt.get("rootfs.keyhold"))
                && (a.userdataBytes() < 0 || Long.toString(a.userdataBytes()).equals(inhalt.get("gpt.userdata_bytes")));
    }

    /** The settings of a run; einstellungen() without the PIN when the phone keeps the one it has. */
    static String einstellungen(Auftrag a, String serial, List<Aktualisierung.Deb> debs, Map<String, String> inhalt, Meldung log)
            throws IOException {
        String e = einstellungen(a, serial, debs);
        if (!pinBleibt(a, inhalt)) return e;
        log.info(PIN_BLEIBT + (a.pin != null ? " The given one is not used." : ""));
        return a.pin == null ? e : e.replaceFirst("(?m)^pin=.*\n", "");
    }

    static final String PIN_BLEIBT = "Your PIN stays as it is.";

    /**
     * key=value text for oem einstellungen, with the update order; also the check of the settings before anything is
     * written (serial and debs may be empty then).
     */
    static String einstellungen(Auftrag a, String serial, List<Aktualisierung.Deb> debs) throws IOException {
        StringBuilder b = new StringBuilder();
        if (a.name != null) {
            if (!a.name.matches("[a-z0-9][a-z0-9-]{0,62}")) throw new Abbruch(AUFRUF, "phone name: a-z, 0-9 and -, at most 63 characters");
            b.append("name=").append(a.name).append('\n');
        }
        if (a.pin != null) {
            if (a.pin.isEmpty() || a.pin.contains(":") || a.pin.contains("\n")) throw new Abbruch(AUFRUF, "PIN empty or invalid");
            b.append("pin=").append(a.pin).append('\n');
        }
        if (a.sshSchluessel != null && !a.sshSchluessel.equals("none")) {
            Path p = Path.of(a.sshSchluessel);
            if (!Files.isRegularFile(p)) throw new Abbruch(AUFRUF, a.sshSchluessel + " missing");
            for (String z : Files.readAllLines(p)) {
                z = z.trim();
                if (z.isEmpty() || z.startsWith("#")) continue;
                if (!z.matches("(ssh-|ecdsa-|sk-)\\S+ \\S+.*")) throw new Abbruch(AUFRUF, a.sshSchluessel + ": not a public SSH key");
                b.append("ssh_schluessel=").append(z).append('\n');
            }
        }
        for (String x : a.pakete)
            if (!x.matches("[a-z0-9][a-z0-9+.-]+")) throw new Abbruch(AUFRUF, "app " + x + ": not a package name");
        if (!a.komponenten.isEmpty() && !String.join(",", a.komponenten).matches(Apps.KOMPONENTEN))
            throw new Abbruch(AUFRUF, "components " + String.join(",", a.komponenten) + ": only contrib and non-free");
        if (Aktualisierung.noetig(a)) b.append(Aktualisierung.auftrag(a, serial, debs));
        return b.toString();
    }

    /** Device-specific partitions if the installer image does not list its partitions (older images). */
    static final List<String> GERAET_VORGABE = List.of("proinfo", "nvram", "nvcfg", "nvdata", "protect1", "protect2", "persist",
            "prodpersist", "seccfg", "efuse", "otp", "md_udc", "hw", "utags", "utagsBackup", "cid", "carrier");
    /** Never backed up as device data: Android data, super and the table of the flash (rewritten by the bootloader). */
    static final List<String> NICHT_GERAET = List.of("userdata", "metadata", "super", "flashinfo");

    /**
     * Device-specific partitions: every partition without slot suffix that the installer image lists (size.<p> of
     * oem inhalt) except userdata, metadata, super and flashinfo; they hold the calibration, radio and security data
     * of this phone and are in no stock package.
     */
    public static List<String> geraetePartitionen(Map<String, String> inhalt) {
        List<String> l = new ArrayList<>();
        for (String k : inhalt.keySet()) {
            if (!k.startsWith("size.")) continue;
            String n = k.substring(5);
            if (n.matches(".*_[ab]") || NICHT_GERAET.contains(n)) continue;
            l.add(n);
        }
        return l.isEmpty() ? GERAET_VORGABE : l;
    }

    /** The partitions of a backup: "device" expanded, slot partitions (firmware, vendor_boot, boot) with slot suffix. */
    static List<String> sicherungsListe(Auftrag a, Map<String, String> inhalt, String slot, Meldung log) {
        List<String> l = new ArrayList<>();
        for (String p : a.sicherungPartitionen != null ? a.sicherungPartitionen : Auftrag.standardSicherung()) {
            if (p.equals(Auftrag.GERAET)) { for (String x : geraetePartitionen(inhalt)) if (!l.contains(x)) l.add(x); continue; }
            if (p.equals("rootfs")) continue;
            if (p.equals("boot")) { log.warnung("boot_" + slot + " holds the installer image, not backed up"); continue; }
            String n = Firmware.POSITIV.contains(p) || p.equals("vendor_boot") ? p + "_" + slot : p;
            if (!l.contains(n)) l.add(n);
        }
        return l;
    }

    /**
     * Backup into the folder of the serial number (<backup>/<serial>/): every content once as
     * <partition>-<sha256>.img (rootfs-<sha256>.tar.gz); a file with the same content is not written again. The run
     * folder <backup>/<serial>/<time>/ holds only SHA256SUMS with references (../<file>).
     */
    public static Path sichern(Auftrag a, Telefon t, String slot, Meldung log) throws IOException {
        String s = t.fb.serial.replaceAll("[^0-9A-Za-z._-]", "_");
        Path ordner = Files.createDirectories(a.sicherung.resolve(s));
        Path d = Files.createDirectories(ordner.resolve(zeit()));
        Map<String, String> inhalt = t.inhalt();
        List<String> parts = sicherungsListe(a, inhalt, slot, log);
        boolean rootfs = a.sicherungRootfs || (a.sicherungPartitionen != null && a.sicherungPartitionen.contains("rootfs"));
        long summe = 0;
        for (String p : parts) summe += Long.parseLong(inhalt.getOrDefault("size." + p, "0"));
        log.info("Backup of " + parts.size() + " partitions" + (summe > 0 ? " (" + Hilfe.groesse(summe) + ")" : "") + " to " + ordner);
        StringBuilder sums = new StringBuilder();
        int nr = 0;
        for (String p : parts) {
            log.status("Backup " + p + " (" + (++nr) + " of " + parts.size() + ")", nr, parts.size());
            sums.append(sicherePartition(ordner, t, p, log));
        }
        if (rootfs) {
            log.info("Backup of the root file system (/mobian as tar.gz)");
            sums.append(sichereRootfs(ordner, t, log));
        }
        Files.writeString(d.resolve("SHA256SUMS"), sums);
        log.info("Backup: " + d + " (checksums, images in " + ordner + ")");
        return d;
    }

    /**
     * The root file system as tar.gz, kept once per content as rootfs-<sha256>.tar.gz in the backup folder (the stream
     * is read in any case, the checksum is known only afterwards). Returns the SHA256SUMS line of the run folder.
     */
    static String sichereRootfs(Path ordner, Telefon t, Meldung log) throws IOException {
        Path teil = ordner.resolve("rootfs.tar.gz.teil");
        try {
            t.lesestrom("rootfs", teil, "Backup root file system");
            String sha = Telefon.sha256(teil, log, "Checksum backup");
            Path z = ordner.resolve("rootfs-" + sha + ".tar.gz");
            if (Files.isRegularFile(z)) log.info("Backup root file system: same content already in " + z.getFileName());
            else Files.move(teil, z);
            log.info("Backup root file system: " + z.getFileName() + " (" + Hilfe.groesse(Files.size(z)) + ")");
            return sha + "  ../" + z.getFileName() + "\n";
        } finally {
            Files.deleteIfExists(teil);
        }
    }

    /**
     * A partition (full name, e.g. nvdata or lk_a) once per content: <partition>-<sha256>.img in the backup folder,
     * read from the phone only when no file with that content is there. Returns the SHA256SUMS line of the run folder.
     */
    static String sicherePartition(Path ordner, Telefon t, String n, Meldung log) throws IOException {
        long g = t.groesse(n);
        String sha = t.pruefsumme(n, 0, g);
        String basis = n.replaceAll("_[ab]$", "");
        Path z = ordner.resolve(basis + "-" + sha + ".img");
        if (Files.isRegularFile(z) && Files.size(z) == g && Telefon.sha256(z, log, "Checksum " + z.getFileName()).equals(sha)) {
            log.info("Backup " + n + ": same content already in " + z.getFileName());
        } else {
            log.info("Backup " + n + " (" + Hilfe.groesse(g) + ") -> " + z.getFileName());
            Path teil = ordner.resolve(z.getFileName() + ".teil");
            try {
                t.sichere(n, g, teil, sha);
                Files.move(teil, z, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(teil);
            }
        }
        return sha + "  ../" + z.getFileName() + "\n";
    }

    // ---------------------------------------------------------------------------------------------------------------
    // after a stop
    // ---------------------------------------------------------------------------------------------------------------

    /** Back to the bootloader: from the installer image restart into it and wait; in the bootloader nothing happens. */
    public static Geraet zumBootloader(Fastboot fb, Auftrag a, Meldung log) throws IOException {
        if (fb.istUserspace()) {
            log.status("Restarting into the bootloader …", 1, 2);
            fb.rebootBootloader();
            pause(3);
            fb.warte(false, a.warteSekunden, "Waiting for the bootloader", log);
        }
        a.lage.modus = "bootloader";
        Geraet g = Enchilada.ist(a) ? Enchilada.geraet(fb, a.arbeit, log) : geraet(fb, a.arbeit, log);
        log.status("The phone is in the bootloader", 2, 2);
        return g;
    }

    /**
     * Back to Android: into the bootloader, find the Android slot by its checksums (or take --slot as the Android
     * slot), erase userdata and metadata if asked (after a changed partition table), make the slot active, restart.
     * Writes no partition of a slot.
     */
    public static String zuAndroid(Fastboot fb, Auftrag a, Meldung log) throws IOException {
        Geraet g = zumBootloader(fb, a, log);
        List<String> ab = pruefeBootloader(g, a.modell);
        if (!ab.isEmpty()) throw new Abbruch(PRUEFUNG, "check failed: " + String.join("; ", ab));
        String android = a.slot;
        if (android == null && Enchilada.ist(a))
            throw new Abbruch(AUFRUF, "OnePlus 6: give the Android slot with --slot a|b (active now: " + g.aktiverSlot() + ")");
        if (android == null) {
            Erkennung.Ergebnis e = erkenne(fb, g, a, log);
            android = e == null ? null : e.empfehlung().androidSlot();
            if (android == null)
                throw new Abbruch(PRUEFUNG, "no Android recognised on either slot" + (e == null ? "" : " (" + e.empfehlung().text() + ")")
                        + ": give the Android slot with --slot a|b");
        }
        if (a.userdataLoeschen) {
            log.status("Erasing metadata and userdata (Android starts like new) …", 1, 3);
            if (Enchilada.ist(a)) Enchilada.leereAndroidDaten(fb, g, a, log);
            else {
                fb.erase("metadata");
                fb.erase("userdata");
            }
        }
        if (!android.equals(g.aktiverSlot())) {
            log.status("Making slot " + android + " active …", 2, 3);
            fb.setActive(android);
        }
        log.status("Starting Android on slot " + android + " …", 3, 3);
        fb.reboot();
        a.lage.modus = "android";
        log.info("Android starts on slot " + android + ".");
        return android;
    }

    static String zeit() { return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")); }

    /** Length of a second in the pauses between two looks at the phone; the tests shorten it. */
    static final long SEKUNDE = Long.getLong("tuxling.second", 1000);

    static void pause(int s) throws IOException {
        try {
            Thread.sleep(s * SEKUNDE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }
}
