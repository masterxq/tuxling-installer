package tuxling.installer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A tuxling package: one zip file per version (tuxling-<model>-<version>.zip) with the manifest
 * tuxling-package.json and the three parts installer image, boot image and root file system archive, each stored
 * without compression (docs/interface.md, section 6). The parts are used in place (ranges of the zip file), the
 * checksums of the manifest are checked before anything is written.
 */
public final class TuxlingPaket {
    public static final String MANIFEST = "tuxling-package.json";
    public static final String INSTALLER = "installer_image", BOOT = "boot_image", ROOTFS = "rootfs";
    static final List<String> TEILE = List.of(INSTALLER, BOOT, ROOTFS);

    /** One part: its range in the zip file and the values of the manifest. */
    public record Teil(String rolle, Ausschnitt ort, String sha256, String fassung) { }

    public final Path pfad;
    public final String fassung, geraet;
    public final Map<String, Teil> teile = new LinkedHashMap<>();

    private TuxlingPaket(Path pfad, String fassung, String geraet) {
        this.pfad = pfad;
        this.fassung = fassung;
        this.geraet = geraet;
    }

    public Teil teil(String rolle) { return teile.get(rolle); }

    /** Reads the directory of the zip file and the manifest; checks that every part is present and stored. */
    public static TuxlingPaket oeffne(Path p) throws IOException {
        if (!Files.isRegularFile(p)) throw new IOException(p.toAbsolutePath() + " missing");
        Map<String, Ausschnitt> e = eintraege(p);
        Ausschnitt m = e.get(MANIFEST);
        if (m == null) throw new IOException(p.getFileName() + ": " + MANIFEST + " missing (not a tuxling package)");
        if (m.bytes() > (1 << 20)) throw new IOException(MANIFEST + " too large");
        Map<String, Object> j = Json.objekt(Json.lies(new String(m.anfang((int) m.bytes()), StandardCharsets.UTF_8)), MANIFEST);
        if (Json.zahl(j, "format", 0) != 1) throw new IOException(MANIFEST + ": format " + j.get("format") + " not supported");
        TuxlingPaket t = new TuxlingPaket(p, Json.text(j, "version", ""), Json.text(j, "device", ""));
        if (t.fassung.isEmpty()) throw new IOException(MANIFEST + ": version missing");
        Map<String, Object> parts = Json.objekt(j.get("parts"), MANIFEST + " parts");
        for (String r : TEILE) {
            if (!parts.containsKey(r)) throw new IOException(MANIFEST + ": part " + r + " missing");
            Map<String, Object> x = Json.objekt(parts.get(r), r);
            String datei = Json.text(x, "file", null), sha = Json.text(x, "sha256", "");
            long bytes = Json.zahl(x, "bytes", -1);
            Ausschnitt a = e.get(datei);
            if (a == null) throw new IOException(p.getFileName() + ": " + datei + " (" + r + ") missing in the zip");
            if (a.bytes() != bytes) throw new IOException(datei + ": " + a.bytes() + " bytes, the manifest says " + bytes);
            if (!sha.matches("[0-9a-f]{64}")) throw new IOException(MANIFEST + ": " + r + ": sha256 missing");
            t.teile.put(r, new Teil(r, a, sha, Json.text(x, "version", t.fassung)));
        }
        return t;
    }

