package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks of the chosen files before anything is started: path, existence and kind (tuxling package, installer image,
 * boot image, root file system archive, stock package with its version). The GUI shows them next to the fields, the
 * command line in "check" and before a run. The checksums of a tuxling package are checked before the first write.
 */
public final class Dateien {
    public static final String OK = "ok", WARNUNG = "warning", FEHLER = "error";

    /** Result for one field. */
    public record Befund(String feld, String stufe, String text) {
        public boolean fehler() { return stufe.equals(FEHLER); }
    }

    /** Parts of a run: from the tuxling package or the three single files. */
    public record Teile(Path installer, Path boot, Ausschnitt rootfs, String rootfsSha256, String stand, TuxlingPaket paket) { }

    private Dateien() { }

    static String pfad(Path p) { return p.toAbsolutePath().normalize().toString(); }

    /** Header version of the boot images of a model. */
    static int kopfVersion(String modell) { return modell.equals(Enchilada.MODELL) ? 0 : 2; }

    public static Befund tuxling(Path p, String modell) {
        String f = "tuxling package";
        if (p == null) return new Befund(f, FEHLER, "no tuxling package chosen (tuxling-" + modell + "-<version>.zip)");
        try {
            TuxlingPaket t = TuxlingPaket.oeffne(p);
            if (!t.geraet.equals(modell)) return new Befund(f, FEHLER, pfad(p) + ": package for " + t.geraet + ", not for " + modell);
            BootImage i = new BootImage(t.teil(TuxlingPaket.INSTALLER).ort().anfang(4096));
            BootImage b = new BootImage(t.teil(TuxlingPaket.BOOT).ort().anfang(4096));
            if (!istInstaller(i, modell)) return new Befund(f, FEHLER, "the installer image of the package is not an installer image for " + modell);
            String x = bootFehler(b, modell);
            if (x != null) return new Befund(f, FEHLER, "the boot image of the package: " + x);
            byte[] gz = t.teil(TuxlingPaket.ROOTFS).ort().anfang(2);
            if (gz.length < 2 || (gz[0] & 0xff) != 0x1f || (gz[1] & 0xff) != 0x8b)
                return new Befund(f, FEHLER, "the root file system of the package is not a tar.gz archive");
            return new Befund(f, OK, "tuxling " + t.fassung + ": installer image " + t.teil(TuxlingPaket.INSTALLER).fassung().split(" ")[0]
                    + ", boot image, root file system " + Hilfe.groesse(t.teil(TuxlingPaket.ROOTFS).ort().bytes()) + " (" + pfad(p) + ")");
        } catch (IOException e) {
            return new Befund(f, FEHLER, e.getMessage());
        }
    }

    /** Word of the kernel command line that marks the installer image of a model. */
    static String marke(String modell) { return modell.equals(Enchilada.MODELL) ? Enchilada.INSTALLER : "lisbon.installer"; }

    static boolean istInstaller(BootImage b, String modell) {
        return List.of(b.cmdline().split(" ")).contains(marke(modell));
    }

    /** Why an image is not the boot image of tuxling for the model, null if it is. */
    static String bootFehler(BootImage b, String modell) {
        if (b.version != kopfVersion(modell)) return "boot image header v" + b.version + ", expected v" + kopfVersion(modell);
        if (istInstaller(b, modell)) return "this is the installer image, not the boot image";
        if (modell.equals(Enchilada.MODELL) && !List.of(b.cmdline().split(" ")).contains("mobile.model=enchilada"))
            return "not a boot image for enchilada (mobile.model=enchilada missing)";
        return null;
    }

    public static Befund installer(Path p, String modell) {
        String f = "installer image";
        if (p == null) return new Befund(f, FEHLER, "no installer image chosen");
        if (!Files.isRegularFile(p)) return new Befund(f, FEHLER, pfad(p) + " missing");
        try {
            BootImage b = new BootImage(Files.readAllBytes(p));
            if (!istInstaller(b, modell)) return new Befund(f, FEHLER, pfad(p) + " is not an installer image (" + marke(modell) + " missing in the command line)");
            String v = installerFassung(p);
            return new Befund(f, OK, "installer image " + (v.isEmpty() ? Abbilder.fassungAusName(p, Abbilder.INSTALLER) : v));
        } catch (IOException e) {
            return new Befund(f, FEHLER, pfad(p) + ": " + e.getMessage());
        }
    }

    public static Befund boot(Path p, String modell) {
        String f = "boot image";
        if (p == null) return new Befund(f, FEHLER, "no boot image chosen");
        if (!Files.isRegularFile(p)) return new Befund(f, FEHLER, pfad(p) + " missing");
        try {
            BootImage b = new BootImage(Files.readAllBytes(p));
            String x = bootFehler(b, modell);
            if (x != null) return new Befund(f, FEHLER, pfad(p) + ": " + x);
            return new Befund(f, OK, "boot image " + Abbilder.fassungAusName(p, Abbilder.TUXLING) + ", " + Hilfe.groesse(Files.size(p)));
        } catch (IOException e) {
            return new Befund(f, FEHLER, pfad(p) + ": " + e.getMessage());
        }
    }

    public static Befund rootfs(Path p) {
        String f = "root file system";
        if (p == null) return new Befund(f, FEHLER, "no root file system archive chosen");
        if (!Files.isRegularFile(p)) return new Befund(f, FEHLER, pfad(p) + " missing");
        try (InputStream in = Files.newInputStream(p)) {
            int a = in.read(), b = in.read();
            if (a != 0x1f || b != 0x8b) return new Befund(f, FEHLER, pfad(p) + " is not a tar.gz archive");
            return new Befund(f, OK, "root file system archive, " + Hilfe.groesse(Files.size(p)));
        } catch (IOException e) {
            return new Befund(f, FEHLER, pfad(p) + ": " + e.getMessage());
        }
    }

