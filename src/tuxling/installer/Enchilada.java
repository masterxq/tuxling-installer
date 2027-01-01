package tuxling.installer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Runs for the OnePlus 6 (enchilada, SDM845). tuxling goes to one slot, the other one is never written. The newest
 * Android stays: an older one would load an update, and Android writes updates to the other slot, over tuxling
 * (SlotLeser.vorschlag). The bootloader (abl) can start an image from RAM ("fastboot boot"), so the installer image is
 * never flashed: boot_<s> keeps whatever it has until our boot image is written at the end. In the bootloader only
 * getvar, set-active, boot and (after a change of the partition table) erase userdata are used; everything else runs
 * in the installer image (tuxling repo, rootfs/devices/enchilada/installer).
 *
 * The root file system lives in the partition "linux" behind userdata (same LU). A stock phone has userdata up to the
 * end of the LU; the installer image shrinks it (--android-gib) and appends "linux". Firmware partitions are not
 * written: Mobian takes the firmware files from the Android partitions at the first start (droid-juicer). Only when
 * the bootloader reports the target slot as not bootable, --copy-firmware copies the partitions that differ.
 * dtbo_<s> is emptied: abl applies the overlays of a non-empty dtbo to the device tree of the boot image, and the
 * Android overlays do not fit the mainline device tree.
 */
final class Enchilada {
    static final String MODELL = "enchilada";
    /** Marker of the installer image in its command line (build/installer-image-enchilada.sh). */
    static final String INSTALLER = "tuxling.installer";
    /** Value of "getvar product" of abl on the OnePlus 6 (the 6T reports the same; the model check is pruefeModell). */
    static final Set<String> PRODUKTE = Set.of("sdm845");
    /** Model as abl puts it on the command line of every start (androidboot.project_codename, project_name). */
    static final String CODENAME = "enchilada", PROJEKT = "17819";
    /** Smallest userdata and space left for tuxling (enchilada-gpt checks the same). */
    static final long MIN_USERDATA = 1L << 30, MIN_LINUX = 8L << 30;
    /** Battery level below which nothing is written. */
    static final int MIN_AKKU = 25;
    /** mV in abl, which reports no percentage: about a quarter. The installer image has no fuel gauge. */
    static final int MIN_AKKU_MV = 3700;

    /** Titles of the steps only the OnePlus 6 has. */
    static final String S_FIRMWARE = "Copy the firmware from the other slot", S_DTBO = "Empty dtbo";

    private Enchilada() { }

    static boolean ist(Auftrag a) { return MODELL.equals(a.modell); }

    // ---------------------------------------------------------------------------------------------------------------
    // reading
    // ---------------------------------------------------------------------------------------------------------------

    /** Everything known about the connected phone without writing (bootloader or installer image). */
    static Geraet geraet(Fastboot fb, Path arbeit, Meldung log) throws IOException {
        boolean us = fb.istUserspace();
        Map<String, String> v = alle(fb.befehl(60, false, "getvar", "all").zeilen());
        Map<String, String> inhalt = us ? new Telefon(fb, arbeit.resolve("uebertragung"), log).inhalt() : Map.of();
        return new Geraet(fb.serial, us, v, inhalt);
    }

