package tuxling.installer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What lies on a slot of the OnePlus 6, read in the installer image before anything is written (abl computes no
 * checksums and names no version). The content decides, not a trace of it:
 * <ul>
 * <li>The boot image decides which system starts. tuxling leaves system_a, vendor_a and the end of boot_a as they
 * were: an Android there is a remainder, even when it is complete.</li>
 * <li>The verified-boot footer lies at the end of the partition and survives a shorter image written over the start.
 * It counts only when its checksum matches the image in front of it.</li>
 * <li>Android starts only when boot, system and vendor are of the same build. An update that stopped half way or a
 * remainder of several versions shows as a difference.</li>
 * </ul>
 * The state of the slot in abl (bootable, successful) is shown next to it, it says nothing about the content.
 */
final class SlotLeser {
    /** Kinds of a boot image. */
    enum Art { EMPTY, UNKNOWN, INSTALLER, LINUX, ANDROID }

    /**
     * Content of one slot. boot: build of the boot image from its verified footer ("" if it has none), system, vendor:
     * build numbers ("" if not readable); unversehrt: checksum in the boot image or its footer matches; maengel: why an
     * Android is not complete.
     */
    record Inhalt(String slot, Art art, String boot, String release, String patch, String system, String vendor,
                  boolean unversehrt, List<String> maengel) {
        boolean android() { return art == Art.ANDROID; }

        /** An Android that can start, as far as its content tells. */
        boolean vollstaendig() { return android() && maengel.isEmpty(); }

        String text() {
            return switch (art) {
                case EMPTY -> "empty boot partition";
                case UNKNOWN -> "unknown content in the boot partition";
                case INSTALLER -> "installer image of tuxling";
                case LINUX -> "Linux (tuxling or Mobian)" + (unversehrt ? "" : ", boot image damaged")
                        + (system.isEmpty() ? "" : "; the Android system next to it is a remainder and does not start");
                case ANDROID -> "Android " + release + (patch.isEmpty() ? "" : ", patch level " + patch) + (system.isEmpty() ? "" : ", build " + system)
                        + (maengel.isEmpty() ? "" : " \u2013 not complete: " + String.join("; ", maengel));
            };
        }
    }

    /** Reads a range of a partition; tests read files. */
    interface Leser {
        long groesse(String partition) throws IOException;

        byte[] lies(String partition, long pos, int len) throws IOException;

        Blockquelle quelle(String partition) throws IOException;
    }

    private SlotLeser() { }

    static Leser telefon(Telefon t, Meldung log) {
        return new Leser() {
            public long groesse(String p) throws IOException { return t.groesse(p); }

            public byte[] lies(String p, long pos, int len) throws IOException { return t.lies(p, pos, len); }

            public Blockquelle quelle(String p) throws IOException { return new TelefonQuelle(t, p.substring(p.length() - 1), log).partition(p); }
        };
    }

    /** Both slots; reading errors of the phone are passed on, unreadable content is a result. */
    static Map<String, Inhalt> beide(Leser l, Meldung log) throws IOException {
        Map<String, Inhalt> m = new LinkedHashMap<>();
        for (String s : List.of("a", "b")) {
            log.status("Reading slot " + s + " (boot, system, vendor) …", 0, 0);
            Inhalt i = lies(l, s);
            log.info("Slot " + s + ": " + i.text());
            m.put(s, i);
        }
        return m;
    }

