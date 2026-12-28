package tuxling.installer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Every decision of a run. The GUI fills it page by page, the command line from its switches; befehl() gives the
 * equivalent command line (secrets only as file names).
 */
public final class Auftrag {
    public static final Path ARBEIT = Path.of(System.getProperty("user.home"), "tuxling-installer");

    public String befehl = "install";               // install | repair | ...
    public String modell = "lisbon";
    public String telefon;                          // serial, null = the only phone
    public String slot;                             // a | b; in the bootloader required
    public String stock = "phone";                  // "phone" or path of the stock package (zip or folder)
    public Path kalibrierungen;                     // null = <arbeit>/calibrations.tar.gz if present
    public boolean ohneKalibrierungen;
    public Path firmware;                           // folder with own firmware images, null = <arbeit>/firmware
    public Integer androidGib;                      // null = partition table unchanged
    public boolean ohneAndroid;
    public List<String> pakete = new ArrayList<>(); // apps from the package repositories
    public List<String> komponenten = new ArrayList<>(); // Debian components the phone adds to its sources for them
    public Path debs;                               // folder with own .deb files
    public boolean upgrade = true;                  // apt upgrade through the installer after the first start
    public String token = Aktualisierung.neuesToken();
    public String name;                             // phone name, null = unchanged
    public Path pinDatei;                           // "-" = stdin
    public String pin;                              // read from pinDatei
    public String sshSchluessel;                    // path of a .pub, "none", null = none
    public Path sicherung;                          // folder for backups, null = no backup
    public Set<String> sicherungPartitionen;        // null = standard (the device-specific partitions)
    public boolean sicherungRootfs;
    public boolean sauber;                          // enchilada: new file system instead of keeping user data
    public boolean ohneSicherung;                   // enchilada: no backup of the old root file system
    public boolean firmwareKopieren;                // enchilada: firmware of the other slot when abl reports the target slot unbootable
    public boolean androidErsetzen;                 // enchilada: replace the only Android that can start (on the target slot)
    public boolean ja;
    public boolean json;
    public Path tuxling;                            // tuxling package (installer image, boot image, root file system)
    public Path installerImage, boot, rootfs;       // the three parts as single files (instead of --tuxling)
    public boolean userdataLoeschen;                // back-to-android: erase userdata and metadata first
    /** State of the phone during the runs of this order (report after a stop). */
    public final Lage lage = new Lage();
    public Path arbeit = ARBEIT;
    public Path protokoll;                          // log file, null = <arbeit>/log-<time>.txt
    public String fastboot = "/usr/bin/fastboot";
    public String appsListe;                        // URL or file, null = package repository, then the copy in the jar
    public long warteSekunden = 180;
    public long updateWarten = 600;                // s: start of tuxling, USB network and first request of the phone

    public boolean neu() { return befehl.equals("install"); }

    public Path firmwareOrdner() { return firmware != null ? firmware : arbeit.resolve("firmware"); }

    /** userdata size in bytes when the table is changed, -1 = unchanged. */
    public long userdataBytes() {
        if (ohneAndroid) return 1L << 30;
        if (androidGib != null) return (long) androidGib << 30;
        return -1;
    }

    /** Equivalent command line (without the program name). */
    public List<String> befehl() {
        List<String> b = new ArrayList<>();
        b.add(befehl);
        b.add("--model"); b.add(modell);
        if (telefon != null) { b.add("--phone"); b.add(telefon); }
        if (slot != null) { b.add("--slot"); b.add(slot); }
        if (!Enchilada.ist(this)) { b.add("--stock"); b.add(stock); }
        if (ohneKalibrierungen) b.add("--no-calibrations");
        else if (kalibrierungen != null) { b.add("--calibrations"); b.add(kalibrierungen.toString()); }
        if (firmware != null) { b.add("--firmware"); b.add(firmware.toString()); }
        if (tuxling != null) { b.add("--tuxling"); b.add(tuxling.toString()); }
        if (tuxling == null && installerImage != null) { b.add("--installer-image"); b.add(installerImage.toString()); }
        if (tuxling == null && boot != null) { b.add("--boot"); b.add(boot.toString()); }
        if (neu()) {
            if (tuxling == null && rootfs != null) { b.add("--rootfs"); b.add(rootfs.toString()); }
            if (ohneAndroid) b.add("--no-android");
            else if (androidGib != null) { b.add("--android-gib"); b.add(androidGib.toString()); }
            if (!upgrade) b.add("--no-upgrade");
            if (updateWarten != 600) { b.add("--update-wait"); b.add(Long.toString(updateWarten)); }
            if (!pakete.isEmpty()) { b.add("--apps"); b.add(String.join(",", pakete)); }
            if (!komponenten.isEmpty()) { b.add("--components"); b.add(String.join(",", komponenten)); }
            if (debs != null) { b.add("--debs"); b.add(debs.toString()); }
            if (name != null) { b.add("--name"); b.add(name); }
            if (pinDatei != null) { b.add("--pin-file"); b.add(pinDatei.toString()); }
            if (sshSchluessel != null) { b.add("--ssh-key"); b.add(sshSchluessel); }
            if (sauber) b.add("--clean");
            if (ohneSicherung) b.add("--no-backup");
        }
        if (androidErsetzen) b.add("--replace-android");
        if (firmwareKopieren) b.add("--copy-firmware");
        if (sicherung != null) {
            b.add("--backup"); b.add(sicherung.toString());
            if (sicherungPartitionen != null) {
                Set<String> s = new LinkedHashSet<>(sicherungPartitionen);
                if (sicherungRootfs) s.add("rootfs");
                b.add("--backup-partitions"); b.add(String.join(",", s));
            } else if (sicherungRootfs) {
                b.add("--backup-partitions"); b.add(String.join(",", standardSicherung()) + ",rootfs");
            }
        }
        if (!arbeit.equals(ARBEIT)) { b.add("--work"); b.add(arbeit.toString()); }
        if (ja) b.add("--yes");
        return b;
    }

    /** Command line as one text for the summary page (quoted where needed). */
    public String befehlText(String programm) {
        StringBuilder s = new StringBuilder(programm);
        for (String a : befehl()) {
            s.append(a.startsWith("--") ? " \\\n  " : " ");
            s.append(a.matches("[A-Za-z0-9_./:=,~+@%-]+") ? a : "'" + a.replace("'", "'\\''") + "'");
        }
        return s.toString();
    }

    /** Name for the device-specific partitions in --backup-partitions (expanded from the partition list of the phone). */
    public static final String GERAET = "device";

    /**
     * Backed up by default: the device-specific partitions (calibration, radio and security data of this phone, not
     * part of any stock package). The slot firmware is public (stock package) and boot_<s> holds the installer image
     * then. Each content is kept once as <partition>-<sha256>.img in the folder of the serial number.
     */
    public static List<String> standardSicherung() {
        return List.of(GERAET);
    }
}
