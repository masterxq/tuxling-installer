package tuxling.installer;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The official stock package, as zip or unpacked folder. Gives access to the image files, to flashfile.xml and to
 * the logical partitions in super (sparse chunks). From a zip every entry is decompressed at most once; logical
 * partitions and images that fastboot needs as files go to a work folder that is deleted on close.
 */
public final class Paket implements Stockquelle {
    private static final Pattern CHUNK = Pattern.compile("super\\.img_sparsechunk\\.(\\d+)");
    private final Path pfad;
    private final ZipFile zip;
    private final Map<String, ZipEntry> eintraege = new LinkedHashMap<>();
    private final Path arbeitBasis;
    private Path arbeit;
    private final Meldung log;
    private final Map<String, byte[]> cache = new HashMap<>();
    private final Map<String, Path> dateien = new HashMap<>();
    private final Map<String, Blockquelle> logisch = new HashMap<>();
    private final List<Closeable> offen = new ArrayList<>();
    private Map<String, Lp.Partition> lp;
    private Blockquelle superBild;
    private List<FlashSchritt> flash;
    private String version;

    public record FlashSchritt(String operation, String datei, String partition, String md5) { }

    public Paket(Path pfad, Path arbeitBasis, Meldung log) throws IOException {
        this.pfad = pfad;
        this.arbeitBasis = arbeitBasis;
        this.log = log;
        if (Files.isDirectory(pfad)) {
            zip = null;
            if (!Files.isRegularFile(pfad.resolve("flashfile.xml"))) throw new IOException(pfad + ": flashfile.xml missing");
        } else if (Files.isRegularFile(pfad)) {
            zip = new ZipFile(pfad.toFile());
            for (var en = zip.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String n = e.getName();
                n = n.substring(n.lastIndexOf('/') + 1);
                eintraege.put(n, e);
            }
            if (!eintraege.containsKey("flashfile.xml")) throw new IOException(pfad + ": flashfile.xml missing in the zip");
        } else {
            throw new IOException(pfad + ": neither a zip file nor a folder");
        }
        leseFlashfile();
    }

    public Path pfad() { return pfad; }

    @Override
    public String beschreibung() { return "stock package " + pfad.getFileName() + " (" + softwareVersion() + ")"; }

    public long groesse(String name) throws IOException {
        if (zip != null) {
            ZipEntry e = eintraege.get(name);
            if (e == null) throw new IOException(name + " missing in the package");
            return e.getSize();
        }
        return Files.size(pfad.resolve(name));
    }

    private InputStream strom(String name) throws IOException {
        if (zip != null) {
            ZipEntry e = eintraege.get(name);
            if (e == null) throw new IOException(name + " missing in the package");
            return zip.getInputStream(e);
        }
        Path p = pfad.resolve(name);
        if (!Files.isRegularFile(p)) throw new IOException(name + " missing in the package");
        return Files.newInputStream(p);
    }

    /** Content of a (small) image file, cached. */
    public synchronized byte[] lies(String name) throws IOException {
        byte[] b = cache.get(name);
        if (b == null) {
            if (dateien.containsKey(name)) b = Files.readAllBytes(dateien.get(name));
            else try (InputStream in = strom(name)) { b = in.readAllBytes(); }
            cache.put(name, b);
        }
        return b;
    }

    /** The image as a file (for fastboot): in the folder directly, from a zip unpacked into the work folder. */
    public synchronized Path datei(String name) throws IOException {
        if (zip == null) {
            Path p = pfad.resolve(name);
            if (!Files.isRegularFile(p)) throw new IOException(name + " missing in the package");
            return p;
        }
        Path p = dateien.get(name);
        if (p == null) {
            p = arbeit().resolve(name);
            Files.write(p, lies(name));
            dateien.put(name, p);
        }
        return p;
    }

    synchronized Path arbeit() throws IOException {
        if (arbeit == null) {
            Files.createDirectories(arbeitBasis);
            arbeit = Files.createTempDirectory(arbeitBasis, "tuxling-installer-");
        }
        return arbeit;
    }