    static Inhalt lies(Leser l, String s) throws IOException {
        String p = "boot_" + s;
        long g = l.groesse(p);
        byte[] kopf = l.lies(p, 0, 4096);
        Map<String, String> sys = eigenschaften(l, "system_" + s, "system", "build.prop"), ven = eigenschaften(l, "vendor_" + s, "build.prop");
        String system = sys.getOrDefault("ro.build.version.incremental", sys.getOrDefault("ro.system.build.version.incremental", ""));
        String vendor = ven.getOrDefault("ro.vendor.build.version.incremental", "");
        BootImage b;
        try {
            b = new BootImage(kopf);
        } catch (IOException e) {
            boolean leer = true;
            for (byte x : kopf) leer &= x == 0;
            return new Inhalt(s, leer ? Art.EMPTY : Art.UNKNOWN, "", "", "", system, vendor, false, List.of());
        }
        List<String> cmd = List.of(b.cmdline().split(" "));
        long n = b.inhaltBytes();
        byte[] d = n > g || n > 256L << 20 ? null : l.lies(p, 0, (int) n);
        boolean ganz = d != null && b.kennung(d);
        if (cmd.contains(Enchilada.INSTALLER)) return new Inhalt(s, Art.INSTALLER, "", "", "", system, vendor, ganz, List.of());
        if (cmd.stream().anyMatch(x -> x.startsWith("mobile.model=") || x.startsWith("mobile.root=")))
            return new Inhalt(s, Art.LINUX, "", "", "", system, vendor, ganz, List.of());
        if (!cmd.contains("androidboot.hardware=qcom")) return new Inhalt(s, Art.UNKNOWN, "", "", "", system, vendor, ganz, List.of());
        String fp = fussFingerprint(l, p, g);
        String boot = fassung(fp);
        ganz |= !boot.isEmpty();
        List<String> x = new ArrayList<>();
        if (!ganz) x.add("the boot image is damaged");
        if (system.isEmpty()) x.add("system_" + s + " is not readable");
        if (vendor.isEmpty()) x.add("vendor_" + s + " is not readable");
        if (!system.isEmpty() && !vendor.isEmpty() && !system.equals(vendor)) x.add("system " + system + " and vendor " + vendor + " are of different builds");
        String patch = sys.getOrDefault("ro.build.version.security_patch", "");
        if (!system.isEmpty() && (boot.isEmpty() ? !b.patch().isEmpty() && !patch.startsWith(b.patch()) : !boot.equals(system)))
            x.add("the boot image (" + (boot.isEmpty() ? "patch level " + b.patch() : boot) + ") is not the one of system " + system);
        return new Inhalt(s, Art.ANDROID, boot, sys.getOrDefault("ro.build.version.release", b.release()),
                patch.isEmpty() ? b.patch() : patch, system, vendor, ganz, List.copyOf(x));
    }

    /** Lines name=value of a property file of an ext4 partition, empty when it is not readable. */
    private static Map<String, String> eigenschaften(Leser l, String partition, String... pfad) {
        Map<String, String> m = new LinkedHashMap<>();
        try (Blockquelle q = l.quelle(partition)) {
            Ext4 fs = new Ext4(q);
            Ext4.Inode i = fs.suche("/" + String.join("/", pfad));
            if (i == null || !i.istDatei() || i.groesse() > 1 << 20) return m;
            for (String z : new String(fs.lies(i), StandardCharsets.UTF_8).split("\n")) {
                int k = z.indexOf('=');
                if (k > 0 && !z.startsWith("#")) m.put(z.substring(0, k).trim(), z.substring(k + 1).trim());
            }
        } catch (IOException | RuntimeException e) {
            m.clear();
        }
        return m;
    }

    /** Build number of a fingerprint (brand/product/device:release/id/NUMBER:type/keys), "" without one. */
    static String fassung(String fingerprint) {
        String[] t = fingerprint.split("/");
        return t.length > 4 ? t[4].split(":")[0] : "";
    }