    /** Checks the sha256 of a part against the manifest. */
    public void pruefe(String rolle, Meldung log) throws IOException {
        Teil t = teil(rolle);
        String ist = t.ort().sha256(log, "Checksum " + t.ort().name());
        if (!ist.equals(t.sha256()))
            throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, pfad.getFileName() + ": " + t.ort().name() + " has sha256 " + ist
                    + ", the manifest says " + t.sha256() + " (damaged download?)");
    }

    /** A part (installer image, boot image) as a file of its own, checked against the manifest. */
    public Path auspacken(String rolle, Path ordner, Meldung log) throws IOException {
        Teil t = teil(rolle);
        Path z = Files.createDirectories(ordner).resolve(fassung + "-" + t.ort().name());
        if (!(Files.isRegularFile(z) && Files.size(z) == t.ort().bytes() && Ausschnitt.ganz(z).sha256(Meldung.STILL, "").equals(t.sha256()))) {
            t.ort().kopiere(z);
            String ist = Ausschnitt.ganz(z).sha256(log, "Checksum " + t.ort().name());
            if (!ist.equals(t.sha256())) {
                Files.deleteIfExists(z);
                throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, pfad.getFileName() + ": " + t.ort().name() + " has sha256 " + ist
                        + ", the manifest says " + t.sha256());
            }
        }
        return z;
    }

    // ------------------------------------------------------------------------------------------------------------
    // zip directory (with zip64), only entries stored without compression

    private static ByteBuffer lies(FileChannel ch, long pos, int n) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);
        while (b.hasRemaining()) if (ch.read(b, pos + b.position()) < 0) throw new IOException("zip: unexpected end");
        b.flip();
        return b;
    }

    /** Name -> range of the data of every entry (stored entries only; others count as missing). */
    static Map<String, Ausschnitt> eintraege(Path p) throws IOException {
        Map<String, Ausschnitt> m = new LinkedHashMap<>();
        try (FileChannel ch = FileChannel.open(p)) {
            long g = ch.size();
            int n = (int) Math.min(g, 65557);
            ByteBuffer ende = lies(ch, g - n, n);
            int eocd = -1;
            for (int i = n - 22; i >= 0; i--) if (ende.getInt(i) == 0x06054b50) { eocd = i; break; }
            if (eocd < 0) throw new IOException(p.getFileName() + ": not a zip file");
            long anzahl = ende.getShort(eocd + 10) & 0xffff, groesse = ende.getInt(eocd + 12) & 0xffffffffL,
                    start = ende.getInt(eocd + 16) & 0xffffffffL;
            if (start == 0xffffffffL || anzahl == 0xffff || groesse == 0xffffffffL) {
                long loc = g - n + eocd - 20;
                ByteBuffer l = lies(ch, loc, 20);
                if (l.getInt(0) != 0x07064b50) throw new IOException("zip64 locator missing");
                ByteBuffer z = lies(ch, l.getLong(8), 56);
                if (z.getInt(0) != 0x06064b50) throw new IOException("zip64 end record missing");
                anzahl = z.getLong(32);
                groesse = z.getLong(40);
                start = z.getLong(48);
            }
            if (groesse > (64 << 20)) throw new IOException("zip directory too large");
            ByteBuffer cd = lies(ch, start, (int) groesse);
            int o = 0;
            for (long i = 0; i < anzahl; i++) {
                if (cd.getInt(o) != 0x02014b50) throw new IOException("zip: directory damaged");
                int methode = cd.getShort(o + 10) & 0xffff, nl = cd.getShort(o + 28) & 0xffff, el = cd.getShort(o + 30) & 0xffff,
                        kl = cd.getShort(o + 32) & 0xffff;
                long komp = cd.getInt(o + 20) & 0xffffffffL, roh = cd.getInt(o + 24) & 0xffffffffL, lok = cd.getInt(o + 42) & 0xffffffffL;
                byte[] nb = new byte[nl];
                cd.get(o + 46, nb);
                String name = new String(nb, StandardCharsets.UTF_8);
                for (int x = o + 46 + nl; x < o + 46 + nl + el; ) {
                    int id = cd.getShort(x) & 0xffff, len = cd.getShort(x + 2) & 0xffff, q = x + 4;
                    if (id == 1) {
                        if (roh == 0xffffffffL) { roh = cd.getLong(q); q += 8; }
                        if (komp == 0xffffffffL) { komp = cd.getLong(q); q += 8; }
                        if (lok == 0xffffffffL) lok = cd.getLong(q);
                    }
                    x += 4 + len;
                }
                o += 46 + nl + el + kl;
                if (methode != 0 || komp != roh || name.endsWith("/")) continue;
                ByteBuffer lh = lies(ch, lok, 30);
                if (lh.getInt(0) != 0x04034b50) throw new IOException("zip: local header of " + name + " missing");
                long daten = lok + 30 + (lh.getShort(26) & 0xffff) + (lh.getShort(28) & 0xffff);
                if (daten + roh > g) throw new IOException("zip: " + name + " outside the file");
                String kurz = name.substring(name.lastIndexOf('/') + 1);
                m.put(kurz, new Ausschnitt(p, daten, roh, kurz));
            }
        }
        return m;
    }
}