    private void leseFlashfile() throws IOException {
        String x = new String(lies("flashfile.xml"), StandardCharsets.UTF_8);
        Matcher v = Pattern.compile("<software_version\\s+version=\"([^\"]*)\"").matcher(x);
        version = v.find() ? v.group(1) : "";
        flash = new ArrayList<>();
        Matcher s = Pattern.compile("<step\\s+([^>]*?)/?>").matcher(x);
        while (s.find()) {
            Map<String, String> a = new HashMap<>();
            Matcher m = Pattern.compile("(\\w[\\w-]*)=\"([^\"]*)\"").matcher(s.group(1));
            while (m.find()) a.put(m.group(1), m.group(2));
            flash.add(new FlashSchritt(a.getOrDefault("operation", ""), a.get("filename"), a.get("partition"), a.get("MD5")));
        }
        if (flash.isEmpty()) throw new IOException("flashfile.xml: no steps");
    }

    public List<FlashSchritt> flashSchritte() { return flash; }

    /** Software version line of flashfile.xml, e.g. "lisbon_retail-user 12 S3RLS32.114-25-13 cdb96c release-keys". */
    public String softwareVersion() { return version; }

    /** Build id from the version line (e.g. S3RLS32.114-25-13), or "" if not recognisable. */
    public String fassung() {
        Matcher m = Pattern.compile("\\b([A-Z0-9]+\\.\\d+(?:-\\d+)*)\\b").matcher(version);
        return m.find() ? m.group(1) : "";
    }

    // ------------------------------------------------------------------------------------------------------------
    // super

    private List<String> chunks() {
        TreeMap<Integer, String> t = new TreeMap<>();
        Collection<String> namen;
        if (zip != null) namen = eintraege.keySet();
        else {
            namen = new ArrayList<>();
            try (var s = Files.list(pfad)) { s.forEach(p -> namen.add(p.getFileName().toString())); }
            catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        }
        for (String n : namen) {
            Matcher m = CHUNK.matcher(n);
            if (m.matches()) t.put(Integer.parseInt(m.group(1)), n);
        }
        return new ArrayList<>(t.values());
    }

    /** LP metadata of super. */
    public synchronized Map<String, Lp.Partition> lp() throws IOException {
        if (lp != null) return lp;
        List<String> c = chunks();
        if (c.isEmpty()) throw new IOException("the package holds no super.img_sparsechunk.*");
        if (zip == null) {
            List<Blockquelle> teile = new ArrayList<>();
            for (String n : c) teile.add(Blockquelle.datei(pfad.resolve(n)));
            superBild = Sparse.bild(teile);
            offen.add(superBild);
            lp = Lp.lies(superBild);
        } else {
            // only the start of super is needed: stream the first chunk until the metadata area is complete
            final int noetig = 4096 * 3 + 65536 * 2;
            final byte[] anfang = new byte[noetig];
            try (InputStream in = strom(c.get(0))) {
                Sparse.strom(in, new Sparse.Besucher() {
                    int bs = 4096;

                    public void roh(long block, long n, InputStream d) throws IOException {
                        long pos = block * bs;
                        if (pos >= noetig) throw new Fertig();
                        byte[] b = d.readNBytes((int) Math.min(n * bs, noetig - pos));
                        System.arraycopy(b, 0, anfang, (int) pos, b.length);
                        if (pos + b.length >= noetig) throw new Fertig();
                    }

                    public void fuellung(long block, long n, int muster) throws IOException {
                        long pos = block * bs;
                        if (pos >= noetig) throw new Fertig();
                        for (long i = pos; i < Math.min(noetig, pos + n * bs); i++)
                            anfang[(int) i] = (byte) (muster >>> (8 * (i & 3)));
                    }
                });
            } catch (Fertig f) {
                // metadata area complete
            }
            lp = Lp.lies(Blockquelle.speicher(anfang));
        }
        return lp;
    }

    private static final class Fertig extends IOException {
        private static final long serialVersionUID = 1L;

        Fertig() { super(null, null); }
    }