    /** Stock package: zip or folder with flashfile.xml of a supported version; "phone" gives null. */
    public static Befund stock(String s, Path arbeit) {
        String f = "stock package";
        if (s == null || s.equals("phone")) return null;
        if (s.isEmpty()) return new Befund(f, FEHLER, "no stock package chosen (" + Main.STOCK_DATEI + ")");
        Path p = Path.of(s);
        if (!Files.exists(p)) return new Befund(f, FEHLER, pfad(p) + " missing");
        try (Paket k = new Paket(p, arbeit, Meldung.STILL)) {
            String v = k.fassung();
            Set<String> u = unterstuetzt();
            if (v.isEmpty()) return new Befund(f, WARNUNG, "stock package of an unknown version (" + k.softwareVersion() + "); the checksums decide");
            if (!u.contains(v))
                return new Befund(f, FEHLER, "stock package " + v + " found, only " + String.join(", ", u) + " is supported ("
                        + Main.STOCK_DATEI + ")");
            return new Befund(f, OK, "stock package " + v + " (" + pfad(p) + ")");
        } catch (IOException e) {
            return new Befund(f, FEHLER, pfad(p) + ": " + e.getMessage());
        }
    }

    public static Set<String> unterstuetzt() {
        Set<String> u = new TreeSet<>();
        try {
            for (Firmware.Abbild x : Firmware.liste()) u.addAll(x.sha256().keySet());
        } catch (IOException e) {
            // empty: nothing supported
        }
        return u;
    }

    /** Every check for this run: the package or the three files, the stock package (lisbon only). */
    public static List<Befund> alle(Auftrag a) {
        List<Befund> l = new ArrayList<>();
        if (a.tuxling != null) l.add(tuxling(a.tuxling, a.modell));
        else {
            l.add(installer(a.installerImage, a.modell));
            l.add(boot(a.boot, a.modell));
            if (a.neu()) l.add(rootfs(a.rootfs));
        }
        Befund s = Enchilada.ist(a) ? null : stock(a.stock, a.arbeit);
        if (s != null) l.add(s);
        return l;
    }

    /** The parts of the run; the installer image and the boot image of a package are unpacked and checked. */
    public static Teile teile(Auftrag a, Meldung log) throws IOException {
        if (a.tuxling != null) {
            TuxlingPaket t = TuxlingPaket.oeffne(a.tuxling);
            Path o = a.arbeit.resolve("package");
            Path i = t.auspacken(TuxlingPaket.INSTALLER, o, log), b = t.auspacken(TuxlingPaket.BOOT, o, log);
            TuxlingPaket.Teil r = t.teil(TuxlingPaket.ROOTFS);
            return new Teile(i, b, r.ort(), r.sha256(), t.fassung, t);
        }
        return new Teile(a.installerImage, a.boot, a.rootfs != null && Files.isRegularFile(a.rootfs) ? Ausschnitt.ganz(a.rootfs) : null,
                null, a.boot != null ? Abbilder.fassungAusName(a.boot, Abbilder.TUXLING) : "", null);
    }

    /** Known-image entries of the chosen installer image and boot image (for the recognition of the slots). */
    public static List<Abbilder.Bekannt> bekannte(Auftrag a) {
        List<Abbilder.Bekannt> l = new ArrayList<>();
        try {
            if (a.tuxling != null) {
                TuxlingPaket t = TuxlingPaket.oeffne(a.tuxling);
                for (String r : List.of(TuxlingPaket.INSTALLER, TuxlingPaket.BOOT)) {
                    TuxlingPaket.Teil x = t.teil(r);
                    byte[] k = x.ort().anfang(Abbilder.KOPF);
                    l.add(new Abbilder.Bekannt(r.equals(TuxlingPaket.BOOT) ? Abbilder.TUXLING : Abbilder.INSTALLER,
                            r.equals(TuxlingPaket.BOOT) ? t.fassung : x.fassung(), "boot", x.ort().bytes(), x.sha256(), Hilfe.sha256(k), ""));
                }
                return l;
            }
        } catch (IOException e) {
            return l;
        }
        try {
            if (a.boot != null && Files.isRegularFile(a.boot))
                l.add(Abbilder.ausDatei(a.boot, Abbilder.TUXLING, Abbilder.fassungAusName(a.boot, Abbilder.TUXLING), "boot"));
        } catch (IOException e) {
            // not recognisable then
        }
        try {
            if (a.installerImage != null && Files.isRegularFile(a.installerImage)) {
                String v = installerFassung(a.installerImage);
                l.add(Abbilder.ausDatei(a.installerImage, Abbilder.INSTALLER,
                        v.isEmpty() ? Abbilder.fassungAusName(a.installerImage, Abbilder.INSTALLER) : v.split(" ")[0], "boot"));
            }
        } catch (IOException e) {
            // not recognisable then
        }
        return l;
    }

    // ------------------------------------------------------------------------------------------------------------
    // version of an installer image

    /** Version line of an installer image file (etc/lisbon-installer-version of its ramdisk), "" if not found. */
    public static String installerFassung(Path p) {
        try {
            BootImage b = new BootImage(Files.readAllBytes(p));
            BootImage.CpioEintrag e = b.ramdiskDateien().get("etc/lisbon-installer-version");
            return e == null ? "" : new String(e.daten(), java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static final Pattern GEBAUT = Pattern.compile("\\bbuilt=(\\S+)");

    /** Build time from a version line ("... built=2026-12-14T10:00:00Z"), null if it carries none. */
    public static Instant gebaut(String version) {
        Matcher m = GEBAUT.matcher(version == null ? "" : version);
        if (!m.find()) return null;
        try {
            return Instant.parse(m.group(1));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
