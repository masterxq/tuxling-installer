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
 * Runs for the OnePlus 6 (enchilada, SDM845). tuxling always lives on slot a; slot b (Android) is never written. The
 * bootloader (abl) can start an image from RAM ("fastboot boot"), so the installer image is never flashed: boot_a
 * keeps whatever it has until our boot image is written at the end. In the bootloader only getvar, set-active a,
 * boot and (after a change of the partition table) erase userdata are used; everything else runs in the installer
 * image (tuxling repo, rootfs/devices/enchilada/installer).
 *
 * The root file system lives in the partition "linux" behind userdata (same LU). A stock phone has userdata up to the
 * end of the LU; the installer image shrinks it (--android-gib) and appends "linux". Firmware partitions are not
 * written: Mobian takes the firmware files from the partitions of slot a at the first start (droid-juicer). Only when
 * the bootloader reports slot a as not bootable, --firmware-kopieren copies the partitions that differ from b to a.
 * dtbo_a is emptied: abl applies the overlays of a non-empty dtbo to the device tree of the boot image, and the
 * Android overlays do not fit the mainline device tree.
 */
final class Enchilada {
    static final String MODELL = "enchilada";
    static final String SLOT = "a";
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
            l.add("  tuxling is always on slot a, Android on slot b");
        } else {
            for (var e : g.inhalt().entrySet()) l.add("  " + e.getKey() + ": " + e.getValue());
        }
        return l;
    }

    static List<String> pruefeBootloader(Geraet g) {
        List<String> ab = new ArrayList<>();
        if (!PRODUKTE.contains(g.var("product"))) ab.add("model is " + g.var("product") + ", expected " + String.join(" or ", PRODUKTE));
        if (!g.entsperrt()) ab.add("bootloader locked (fastboot flashing unlock, erases userdata)");
        if (!g.var("slot-count").equals("2")) ab.add("slot-count is " + g.var("slot-count") + ", expected 2");
        if (Ablauf.anderer(g.aktiverSlot()) == null) ab.add("active slot unknown (current-slot " + g.var("current-slot") + ")");
        return ab;
    }

    static void pruefeDateien(Auftrag a) throws IOException {
        if (a.slot != null && !a.slot.equals(SLOT))
            throw new Ablauf.Abbruch(Ablauf.AUFRUF, "OnePlus 6: tuxling is always on slot a, slot b is never written");
        if (a.boot == null) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--boot missing (boot image of tuxling for enchilada)");
        BootImage b = new BootImage(Files.readAllBytes(a.boot));
        List<String> cmd = List.of(b.cmdline().split(" "));
        if (b.version != 0) throw new Ablauf.Abbruch(Ablauf.AUFRUF, a.boot + ": boot image header v" + b.version + ", expected v0");
        if (cmd.contains(INSTALLER)) throw new Ablauf.Abbruch(Ablauf.AUFRUF, a.boot + " is the installer image");
        if (!cmd.contains("mobile.model=enchilada"))
            throw new Ablauf.Abbruch(Ablauf.AUFRUF, a.boot + ": not a boot image for enchilada (mobile.model=enchilada missing)");
        if (a.installerImage != null) {
            BootImage i = new BootImage(Files.readAllBytes(a.installerImage));
            if (!List.of(i.cmdline().split(" ")).contains(INSTALLER))
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, a.installerImage + " is not an installer image for enchilada (" + INSTALLER + " missing)");
        }
        if (a.neu() && a.rootfs == null) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--rootfs missing (root file system archive)");
        if (a.neu() && !Files.isRegularFile(a.rootfs)) throw new Ablauf.Abbruch(Ablauf.AUFRUF, a.rootfs + " missing");
        if (a.debs != null && !Files.isDirectory(a.debs)) throw new Ablauf.Abbruch(Ablauf.AUFRUF, a.debs + " is not a folder");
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
        if (a.neu() && !a.ohneSicherung) l.add("Backup of the root file system");
        if (a.firmwareKopieren) l.add("Firmware b -> a");
        if (a.neu()) {
            l.add("Partition table");
            l.add("Transfer the root file system");
            if (Ablauf.hatEinstellungen(a)) l.add("Settings");
        }
        l.add("Empty dtbo_a");
        l.add("Write the boot image");
        l.add("Restart");
        if (Aktualisierung.noetig(a)) l.add("Update through this PC");
        return l;
    }

    static List<String> plan(Auftrag a) {
        List<String> p = new ArrayList<>();
        p.add((a.neu() ? "Installation" : "Repair") + " on slot a (Android on slot b stays, slot b is not written)");
        p.add("Start the installer image from memory (fastboot boot), at the end boot_a <- " + a.boot.getFileName());
        p.add("dtbo_a is emptied when it holds Android overlays");
        p.add(a.firmwareKopieren ? "Firmware: copy the partitions that differ between a and b from b to a"
                : "Firmware: not written (check of a against b reported only)");
        if (a.neu()) {
            if (a.ohneAndroid) p.add("Partitions: userdata 1 GiB (Android no longer usable), the rest for tuxling");
            else if (a.androidGib != null) p.add("Partitions: userdata (Android) " + a.androidGib + " GiB, the rest for tuxling");
            else p.add("Partitions: unchanged (the partition linux must exist)");
            p.add("Root file system: " + a.rootfs.getFileName() + (a.sauber ? ", new file system (everything in linux erased)"
                    : ", user data stays (/home, /root, SSH host keys, networks, Bluetooth, vigil)"));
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
        if (g != null && !g.userspace() && g.aktiverSlot().equals("a") && !g.var("slot-successful:_b").equalsIgnoreCase("yes"))
            w.add("Slot a is active and slot b is not marked as started successfully: if Android is on slot a, it is gone afterwards");
        w.add("Android: turn off automatic system updates, an update writes to slot a and overwrites tuxling");
        return w;
    }

    static Path sicherungsOrdner(Auftrag a) { return a.sicherung != null ? a.sicherung : a.arbeit.resolve("backups"); }

    // ---------------------------------------------------------------------------------------------------------------
    // run
    // ---------------------------------------------------------------------------------------------------------------

    static void lauf(Auftrag a, Meldung log, Ablauf.Rueckfrage r, Ablauf.Schritte st) throws IOException {
        pruefeDateien(a);
        String serial = Ablauf.serial(a);
        Fastboot fb = new Fastboot(a.fastboot, serial, log);
        log.info("Phone " + serial + " (OnePlus 6), tuxling-installer " + Ablauf.version());
        Geraet g = geraet(fb, a.arbeit, log);
        for (String x : beschreibung(g)) log.info(x);
        if (!g.userspace()) {
            List<String> ab = pruefeBootloader(g);
            if (!ab.isEmpty()) throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "check failed: " + String.join("; ", ab));
            if (slotUnstartbar(g, SLOT) && !a.firmwareKopieren)
                throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "the bootloader reports slot a as not bootable (" + slotText(g, SLOT)
                        + "); copy the firmware from slot b to a: --copy-firmware");
            if (!slotUnstartbar(g, SLOT) && a.firmwareKopieren)
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--copy-firmware only when the bootloader reports slot a as not bootable ("
                        + slotText(g, SLOT) + ")");
            // abl knows the partitions of the table: without "linux" it is the stock table
            if (a.neu() && a.userdataBytes() < 0 && fb.getvar("partition-size:linux").isEmpty())
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, "no partition linux (stock table): make room for tuxling with --android-gib N or --no-android");
        } else {
            String s = g.var("current-slot");
            if (!s.equals(SLOT))
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, "the installer image runs on slot " + s + ", tuxling belongs on slot a"
                        + " (back to the bootloader: fastboot -s " + serial + " reboot-bootloader)");
            if (a.firmwareKopieren)
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--copy-firmware only from the bootloader (its slot state decides)");
        }
        if (!a.ja && (r == null || !r.bestaetigen(plan(a), warnungen(a, g))))
            throw new Ablauf.Abbruch(Ablauf.NICHT_BESTAETIGT, "not confirmed, nothing written");
        int nr = 0;
        st.schritt(nr, "running");
        if (!g.userspace()) starteInstallerImage(fb, g, a, log);
        else log.info("the installer image runs already on slot a");
        st.schritt(nr++, "ok");
        installiereImImage(a, new Telefon(fb, a.arbeit.resolve("uebertragung"), log), log, r, st, nr);
    }

    /** In the bootloader: slot a active (only if it is not), installer image from RAM, wait for it. */
    static void starteInstallerImage(Fastboot fb, Geraet g, Auftrag a, Meldung log) throws IOException {
        if (a.installerImage == null) throw new Ablauf.Abbruch(Ablauf.AUFRUF, "--installer-image missing (the phone is in the bootloader)");
        if (!SLOT.equals(g.aktiverSlot()) || slotUnstartbar(g, SLOT)) {
            // the model shows only in the installer image: check it before set-active, the first write in abl
            log.info("check the model: start the installer image on the active slot " + g.aktiverSlot() + " (read only)");
            bootUndWarte(fb, a, log);
            pruefeModell(new Telefon(fb, a.arbeit.resolve("uebertragung"), log).inhalt());
            fb.rebootBootloader();
            Ablauf.pause(5);
            fb.warte(false, a.warteSekunden);
            log.info("activate slot a (active before: " + g.aktiverSlot() + ", slot a " + slotText(g, SLOT) + ")");
            fb.setActive(SLOT);
        }
        bootUndWarte(fb, a, log);
        String s = fb.getvar("current-slot").orElse("?");
        if (!s.equals(SLOT)) throw new Ablauf.Abbruch(Ablauf.TELEFON, "the installer image runs on slot " + s + " instead of a");
        log.info("the installer image runs (slot a)");
    }

    static void bootUndWarte(Fastboot fb, Auftrag a, Meldung log) throws IOException {
        log.info("start the installer image (fastboot boot " + a.installerImage.getFileName() + ", boot_a stays unchanged)");
        fb.pruefe(300, true, "boot", a.installerImage.toString());
        Ablauf.pause(5);
        log.info("waiting for the installer image (at most " + a.warteSekunden + " s)");
        fb.warte(true, a.warteSekunden);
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
    static void installiereImImage(Auftrag a, Telefon t, Meldung log, Ablauf.Rueckfrage r, Ablauf.Schritte st, int nr) throws IOException {
        Path tmp = Files.createTempDirectory(Files.createDirectories(a.arbeit), "lauf-");
        try {
            // ---- checks before the first write
            st.schritt(nr, "running");
            Map<String, String> inhalt = t.inhalt();
            pruefeModell(inhalt);
            log.info("Content: table " + inhalt.getOrDefault("gpt.layout", "?") + ", partition linux "
                    + inhalt.getOrDefault("rootfs.partition", "?") + ", root file system " + inhalt.getOrDefault("rootfs.version", "?")
                    + ", dtbo_a " + inhalt.getOrDefault("dtbo_a", "?"));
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
            String einstellungen = a.neu() && Ablauf.hatEinstellungen(a) ? Ablauf.einstellungen(a, t.fb.serial, debs) : null;
            st.schritt(nr++, "ok");

            // ---- backup of the old root file system
            if (a.neu() && !a.ohneSicherung) {
                st.schritt(nr, "running");
                String stand = inhalt.getOrDefault("rootfs.version", "");
                if (stand.isEmpty() || stand.equals("empty") || stand.equals("no-filesystem"))
                    log.info("no old root file system, no backup");
                else
                    sichereRootfs(a, t, log);
                st.schritt(nr++, "ok");
            }
            // ---- firmware b -> a (only with --firmware-kopieren, slot a not bootable)
            if (a.firmwareKopieren) {
                st.schritt(nr, "running");
                if (anders.isEmpty()) {
                    log.info("firmware of a and b is the same, nothing to copy");
                } else {
                    List<String> p = new ArrayList<>();
                    for (String n : anders) p.add(n + "_b -> " + n + "_a");
                    if (!a.ja && (r == null || !r.bestaetigen(p, List.of("firmware partitions of slot a are overwritten"))))
                        throw new Ablauf.Abbruch(Ablauf.NICHT_BESTAETIGT, "firmware not confirmed; up to here only a backup was made");
                    for (String n : anders) {
                        log.info(n + "_b -> " + n + "_a");
                        for (String z : t.fb.oem(900, "firmware-kopieren", n)) log.info("  " + z);
                    }
                }
                st.schritt(nr++, "ok");
            }
            boolean loeschen = false;
            if (a.neu()) {
                // ---- partition table, file system
                st.schritt(nr, "running");
                if (userdata >= 0) {
                    log.info("partition table: userdata " + Hilfe.groesse(userdata) + ", the rest linux");
                    for (String z : t.fb.oem(300, "gpt", Long.toString(userdata))) log.info("  " + z);
                    loeschen = true;
                    // abl reads the new table only after a restart; userdata (old file system, now cut) is erased
                    // there, then the installer image starts again and sees the partition linux
                    log.info("bootloader: erase userdata (new size), then start the installer image again");
                    t.fb.rebootBootloader();
                    Ablauf.pause(5);
                    t.fb.warte(false, a.warteSekunden);
                    loescheUserdata(t.fb, log);
                    loeschen = false;
                    Geraet g = geraet(t.fb, a.arbeit, log);
                    starteInstallerImage(t.fb, g, a, log);
                    inhalt = t.inhalt();
                    if (!passt(Long.parseLong(inhalt.getOrDefault("gpt.userdata_bytes", "-1")), userdata) || !"linux".equals(inhalt.get("gpt.layout")))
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
                String sha = Telefon.sha256(a.rootfs, log, "Checksum root file system");
                for (String z : t.strom("rootfs", a.rootfs, sha, "Root file system")) log.info("  " + z);
                st.schritt(nr++, "ok");
                if (einstellungen != null) {
                    st.schritt(nr, "running");
                    for (String z : t.einstellungen(einstellungen)) log.info("  " + z);
                    st.schritt(nr++, "ok");
                }
            } else {
                String stand = inhalt.getOrDefault("rootfs.version", "");
                if (stand.isEmpty() || stand.equals("empty") || stand.equals("no-filesystem") || stand.startsWith("foreign"))
                    log.warnung("no tuxling root file system in the partition linux (" + stand + "): repair writes only dtbo_a and boot_a");
            }
            // ---- dtbo, boot image, end
            st.schritt(nr, "running");
            for (String z : t.fb.oem(120, "dtbo-leeren")) log.info("  " + z);
            st.schritt(nr++, "ok");
            st.schritt(nr, "running");
            log.info("boot_a <- " + a.boot.getFileName());
            t.flash("boot_" + SLOT, a.boot);
            st.schritt(nr++, "ok");
            st.schritt(nr, "running");
            try {
                Path pt = a.arbeit.resolve("phone-log-" + Ablauf.zeit() + ".txt");
                t.protokoll(pt);
                log.info("Log of the phone: " + pt);
            } catch (IOException e) {
                log.warnung("log of the phone not fetched: " + e.getMessage());
            }
            if (loeschen) throw new IllegalStateException("userdata not erased");
            t.fb.reboot();
            st.schritt(nr++, "ok");
            log.info("Written. The phone starts tuxling on slot a; the first start fetches the firmware (droid-juicer) and restarts once.");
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

    /** In the bootloader after a change of the table: the old userdata file system is cut, Android formats it anew. */
    static void loescheUserdata(Fastboot fb, Meldung log) throws IOException {
        log.info("bootloader: erase userdata");
        fb.erase("userdata");
        if (fb.getvar("partition-size:metadata").isPresent()) {
            log.info("bootloader: erase metadata");
            fb.erase("metadata");
        }
    }

    /**
     * The whole root file system of the partition linux as tar.gz, kept once per content as rootfs-<sha256>.tar.gz in
     * the backup folder; the folder of the run holds only SHA256SUMS with the reference (../<file>).
     */
    static Path sichereRootfs(Auftrag a, Telefon t, Meldung log) throws IOException {
        String s = t.fb.serial;
        Path ordner = Files.createDirectories(sicherungsOrdner(a));
        Path d = Files.createDirectories(ordner.resolve("op6-" + s.substring(Math.max(0, s.length() - 4)) + "-" + Ablauf.zeit()));
        log.info("Backup of the root file system (partition linux) to " + ordner);
        Files.writeString(d.resolve("SHA256SUMS"), Ablauf.sichereRootfs(ordner, t, log));
        log.info("Backup: " + d);
        return d;
    }
}
