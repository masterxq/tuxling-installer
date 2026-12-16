package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * List of known boot images (resource known-images.txt plus {@code <work>/known-images.txt} plus the chosen files):
 * what a slot holds is recognised by the sha256 of its first 4096 bytes and then of the whole image length.
 */
public final class Abbilder {
    public static final String DATEI = "known-images.txt";
    public static final String ANDROID = "android", TUXLING = "tuxling", INSTALLER = "installer";
    /** Length of the head that narrows the candidates with one checksum. */
    public static final int KOPF = 4096;

    /** One known image. */
    public record Bekannt(String art, String fassung, String partition, long bytes, String sha256, String kopf, String text) {
        public String zeile() {
            return art + " " + fassung + " " + partition + " " + bytes + " " + sha256 + " " + kopf + (text.isEmpty() ? "" : " " + text);
        }

        /** Short description, e.g. "Android S3RLS32.114-25-13". */
        public String name() {
            return switch (art) {
                case ANDROID -> "Android " + fassung;
                case TUXLING -> "tuxling " + fassung;
                case INSTALLER -> "installer image " + fassung;
                default -> art + " " + fassung;
            };
        }
    }

    private Abbilder() { }

    /** Built-in list, the list of the working folder and the given extra entries (later entries do not repeat). */
    public static List<Bekannt> alle(Path arbeit, List<Bekannt> dazu) throws IOException {
        List<Bekannt> l = new ArrayList<>();
        String t = Komponente.ressourceText(DATEI);
        if (t != null) l.addAll(lies(t, DATEI));
        Path p = arbeit.resolve(DATEI);
        if (Files.isRegularFile(p)) l.addAll(lies(Files.readString(p, StandardCharsets.UTF_8), p.toString()));
        for (Bekannt b : dazu) if (b != null) l.add(b);
        List<Bekannt> r = new ArrayList<>();
        for (Bekannt b : l) {
            boolean doppelt = false;
            for (Bekannt x : r) doppelt |= x.sha256.equals(b.sha256) && x.bytes == b.bytes && x.partition.equals(b.partition);
            if (!doppelt) r.add(b);
        }
        return r;
    }

    static List<Bekannt> lies(String text, String quelle) throws IOException {
        List<Bekannt> l = new ArrayList<>();
        int nr = 0;
        for (String z : text.split("\n")) {
            nr++;
            int c = z.indexOf('#');
            String s = (c >= 0 ? z.substring(0, c) : z).trim();
            if (s.isEmpty()) continue;
            String[] f = s.split("\\s+", 7);
            if (f.length < 6 || !f[3].matches("\\d+") || !f[4].matches("[0-9a-f]{64}") || !f[5].matches("[0-9a-f]{64}"))
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, quelle + ":" + nr + ": expected <kind> <version> <partition> <bytes> <sha256> <sha256 of the first 4096 bytes> [text]");
            l.add(new Bekannt(f[0], f[1], f[2], Long.parseLong(f[3]), f[4], f[5], f.length > 6 ? f[6].trim() : ""));
        }
        return l;
    }

    /** Entry for a file (sha256 of the whole file and of its head). */
    public static Bekannt ausDatei(Path datei, String art, String fassung, String partition) throws IOException {
        MessageDigest ganz = Hilfe.sha256(), kopf = Hilfe.sha256();
        long n = 0;
        byte[] b = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(datei)) {
            for (int r; (r = in.read(b)) > 0; ) {
                ganz.update(b, 0, r);
                if (n < KOPF) kopf.update(b, 0, (int) Math.min(r, KOPF - n));
                n += r;
            }
        }
        if (n < KOPF) throw new IOException(datei + ": shorter than " + KOPF + " bytes");
        return new Bekannt(art, fassung, partition, n, Hilfe.hex(ganz.digest()), Hilfe.hex(kopf.digest()), "");
    }

    /** Appends an entry to {@code <work>/known-images.txt} unless the same image is listed there or built in. */
    public static boolean aufnehmen(Path arbeit, Bekannt b) throws IOException {
        for (Bekannt x : alle(arbeit, List.of()))
            if (x.sha256.equals(b.sha256) && x.bytes == b.bytes && x.partition.equals(b.partition)) return false;
        Path p = Files.createDirectories(arbeit).resolve(DATEI);
        String z = (Files.isRegularFile(p) ? "" : "# <kind> <version> <partition> <bytes> <sha256> <sha256 of the first 4096 bytes> [text]\n") + b.zeile() + "\n";
        Files.writeString(p, z, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return true;
    }

    /** Version of a boot image from its file name (boot-<version>-<variant>.img, boot-<version>-installer.img). */
    public static String fassungAusName(Path p, String art) {
        String n = p.getFileName().toString().replaceAll("\\.img$", "");
        if (art.equals(INSTALLER)) n = n.replaceAll("-installer$", "");
        else n = n.replaceAll("-(mainline-mobian|mobian-minimal|debug|kdebug)$", "");
        return n.replaceAll("^boot-", "");
    }
}