    /** Name of the logical partition in super for a name without slot suffix (the slot that has data). */
    public String logischerName(String name) throws IOException {
        Map<String, Lp.Partition> m = lp();
        if (m.containsKey(name) && !m.get(name).ausdehnungen().isEmpty() && !name.matches(".*_[ab]")) return name;
        if (name.matches(".*_[ab]")) {
            if (!m.containsKey(name) || m.get(name).ausdehnungen().isEmpty()) throw new IOException("super: " + name + " empty or missing");
            return name;
        }
        List<String> k = new ArrayList<>();
        for (String s : new String[] {"_a", "_b"})
            if (m.containsKey(name + s) && !m.get(name + s).ausdehnungen().isEmpty()) k.add(name + s);
        if (k.size() != 1) throw new IOException("super: logical partition " + name + " not unique " + k);
        return k.get(0);
    }

    /**
     * Logical partitions as images. From a folder they are read in place; from a zip the overlapping chunks are
     * decompressed once and the needed ranges written to the work folder.
     */
    public synchronized Map<String, Blockquelle> logisch(Collection<String> namen) throws IOException {
        Map<String, Blockquelle> r = new LinkedHashMap<>();
        List<String> fehlend = new ArrayList<>();
        for (String n : namen) {
            String ln = logischerName(n);
            if (logisch.containsKey(ln)) r.put(n, logisch.get(ln));
            else if (!fehlend.contains(ln)) fehlend.add(ln);
        }
        if (!fehlend.isEmpty()) {
            if (zip == null) {
                for (String ln : fehlend) logisch.put(ln, Lp.partition(superBild, lp.get(ln)));
            } else {
                ausZip(fehlend);
            }
            for (String n : namen) r.put(n, logisch.get(logischerName(n)));
        }
        return r;
    }

    private void ausZip(List<String> namen) throws IOException {
        List<String> c = chunks();
        // start block of every chunk (only the first chunk headers are decompressed)
        long[] start = new long[c.size() + 1];
        int bs = 4096;
        long gesamt = 0;
        for (int i = 0; i < c.size(); i++) {
            try (InputStream in = strom(c.get(i))) {
                byte[] h = in.readNBytes(28);
                Sparse.Kopf k = Sparse.kopf(h);
                bs = k.blockBytes();
                gesamt = k.bloecke();
            }
            try (InputStream in = strom(c.get(i))) { start[i] = Sparse.ersterDatenblock(in); }
        }
        start[c.size()] = gesamt;
        for (int i = 1; i < c.size(); i++)
            if (start[i] < start[i - 1]) throw new IOException("parts of super not in ascending order");
        // ranges: super byte range -> file and position
        record Ziel(long von, long bis, RandomAccessFile f, long dateiPos) { }
        List<Ziel> ziele = new ArrayList<>();
        Map<String, Path> pfade = new LinkedHashMap<>();
        for (String ln : namen) {
            Lp.Partition p = lp.get(ln);
            Path f = arbeit().resolve(ln + ".img");
            RandomAccessFile raf = new RandomAccessFile(f.toFile(), "rw");
            raf.setLength(p.groesse());
            offen.add(raf);
            pfade.put(ln, f);
            long basis = 0;
            for (Lp.Ausdehnung a : p.ausdehnungen()) {
                if (a.superPos() >= 0) ziele.add(new Ziel(a.superPos(), a.superPos() + a.laenge(), raf, basis));
                basis += a.laenge();
            }
        }
        ziele.sort(Comparator.comparingLong(Ziel::von));
        final int blockBytes = bs;
        long summe = 0;
        for (int i = 0; i < c.size(); i++) {
            long von = start[i] * bs, bis = start[i + 1] * bs;
            boolean noetig = false;
            for (Ziel z : ziele) if (z.von < bis && z.bis > von) noetig = true;
            if (noetig) summe += groesse(c.get(i));
        }
        long[] gelesen = {0};
        for (int i = 0; i < c.size(); i++) {
            long von = start[i] * bs, bis = start[i + 1] * bs;
            boolean noetig = false;
            for (Ziel z : ziele) if (z.von < bis && z.bis > von) noetig = true;
            if (!noetig) continue;
            final long basisGelesen = gelesen[0];
            final long summeF = summe;
            try (InputStream in = new ZaehlStrom(strom(c.get(i)), n -> log.fortschritt("super from the zip", basisGelesen + n, summeF))) {
                Sparse.strom(in, new Sparse.Besucher() {
                    final byte[] puffer = new byte[1 << 20];

                    public void roh(long block, long n, InputStream d) throws IOException {
                        long pos = block * blockBytes, ende = pos + n * blockBytes;
                        while (pos < ende) {
                            int len = (int) Math.min(puffer.length, ende - pos);
                            if (Hilfe.voll(d, puffer, 0, len) != len) throw new java.io.EOFException("sparse data too short");
                            schreibe(pos, puffer, len);
                            pos += len;
                        }
                    }

                    public void fuellung(long block, long n, int muster) throws IOException {
                        if (muster == 0) return;                       // file is zero already
                        byte[] b = new byte[blockBytes];
                        for (int j = 0; j < b.length; j++) b[j] = (byte) (muster >>> (8 * (j & 3)));
                        for (long k = 0; k < n; k++) schreibe((block + k) * blockBytes, b, b.length);
                    }

                    private void schreibe(long pos, byte[] b, int len) throws IOException {
                        for (Ziel z : ziele) {
                            long a = Math.max(pos, z.von), e = Math.min(pos + len, z.bis);
                            if (a >= e) continue;
                            z.f.seek(z.dateiPos + a - z.von);
                            z.f.write(b, (int) (a - pos), (int) (e - a));
                        }
                    }
                });
            }
            gelesen[0] += groesse(c.get(i));
        }
        for (var e : pfade.entrySet()) {
            Blockquelle q = Blockquelle.datei(e.getValue());
            offen.add(q);
            logisch.put(e.getKey(), q);
        }
    }