    /**
     * Fingerprint from the verified-boot footer at the end of the partition, "" unless the hash descriptor for "boot"
     * matches the image: a footer left behind by an earlier image does not count.
     */
    static String fussFingerprint(Leser l, String partition, long g) throws IOException {
        ByteBuffer f = ByteBuffer.wrap(l.lies(partition, g - 64, 64));
        if (f.getInt(0) != 0x41564266) return "";                     // "AVBf"
        long ort = f.getLong(20), bytes = f.getLong(28);
        if (ort < 0 || bytes < 256 || bytes > 1 << 20 || ort + bytes > g) return "";
        byte[] v = l.lies(partition, ort, (int) bytes);
        ByteBuffer h = ByteBuffer.wrap(v);
        if (h.getInt(0) != 0x41564230) return "";                     // "AVB0"
        String fp = "";
        boolean passt = false;
        try {
            int hilf = Math.toIntExact(256 + h.getLong(12)), pos = Math.toIntExact(hilf + h.getLong(96)), ende = Math.toIntExact(pos + h.getLong(104));
            while (pos + 16 <= ende) {
                long art = h.getLong(pos);
                int n = Math.toIntExact(h.getLong(pos + 8)), d = pos + 16;
                if (art == 0) {                                       // property
                    int k = Math.toIntExact(h.getLong(d)), w = Math.toIntExact(h.getLong(d + 8));
                    if (text(v, d + 16, k).equals("com.android.build.boot.fingerprint")) fp = text(v, d + 17 + k, w);
                } else if (art == 2) {                                // hash of a partition
                    long laenge = h.getLong(d);
                    int nl = h.getInt(d + 40), sl = h.getInt(d + 44), dl = h.getInt(d + 48), o = d + 116;
                    if (text(v, o, nl).equals("boot") && text(v, d + 8, 32).trim().replace("\0", "").equals("sha256") && laenge <= ort) {
                        MessageDigest md = Hilfe.sha256();
                        md.update(v, o + nl, sl);
                        md.update(l.lies(partition, 0, Math.toIntExact(laenge)));
                        passt = Arrays.equals(md.digest(), Arrays.copyOfRange(v, o + nl + sl, o + nl + sl + dl));
                    }
                }
                pos = d + n;
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException | ArithmeticException e) {
            return "";
        }
        return passt ? fp : "";
    }

    private static String text(byte[] b, int o, int n) { return new String(b, o, n, StandardCharsets.UTF_8); }

    /**
     * The slot for tuxling: the one that holds Linux already, else the one without a complete Android, else the one with
     * the older Android. An Android that is not the newest one loads an update sooner or later, and updates are written
     * to the other slot, over tuxling. Without a difference the slot that is not active.
     */
    static String vorschlag(Map<String, Inhalt> m, String aktiv) {
        Inhalt a = m.get("a"), b = m.get("b");
        boolean la = a.art() == Art.LINUX, lb = b.art() == Art.LINUX;
        if (la && lb) return aktiv;
        if (la || lb) return la ? "a" : "b";
        if (a.vollstaendig() != b.vollstaendig()) return a.vollstaendig() ? "b" : "a";
        int n = a.vollstaendig() ? neuer(a, b) : 0;
        return n != 0 ? n > 0 ? "b" : "a" : "a".equals(aktiv) ? "b" : "a";
    }

    /** Compares the builds (numbers of the time, 2111252325); 0 when they are equal or not comparable. */
    private static int neuer(Inhalt x, Inhalt y) {
        if (!x.system().matches("[0-9]{1,18}") || !y.system().matches("[0-9]{1,18}")) return 0;
        return Long.compare(Long.parseLong(x.system()), Long.parseLong(y.system()));
    }

    /** The target slot is replaced: is the Android on it the only one that can start? */
    static boolean androidGehtVerloren(Map<String, Inhalt> m, String ziel) {
        return m.get(ziel).vollstaendig() && !m.get(Ablauf.anderer(ziel)).vollstaendig();
    }

    /** Both slots hold a complete Android and the target slot the newer one. */
    static boolean neueresGehtVerloren(Map<String, Inhalt> m, String ziel) {
        Inhalt a = m.get(ziel), b = m.get(Ablauf.anderer(ziel));
        return a.vollstaendig() && b.vollstaendig() && neuer(a, b) > 0;
    }

    /** The verdict before the first write. */
    static List<String> urteil(Map<String, Inhalt> m, String ziel) {
        String o = Ablauf.anderer(ziel);
        Inhalt a = m.get(ziel), b = m.get(o);
        List<String> l = new ArrayList<>();
        if (b.vollstaendig()) l.add("Android on slot " + o + " is complete and stays." + (a.vollstaendig() ? " The Android on slot " + ziel
                + " is replaced" + (a.system().equals(b.system()) ? " (same build)." : "; Android then runs as build " + b.system() + ".") : ""));
        else l.add("Slot " + o + " holds no Android that can start: " + b.text() + ".");
        if (neueresGehtVerloren(m, ziel))
            l.add("The Android on slot " + ziel + " is the newer one. The older one on slot " + o + " will load an update, and Android writes"
                    + " updates to the other slot: over tuxling. Slot " + o + " is the better choice for tuxling.");
        if (androidGehtVerloren(m, ziel))
            l.add("The only working Android is on slot " + ziel + ". The installation replaces it, afterwards the phone has no Android any more"
                    + " until a stock package is written.");
        return l;
    }
}