    /**
     * Lines of "getvar all". abl sends "name:value" without a blank (slot-unbootable:a:no, product:sdm845) and
     * "name: value" for partition sizes (partition-size:linux: 0x...); the installer image sends "name: value".
     * With ": " the name ends there, otherwise at the last ":". abl names the slot variables slot-<x>:<s>; they are
     * also stored as slot-<x>:_<s>.
     */
    static Map<String, String> alle(List<String> zeilen) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String z : zeilen) {
            if (!z.startsWith("(bootloader)")) continue;
            String t = z.substring(12).trim();
            int i = t.indexOf(": ");
            String k, w;
            if (i > 0) {
                k = t.substring(0, i);
                w = t.substring(i + 2).trim();
            } else {
                i = t.lastIndexOf(':');
                if (i <= 0) continue;
                k = t.substring(0, i);
                w = t.substring(i + 1).trim();
            }
            m.put(k, w);
            if (k.matches("slot-[a-z-]+:[ab]")) m.put(k.replaceFirst(":([ab])$", ":_$1"), w);
        }
        return m;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // checks
    // ---------------------------------------------------------------------------------------------------------------

    /** Slot state of abl: bootable, successful, retry count. */
    static String slotText(Geraet g, String s) {
        String un = g.var("slot-unbootable:_" + s), ok = g.var("slot-successful:_" + s), rc = g.var("slot-retry-count:_" + s);
        return (un.equalsIgnoreCase("yes") ? "not bootable" : un.isEmpty() ? "?" : "bootable")
                + (ok.equalsIgnoreCase("yes") ? ", successful" : ok.isEmpty() ? "" : ", not successful")
                + (rc.isEmpty() ? "" : ", tries " + rc);
    }

    static boolean slotUnstartbar(Geraet g, String s) { return g.var("slot-unbootable:_" + s).equalsIgnoreCase("yes"); }

    static List<String> beschreibung(Geraet g) {
        List<String> l = new ArrayList<>();
        l.add("Phone " + g.serial() + ": " + (g.userspace() ? "installer image (" + g.inhalt().getOrDefault("installer", "?") + ")" : "bootloader"));
        if (!g.userspace()) {
            l.add("  Model: " + g.var("product") + " " + g.var("variant"));
            l.add("  Bootloader: " + (g.entsperrt() ? "unlocked" : "locked"));
            l.add("  Slots: active " + g.aktiverSlot() + "; a " + slotText(g, "a") + "; b " + slotText(g, "b"));
            String ak = g.akku();
            if (!ak.isEmpty()) l.add("  Battery: " + ak);
        } else {
            for (var e : g.inhalt().entrySet()) l.add("  " + e.getKey() + ": " + e.getValue());
        }
        return l;
    }

    static List<String> pruefeBootloader(Geraet g) {
        List<String> ab = new ArrayList<>();
        if (!PRODUKTE.contains(g.var("product"))) ab.add("model is " + g.var("product") + ", expected " + String.join(" or ", PRODUKTE));
        if (!g.entsperrt()) ab.add("bootloader locked (command unlock; erases userdata)");
        if (!g.var("slot-count").equals("2")) ab.add("slot-count is " + g.var("slot-count") + ", expected 2");
        if (Ablauf.anderer(g.aktiverSlot()) == null) ab.add("active slot unknown (current-slot " + g.var("current-slot") + ")");
        String mv = g.var("battery-voltage").trim();
        if (mv.matches("[0-9]{4}") && Integer.parseInt(mv) < MIN_AKKU_MV)
            ab.add("battery " + mv + " mV: charge the phone first (at least " + MIN_AKKU_MV + " mV)");
        return ab;
    }

    static void pruefeDateien(Auftrag a) throws IOException {
        Ablauf.pruefeAbbilder(a);
        if (a.androidGib != null && (a.androidGib < 1 || a.androidGib > 100)) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--android-gib 1 to 100");
        if (!a.neu() && (a.sauber || a.androidGib != null || a.ohneAndroid))
            throw new Ablauf.Abbruch(Ablauf.AUFRUF, "repair changes neither partitions nor the root file system (--clean, --android-gib: install)");
        if (a.neu()) Ablauf.einstellungen(a, "", List.of());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // plan
    // ---------------------------------------------------------------------------------------------------------------

    static List<String> schritte(Auftrag a) {
        List<String> l = new ArrayList<>();
        l.add("Start the installer image");
        l.add("Check");
        if (a.neu()) l.add("Backup");
        if (a.firmwareKopieren) l.add(S_FIRMWARE);
        if (a.neu()) {
            l.add("Partition table");
            l.add("Transfer the root file system");
            if (Ablauf.hatEinstellungen(a)) l.add("Settings");
        }
        l.add(S_DTBO);
        l.add("Write the boot image");
        l.add("Restart");
        if (Aktualisierung.noetig(a)) l.add("Update through this PC");
        return l;
    }

    static List<String> plan(Auftrag a) {
        List<String> p = new ArrayList<>();
        String s = a.slot, o = Ablauf.anderer(s);
        p.add((a.neu() ? "Installation" : "Repair") + " on slot " + s + " (slot " + o + " is not written, an Android there stays)");
        p.add("Start the installer image from memory (fastboot boot), at the end boot_" + s + " <- " + (a.tuxling != null ? "the boot image of " + a.tuxling.getFileName() : a.boot.getFileName()));
        p.add("dtbo_" + s + " is emptied when it holds Android overlays");
        p.add(a.firmwareKopieren ? "Firmware: copy the partitions that differ from slot " + o + " to slot " + s
                : "Firmware: not written (check of a against b reported only)");
        if (a.neu()) {
            if (a.ohneAndroid) p.add("Partitions: userdata 1 GiB (Android no longer usable), the rest for tuxling");
            else if (a.androidGib != null) p.add("Partitions: userdata (Android) " + a.androidGib + " GiB, the rest for tuxling");
            else p.add("Partitions: unchanged (the partition linux must exist)");
            p.add("Root file system: " + (a.tuxling != null ? "from " + a.tuxling.getFileName() : a.rootfs.getFileName()) + (a.sauber ? ", new file system (everything in linux erased)"
                    : ", user data stays (/home, /root, SSH host keys, networks, Bluetooth, vigil)"));
            p.add("before: backup of the calibration and radio data of this phone to " + sicherungsOrdner(a));
            if (!a.ohneSicherung) p.add("before: backup of the old root file system as tar.gz to " + sicherungsOrdner(a));
            p.addAll(Ablauf.planUpdate(a));
        }
        return p;
    }

    static List<String> warnungen(Auftrag a, Geraet g) {
        List<String> w = new ArrayList<>();
        if (a.neu() && a.userdataBytes() >= 0)
            w.add("If the size of userdata changes, Android starts with empty storage (userdata is erased)");
        if (a.neu() && a.sauber) w.add("--clean: the file system in linux is created anew, all data in it is gone");
        if (a.lage.slots != null) {
            if (SlotLeser.androidGehtVerloren(a.lage.slots, a.slot) || SlotLeser.neueresGehtVerloren(a.lage.slots, a.slot))
                w.addAll(SlotLeser.urteil(a.lage.slots, a.slot));
        } else if (g != null && !g.userspace() && g.aktiverSlot().equals(a.slot)
                && !g.var("slot-successful:_" + Ablauf.anderer(a.slot)).equalsIgnoreCase("yes"))
            w.add("Slot " + a.slot + " is active and the other one is not marked as started successfully: if Android is on slot " + a.slot
                    + ", it is gone afterwards");
        w.add("Android: turn off automatic system updates, an update writes to slot " + a.slot + " and overwrites tuxling");
        return w;
    }

    /**
     * Data of this one phone (sensor and WiFi calibration, IMEI and radio data, serial data of OnePlus): in no stock
     * package. The installer writes none of them; the copy is for the case that the storage gets damaged.
     */
    static final List<String> GERAETEDATEN = List.of("persist", "modemst1", "modemst2", "fsg", "fsc", "devinfo", "config", "frp",
            "param", "misc", "oem_dycnvbk", "oem_stanvbk", "sec", "ssd", "keystore", "cdt");

    static Path sicherungsOrdner(Auftrag a) { return a.sicherung != null ? a.sicherung : a.arbeit.resolve("backups"); }

    // ---------------------------------------------------------------------------------------------------------------
    // run
    // ---------------------------------------------------------------------------------------------------------------

    static void lauf(Auftrag a, Meldung log, Ablauf.Rueckfrage r, Ablauf.Schritte anzeige) throws IOException {
        List<String> titel = schritte(a);
        Ablauf.Schritte st = (n, z) -> {
            if (n < titel.size()) a.lage.schritt(titel.get(n), z);
            anzeige.schritt(n, z);
        };
        beginne(a);
        pruefeDateien(a);
        String serial = Ablauf.serial(a);
        Fastboot fb = new Fastboot(a.fastboot, serial, log);
        log.info("Phone " + serial + " (OnePlus 6), tuxling-installer " + Ablauf.version());
        Geraet g = geraet(fb, a.arbeit, log), lader = g.userspace() ? null : g;
        for (String x : beschreibung(g)) log.info(x);
        a.lage.modus = g.userspace() ? "installer image" : "bootloader";
        if (lader != null) {
            if (a.lage.vorher == null) a.lage.vorher = g.aktiverSlot();
            List<String> ab = pruefeBootloader(g);
            if (!ab.isEmpty()) throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "check failed: " + String.join("; ", ab));
            if (a.slot == null && a.firmwareKopieren)
                for (String s : List.of("a", "b")) if (slotUnstartbar(g, s) && !slotUnstartbar(g, Ablauf.anderer(s))) a.slot = s;
            if (a.firmwareKopieren) pruefeStartbar(lader, a);
            // abl knows the partitions of the table: without "linux" it is the stock table
            if (a.neu() && a.userdataBytes() < 0 && fb.getvar("partition-size:linux").isEmpty())
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, "no partition linux (stock table): make room for tuxling with --android-gib N or --no-android");
        } else if (a.firmwareKopieren) {
            throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--copy-firmware only from the bootloader (its slot state decides)");
        }
        Dateien.Teile teile = Dateien.teile(a, log);
        // the checksum of the archive before the first start: a damaged download must not stop a run half way
        if (a.neu() && teile.paket() != null) teile.paket().pruefe(TuxlingPaket.ROOTFS, log);
        Telefon t = new Telefon(fb, a.arbeit.resolve("uebertragung"), log);
        String gewuenscht = a.slot;
        if (a.slot == null || lader != null && firmwareFehlt(lader, a) && !a.firmwareKopieren) {
            // the content of the slots decides; only the installer image can read it
            a.slot = null;
            if (lader != null) starteInstallerImage(fb, g, teile.installer(), a, log);
            pruefeModell(t.inhalt());
            if (a.lage.slots == null) a.lage.slots = SlotLeser.beide(SlotLeser.telefon(t, log), log);
            g = geraet(fb, a.arbeit, log);
            a.slot = gewuenscht != null ? gewuenscht : SlotLeser.vorschlag(a.lage.slots, g.var("current-slot"));
            log.info("Target slot: " + a.slot + (gewuenscht != null ? "" : " (choose another one with --slot)"));
            if (lader != null) pruefeStartbar(lader, a);
        }
        beginne(a);
        if (!a.ja && (r == null || !r.bestaetigen(plan(a), warnungen(a, lader))))
            throw new Ablauf.Abbruch(Ablauf.NICHT_BESTAETIGT, "not confirmed, nothing written");
        int nr = 0;
        st.schritt(nr, "running");
        if (!g.userspace()) {
            starteInstallerImage(fb, g, teile.installer(), a, log);
        } else if (!g.var("current-slot").equals(a.slot) || a.lage.unstartbar.contains(a.slot)) {
            log.info("the installer image runs on slot " + g.var("current-slot") + ", tuxling goes to slot " + a.slot
                    + (a.lage.unstartbar.contains(a.slot) ? " (marked as not bootable, made active again)" : "") + ": started again there");
            lader = Ablauf.zumBootloader(fb, a, log);
            if (a.lage.vorher == null) a.lage.vorher = lader.aktiverSlot();
            pruefeStartbar(lader, a);
            starteInstallerImage(fb, lader, teile.installer(), a, log);
        } else {
            log.info("the installer image runs already on slot " + a.slot);
        }
        st.schritt(nr++, "ok");
        installiereImImage(a, teile, t, log, r, st, nr);
    }

    /**
     * The bootloader calls the target slot not bootable and no Linux is on it: its firmware may be missing. With Linux
     * it is there; "Start Android" or failed starts set the mark, and set-active removes it.
     */
    static boolean firmwareFehlt(Geraet lader, Auftrag a) {
        return a.slot != null && slotUnstartbar(lader, a.slot)
                && (a.lage.slots == null || a.lage.slots.get(a.slot).art() != SlotLeser.Art.LINUX);
    }

    /** The target slot needs its firmware (--copy-firmware). */
    static void pruefeStartbar(Geraet lader, Auftrag a) throws IOException {
        boolean un = a.slot != null && slotUnstartbar(lader, a.slot);
        if (firmwareFehlt(lader, a) && !a.firmwareKopieren)
            throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "the bootloader reports slot " + a.slot + " as not bootable (" + slotText(lader, a.slot)
                    + "); copy the firmware from slot " + Ablauf.anderer(a.slot) + ": --copy-firmware");
        if (!un && a.firmwareKopieren)
            throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--copy-firmware only when the bootloader reports the target slot as not bootable (a "
                    + slotText(lader, "a") + "; b " + slotText(lader, "b") + ")");
    }

    /** Fixed values of the state report. */
    static void beginne(Auftrag a) {
        a.lage.ausRam = true;
        a.lage.slot = a.slot;
        a.lage.android = Ablauf.anderer(a.slot);
    }

    /**
     * The slot to go back to Android: the one that was active before the run as long as nothing of the target slot was
     * written, afterwards the other one.
     */
    static String androidSlot(Lage l) { return l.vorher != null && !l.slotGeaendert() ? l.vorher : l.android; }

    /**
     * Asks the bootloader to unlock: it accepts only with "OEM unlocking" enabled in the developer options of Android
     * and asks on the display of the phone (volume keys, power button); the phone then erases userdata and restarts.
     */
    static List<String> entsperre(Fastboot fb) throws IOException {
        try {
            return fb.pruefe(120, false, "flashing", "unlock");
        } catch (Fastboot.Abgelehnt e) {
            throw new Ablauf.Abbruch(Ablauf.TELEFON, "the bootloader refuses to unlock: " + e.getMessage()
                    + " (Android: Settings, About phone, tap the build number 7 times; then System, Developer options, OEM unlocking)");
        }
    }

    /**
     * An installer image that runs already but is not the chosen one is replaced by a restart into the bootloader and
     * a start from memory; writes nothing. Returns whether it was replaced.
     */
    static boolean ersetzeAnderesImage(Fastboot fb, Geraet g, Path image, Auftrag a, Meldung log) throws IOException {
        String s = g.var("current-slot"), laeuft = g.inhalt().getOrDefault("installer", "");
        String gewaehlt = image == null ? "" : Dateien.installerFassung(image);
        if (image == null || (a.slot == null || s.equals(a.slot)) && (gewaehlt.isEmpty() || gewaehlt.equals(laeuft))) return false;
        log.info("the phone runs the installer image " + (laeuft.isEmpty() ? "unknown" : laeuft) + " on slot " + s
                + ", chosen is " + gewaehlt + (a.slot == null ? "" : " on slot " + a.slot) + ": it is replaced");
        starteInstallerImage(fb, Ablauf.zumBootloader(fb, a, log), image, a, log);
        return true;
    }

    /**
     * In the bootloader: installer image from RAM, wait for it. The target slot (a.slot) is made active first; without
     * a target the image runs on the active slot, to read.
     */
    static void starteInstallerImage(Fastboot fb, Geraet g, Path image, Auftrag a, Meldung log) throws IOException {
        if (image == null) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--installer-image missing (the phone is in the bootloader)");
        String ziel = a.slot;
        for (String s : List.of("a", "b")) if (slotUnstartbar(g, s)) a.lage.unstartbar.add(s);
        if (ziel != null && (!ziel.equals(g.aktiverSlot()) || slotUnstartbar(g, ziel))) {
            if (a.lage.slots == null) {
                // the model shows only in the installer image: check it before set-active, the first write in abl
                log.info("check the model: start the installer image on the active slot " + g.aktiverSlot() + " (read only)");
                bootUndWarte(fb, image, a, log);
                pruefeModell(new Telefon(fb, a.arbeit.resolve("uebertragung"), log).inhalt());
                neuInDenLader(fb, a);
            }
            log.info("activate slot " + ziel + " (active before: " + g.aktiverSlot() + ", slot " + ziel + " " + slotText(g, ziel) + ")");
            fb.setActive(ziel);
            a.lage.unstartbar.remove(ziel);
            // the bootloader of the new slot starts the image
            neuInDenLader(fb, a);
        }
        bootUndWarte(fb, image, a, log);
        String s = fb.getvar("current-slot").orElse("?");
        if (ziel != null && !s.equals(ziel))
            throw new Ablauf.Abbruch(Ablauf.TELEFON, "the installer image runs on slot " + s + " instead of " + ziel);
        log.info("the installer image runs (slot " + s + ")");
    }

    private static void neuInDenLader(Fastboot fb, Auftrag a) throws IOException {
        fb.rebootBootloader();
        Ablauf.pause(5);
        fb.warte(false, a.warteSekunden);
    }

    static void bootUndWarte(Fastboot fb, Path image, Auftrag a, Meldung log) throws IOException {
        log.status("Starting the installer image from memory …", 0, 0);
        log.info("start the installer image (fastboot boot " + image.getFileName() + ", no partition is written)");
        fb.pruefe(300, true, "boot", image.toString());
        Ablauf.pause(5);
        log.info("waiting for the installer image (at most " + a.warteSekunden + " s)");
        String text = "Waiting for the installer image to start (usually 15 to 30 s)";
        try {
            fb.warte(true, Math.min(25, a.warteSekunden), text, log);
        } catch (IOException e) {
            // abl says OKAY before it tries: when it cannot start the image, it stays in fastboot mode and refuses the next one
            if (Fastboot.geraete(a.fastboot).contains(fb.serial) && !fb.istUserspace()) {
                neuInDenLader(fb, a);
                throw new Ablauf.Abbruch(Ablauf.TELEFON, "the bootloader took the installer image, but did not start it (nothing written)."
                        + " The bootloader was restarted, try again; if it happens again, this image does not fit the phone");
            }
            fb.warte(true, a.warteSekunden, text, log);
        }
        a.lage.modus = "installer image";
    }

    /**
     * abl names the model on the command line (androidboot.project_codename, project_name), the installer image
     * reports it in "oem inhalt". getvar product of abl is sdm845 on the OnePlus 6 and 6T alike.
     */
    static void pruefeModell(Map<String, String> inhalt) throws IOException {
        String c = inhalt.getOrDefault("device.codename", ""), p = inhalt.getOrDefault("device.project", "");
        if (!c.equals(CODENAME) || !p.equals(PROJEKT))
            throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "model according to the bootloader: " + (c.isEmpty() ? "unknown" : c)
                    + (p.isEmpty() ? "" : " (project " + p + ")") + ", expected " + CODENAME + " (project " + PROJEKT
                    + ", OnePlus 6); nothing written");
    }

    /** Everything after the start of the installer image. */
    static void installiereImImage(Auftrag a, Dateien.Teile teile, Telefon t, Meldung log, Ablauf.Rueckfrage r, Ablauf.Schritte st, int nr) throws IOException {
        Path tmp = Files.createTempDirectory(Files.createDirectories(a.arbeit), "lauf-");
        try {
            // ---- checks before the first write
            st.schritt(nr, "running");
            Map<String, String> inhalt = t.inhalt();
            pruefeModell(inhalt);
            log.info("Content: table " + inhalt.getOrDefault("gpt.layout", "?") + ", partition linux "
                    + inhalt.getOrDefault("rootfs.partition", "?") + ", root file system " + inhalt.getOrDefault("rootfs.version", "?")
                    + ", dtbo_" + a.slot + " " + inhalt.getOrDefault("dtbo_" + a.slot, "?"));
            if (a.lage.slots == null) a.lage.slots = SlotLeser.beide(SlotLeser.telefon(t, log), log);
            for (String x : SlotLeser.urteil(a.lage.slots, a.slot)) log.info(x);
            if (SlotLeser.androidGehtVerloren(a.lage.slots, a.slot) && !a.androidErsetzen && !a.ohneAndroid && !a.lage.slotGeaendert())
                throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "the only Android that can start is on slot " + a.slot + " and would be lost: --replace-android"
                        + " to go on (nothing written)");
            Map<String, String> fw = Telefon.schluessel(t.fb.oem(900, "firmware"));
            List<String> anders = new ArrayList<>();
            for (var e : fw.entrySet())
                if (e.getKey().startsWith("fw.") && e.getValue().equals("different")) anders.add(e.getKey().substring(3));
            log.info("Firmware a against b: " + fw.getOrDefault("fw.same", "?") + " same, " + fw.getOrDefault("fw.different", "?")
                    + " different" + (anders.isEmpty() ? "" : " (" + String.join(", ", anders) + ")"));
            if (!anders.isEmpty() && !a.firmwareKopieren)
                log.warnung("firmware of slot a and b differs: " + String.join(", ", anders) + " (reported only, nothing written)");
            String akku = inhalt.getOrDefault("battery.percent", "");
            if (akku.matches("\\d+") && Integer.parseInt(akku) < MIN_AKKU)
                throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "battery " + akku + " %: charge to at least " + MIN_AKKU + " % before writing");
            String layout = inhalt.getOrDefault("gpt.layout", "?");
            long userdata = -1;
            boolean sauber = a.sauber;
            if (a.neu()) {
                if (layout.equals("other"))
                    throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "partition table neither stock nor tuxling (something else lies behind userdata); nothing written");
                if (!layout.equals("stock") && !layout.equals("linux"))
                    throw new Ablauf.Abbruch(Ablauf.TELEFON, "partition table not readable (" + layout + ")");
                long ist = Long.parseLong(inhalt.getOrDefault("gpt.userdata_bytes", "-1"));
                long max = Long.parseLong(inhalt.getOrDefault("gpt.max_userdata_bytes", "0"));
                userdata = a.userdataBytes();
                if (layout.equals("stock") && userdata < 0)
                    throw new Ablauf.Abbruch(Ablauf.AUFRUF, "stock table (userdata up to the end): make room for tuxling with --android-gib N or --no-android");
                if (userdata >= 0) {
                    if (userdata > max) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "less than " + Hilfe.groesse(MIN_LINUX) + " would be left for tuxling"
                            + " (userdata at most " + Hilfe.groesse(max) + ")");
                    if (layout.equals("linux") && passt(ist, userdata)) {
                        log.info("userdata has " + Hilfe.groesse(userdata) + " already, the table stays");
                        userdata = -1;
                    } else if (layout.equals("linux") && !sauber) {
                        throw new Ablauf.Abbruch(Ablauf.AUFRUF, "the partition linux would get a new start and lose its file system:"
                                + " only with --clean (backed up before unless --no-backup)");
                    }
                }
                if (userdata >= 0) sauber = true;
            }
            List<Aktualisierung.Deb> debs = a.neu() ? Aktualisierung.debs(a.debs, log) : List.of();
            String einstellungen = a.neu() && Ablauf.hatEinstellungen(a) ? Ablauf.einstellungen(a, t.fb.serial, debs, inhalt, log) : null;
            st.schritt(nr++, "ok");

            // ---- backup: device data always, the old root file system unless --no-backup
            if (a.neu()) {
                st.schritt(nr, "running");
                sichere(a, t, !a.ohneSicherung && hatRootfs(inhalt), log);
                st.schritt(nr++, "ok");
            }
            // ---- firmware of the other slot (only with --copy-firmware, target slot not bootable)
            if (a.firmwareKopieren) {
                st.schritt(nr, "running");
                if (anders.isEmpty()) {
                    log.info("firmware of a and b is the same, nothing to copy");
                } else {
                    List<String> p = new ArrayList<>();
                    for (String n : anders) p.add(n + "_" + Ablauf.anderer(a.slot) + " -> " + n + "_" + a.slot);
                    if (!a.ja && (r == null || !r.bestaetigen(p, List.of("firmware partitions of slot " + a.slot + " are overwritten"))))
                        throw new Ablauf.Abbruch(Ablauf.NICHT_BESTAETIGT, "firmware not confirmed; up to here only a backup was made");
                    for (String n : anders) {
                        log.info(n + "_" + Ablauf.anderer(a.slot) + " -> " + n + "_" + a.slot);
                        for (String z : t.fb.oem(900, "firmware-kopieren", n)) log.info("  " + z);
                    }
                }
                st.schritt(nr++, "ok");
            }
            if (a.neu()) {
                // ---- partition table, file system
                st.schritt(nr, "running");
                if (userdata >= 0) {
                    log.info("partition table: userdata " + Hilfe.groesse(userdata) + ", the rest linux");
                    a.lage.userdataAlt = true;
                    for (String z : t.fb.oem(300, "gpt", Long.toString(userdata))) log.info("  " + z);
                }
                // a.lage.userdataAlt without a new size: an earlier attempt of this order stopped before the erase
                if (a.lage.userdataAlt) {
                    // abl reads the new table only after a restart; userdata (old file system, now cut) is erased
                    // there, then the installer image starts again and sees the partition linux
                    log.info("bootloader: erase userdata (new size), then start the installer image again");
                    t.fb.rebootBootloader();
                    Ablauf.pause(5);
                    t.fb.warte(false, a.warteSekunden);
                    loescheUserdata(t.fb, log);
                    a.lage.userdataAlt = false;
                    Geraet g = geraet(t.fb, a.arbeit, log);
                    starteInstallerImage(t.fb, g, teile.installer(), a, log);
                    inhalt = t.inhalt();
                    if (userdata >= 0 && !passt(Long.parseLong(inhalt.getOrDefault("gpt.userdata_bytes", "-1")), userdata) || !"linux".equals(inhalt.get("gpt.layout")))
                        throw new Ablauf.Abbruch(Ablauf.TELEFON, "partition table after the restart: " + inhalt.get("gpt.layout") + ", userdata "
                                + inhalt.get("gpt.userdata_bytes") + " bytes instead of " + userdata);
                }
                if (inhalt.getOrDefault("rootfs.partition", "missing").equals("missing"))
                    throw new Ablauf.Abbruch(Ablauf.TELEFON, "no partition linux visible");
                if (sauber || inhalt.getOrDefault("rootfs.version", "").equals("no-filesystem")) {
                    for (String z : t.fb.oem(900, "dateisystem")) log.info("  " + z);
                }
                st.schritt(nr++, "ok");
                // ---- root file system, packages, settings
                st.schritt(nr, "running");
                String sha = teile.rootfsSha256() != null ? teile.rootfsSha256() : teile.rootfs().sha256(log, "Checksum root file system");
                for (String z : t.strom("rootfs", teile.rootfs(), sha, "Root file system")) log.info("  " + z);
                st.schritt(nr++, "ok");
                if (einstellungen != null) {
                    st.schritt(nr, "running");
                    if (!einstellungen.isEmpty()) for (String z : t.einstellungen(einstellungen)) log.info("  " + z);
                    st.schritt(nr++, "ok");
                }
            } else {
                String stand = inhalt.getOrDefault("rootfs.version", "");
                if (stand.isEmpty() || stand.equals("empty") || stand.equals("no-filesystem") || stand.startsWith("foreign"))
                    log.warnung("no tuxling root file system in the partition linux (" + stand + "): repair writes only dtbo_" + a.slot + " and boot_" + a.slot);
            }
            // also after an earlier run that left userdata erased
            legeAndroidDatenAn(t, inhalt, log);
            // ---- dtbo, boot image, end
            st.schritt(nr, "running");
            for (String z : t.fb.oem(120, "dtbo-leeren")) log.info("  " + z);
            st.schritt(nr++, "ok");
            st.schritt(nr, "running");
            log.info("boot_" + a.slot + " <- " + teile.boot().getFileName());
            t.flash("boot_" + a.slot, teile.boot());
            st.schritt(nr++, "ok");
            st.schritt(nr, "running");
            try {
                Path pt = a.arbeit.resolve("phone-log-" + Ablauf.zeit() + ".txt");
                t.protokoll(pt);
                log.info("Log of the phone: " + pt);
            } catch (IOException e) {
                log.warnung("log of the phone not fetched: " + e.getMessage());
            }
            t.fb.reboot();
            st.schritt(nr++, "ok");
            a.lage.modus = "tuxling";
            log.info("Written. The phone starts tuxling on slot " + a.slot + "; the first start fetches the firmware from the Android partitions"
                    + " and restarts once. The display can stay dark for up to two minutes, leave the cable connected.");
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

    /** enchilada-gpt ends userdata where linux starts, on the next MiB boundary: up to 1 MiB more than asked for. */
    static boolean passt(long ist, long gewuenscht) { return ist >= gewuenscht && ist < gewuenscht + (1L << 20); }

    /**
     * Creates the file system of an erased userdata: OxygenOS does not do it and would not start. An installer image
     * without this command (no android.data in its content) is named, nothing is written then.
     */
    static void legeAndroidDatenAn(Telefon t, Map<String, String> inhalt, Meldung log) throws IOException {
        String d = inhalt.getOrDefault("android.data", "");
        if (d.equals("empty")) for (String z : t.fb.oem(600, "android-daten")) log.info("  " + z);
        else if (d.isEmpty()) log.warnung("this installer image cannot create the storage of Android: if userdata was erased, Android does not start");
        else if (d.equals("other")) log.warnung("userdata holds no ext4 of Android and is not empty, it stays as it is");
    }

    /**
     * Back to Android after a changed partition table: erase userdata, create its file system in the installer image
     * (on the active slot: it starts only on a slot with an empty dtbo), back into the bootloader.
     */
    static void leereAndroidDaten(Fastboot fb, Geraet g, Auftrag a, Meldung log) throws IOException {
        Path image = a.tuxling == null && a.installerImage == null ? null : Dateien.teile(a, log).installer();
        if (image == null)
            throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--erase-userdata needs the installer image, it creates the storage of Android:"
                    + " --tuxling or --installer-image (nothing erased)");
        String ziel = a.slot;
        a.slot = null;
        try {
            // model and commands of the image are checked before the erase
            starteInstallerImage(fb, g, image, a, log);
            Telefon t = new Telefon(fb, a.arbeit.resolve("uebertragung"), log);
            Map<String, String> inhalt = t.inhalt();
            pruefeModell(inhalt);
            if (!inhalt.containsKey("android.data"))
                throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "this installer image cannot create the storage of Android, take a newer one (nothing erased)");
            neuInDenLader(fb, a);
            loescheUserdata(fb, log);
            starteInstallerImage(fb, g, image, a, log);
            legeAndroidDatenAn(t, t.inhalt(), log);
            neuInDenLader(fb, a);
            a.lage.userdataAlt = false;
        } finally {
            a.slot = ziel;
        }
    }

    /** In the bootloader after a change of the table: the old userdata file system is cut. */
    static void loescheUserdata(Fastboot fb, Meldung log) throws IOException {
        log.info("bootloader: erase userdata");
        fb.erase("userdata");
        if (fb.getvar("partition-size:metadata").isPresent()) {
            log.info("bootloader: erase metadata");
            fb.erase("metadata");
        }
    }

    /** Is a root file system in the partition linux? (oem inhalt) */
    static boolean hatRootfs(Map<String, String> inhalt) {
        return !List.of("", "empty", "no-filesystem").contains(inhalt.getOrDefault("rootfs.version", ""));
    }

    /**
     * Backup into <backup>/<serial>/: GERAETEDATEN as <partition>-<sha256>.img, with rootfs also the root file system
     * of the partition linux as rootfs-<sha256>.tar.gz; every content once, checked against the checksum of the phone.
     * The run folder <time> holds only SHA256SUMS with references (../<file>). Any failure stops the run.
     */
    static Path sichere(Auftrag a, Telefon t, boolean rootfs, Meldung log) throws IOException {
        Path ordner = Files.createDirectories(sicherungsOrdner(a).resolve(t.fb.serial.replaceAll("[^0-9A-Za-z._-]", "_")));
        log.info("Backup of the data of this phone" + (rootfs ? " and of the root file system" : "") + " to " + ordner);
        StringBuilder sums = new StringBuilder();
        List<String> fehlt = new ArrayList<>();
        int nr = 0;
        for (String p : GERAETEDATEN) {
            log.status("Backup " + p, ++nr, GERAETEDATEN.size());
            if (t.fb.getvar("partition-size:" + p).isPresent()) sums.append(Ablauf.sicherePartition(ordner, t, p, log));
            else if (p.equals("persist")) throw new IOException("backup: partition persist not found");
            else fehlt.add(p);
        }
        if (!fehlt.isEmpty()) log.info("not on this phone: " + String.join(", ", fehlt));
        if (rootfs) sums.append(Ablauf.sichereRootfs(ordner, t, log));
        Path d = Files.createDirectories(ordner.resolve(Ablauf.zeit()));
        Files.writeString(d.resolve("SHA256SUMS"), sums);
        log.info("Backup: " + d);
        return d;
    }
}