    /** Counts bytes read from the underlying (compressed) stream position via a callback. */
    static final class ZaehlStrom extends java.io.FilterInputStream {
        private long n;
        private final java.util.function.LongConsumer cb;

        ZaehlStrom(InputStream in, java.util.function.LongConsumer cb) { super(in); this.cb = cb; }

        public int read() throws IOException {
            int c = super.read();
            if (c >= 0) { n++; cb.accept(n); }
            return c;
        }

        public int read(byte[] b, int o, int l) throws IOException {
            int r = super.read(b, o, l);
            if (r > 0) { n += r; cb.accept(n); }
            return r;
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // file systems

    private final Map<String, Ext4> ext4 = new HashMap<>();
    private final Map<String, Map<String, BootImage.CpioEintrag>> ramdisks = new HashMap<>();

    public synchronized Ext4 ext4(String partition) throws IOException {
        String ln = logischerName(partition);
        Ext4 e = ext4.get(ln);
        if (e == null) {
            Blockquelle q = logisch(List.of(ln)).get(ln);
            if (Hilfe.u32(q.lies(1024, 4), 0) == 0xE0F5E1E2L) throw new IOException(ln + " is erofs, not ext4");
            if (Hilfe.u16(q.lies(1024 + 56, 2), 0) != 0xEF53) throw new IOException(ln + ": not ext4");
            e = new Ext4(q);
            ext4.put(ln, e);
        }
        return e;
    }

    public synchronized Map<String, BootImage.CpioEintrag> ramdisk(String abbild) throws IOException {
        Map<String, BootImage.CpioEintrag> m = ramdisks.get(abbild);
        if (m == null) {
            m = new BootImage(lies(abbild)).ramdiskDateien();
            ramdisks.put(abbild, m);
        }
        return m;
    }

    public static InputStream bytes(byte[] b) { return new ByteArrayInputStream(b); }

    @Override
    public synchronized void close() throws IOException {
        for (Closeable c : offen) {
            try { c.close(); } catch (IOException e) { /* closing anyway */ }
        }
        offen.clear();
        if (zip != null) zip.close();
        if (arbeit != null) {
            try (var s = Files.walk(arbeit)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
            arbeit = null;
        }
    }
}
