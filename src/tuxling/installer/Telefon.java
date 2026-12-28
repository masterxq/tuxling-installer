package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The installer image on the phone, spoken to over fastboot (docs/interface.md, section 3): reading partitions,
 * protected writes, streams in checked chunks, settings. All data goes through "fastboot stage" and
 * "fastboot get_staged" with files in the work folder.
 */
public final class Telefon {
    public final Fastboot fb;
    private final Path arbeit;
    private final Meldung log;
    private long maxDownload = -1;
    /** Retries of a chunk after a failed transfer or a wrong checksum. */
    static final int VERSUCHE = 4;

    public Telefon(Fastboot fb, Path arbeit, Meldung log) throws IOException {
        this.fb = fb;
        this.arbeit = Files.createDirectories(arbeit);
        this.log = log;
    }

    public long maxDownload() throws IOException {
        if (maxDownload < 0) {
            String s = fb.getvar("max-download-size").orElseThrow(() -> new IOException("max-download-size unknown"));
            maxDownload = Hilfe.zahl(s);
        }
        return maxDownload;
    }

    /** key=value lines of "oem inhalt". */
    public Map<String, String> inhalt() throws IOException {
        return schluessel(fb.oem(300, "inhalt"));
    }

    static Map<String, String> schluessel(List<String> zeilen) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String z : zeilen) {
            int i = z.indexOf('=');
            if (i > 0) m.merge(z.substring(0, i), z.substring(i + 1), String::concat);
        }
        return m;
    }

    /** Space separated key=value pairs of INFO lines (stream answers). */
    static Map<String, String> felder(List<String> zeilen) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String z : zeilen)
            for (String w : z.trim().split("\\s+")) {
                int i = w.indexOf('=');
                if (i > 0) m.put(w.substring(0, i), w.substring(i + 1));
            }
        return m;
    }

    public long groesse(String partition) throws IOException {
        String s = fb.getvar("partition-size:" + partition).orElseThrow(() -> new IOException(partition + ": unknown partition"));
        return Hilfe.zahl(s);
    }

    /** Reads bytes of a partition (at most max-download-size per call). */
    public byte[] lies(String partition, long pos, int len) throws IOException {
        Path f = arbeit.resolve("gelesen.bin");
        IOException letzter = null;
        for (int v = 0; v < VERSUCHE; v++) {
            try {
                fb.oem(120, "lesen", partition, Long.toString(pos), Integer.toString(len));
                fb.getStaged(f);
                byte[] d = Files.readAllBytes(f);
                if (d.length != len) throw new IOException(partition + ": " + d.length + " instead of " + len + " bytes read");
                return d;
            } catch (Fastboot.Abgelehnt e) {
                throw e;
            } catch (IOException e) {
                letzter = e;
                pause();
            } finally {
                Files.deleteIfExists(f);
            }
        }
        throw letzter;
    }

    public String pruefsumme(String partition, long pos, long len) throws IOException {
        Map<String, String> m = schluessel(fb.oem(600, "pruefsumme", partition, Long.toString(pos), Long.toString(len)));
        String s = m.get("sha256");
        if (s == null) throw new IOException(partition + ": no checksum");
        return s;
    }

    /** Copies a partition (first bytes) to a file, checked against the sha256 the phone computes. */
    public String sichere(String partition, long bytes, Path ziel) throws IOException {
        return sichere(partition, bytes, ziel, null);
    }

    /** As above; erwartet: sha256 the phone computed before (null: computed after the copy). */
    public String sichere(String partition, long bytes, Path ziel, String erwartet) throws IOException {
        long chunk = Math.min(maxDownload(), 64L << 20);
        MessageDigest md = Hilfe.sha256();
        try (OutputStream out = Files.newOutputStream(ziel)) {
            for (long pos = 0; pos < bytes; pos += chunk) {
                int n = (int) Math.min(chunk, bytes - pos);
                byte[] d = lies(partition, pos, n);
                md.update(d);
                out.write(d);
                log.fortschritt("Backup " + partition, pos + n, bytes);
            }
        }
        String sha = Hilfe.hex(md.digest());
        String tel = erwartet != null ? erwartet : pruefsumme(partition, 0, bytes);
        if (!sha.equals(tel)) throw new IOException("Backup " + partition + ": checksum on the PC " + sha + ", on the phone " + tel);
        return sha;
    }

    /** Protected write of a whole raw image (the phone reads it back). */
    public void flash(String partition, Path datei) throws IOException {
        if (Files.size(datei) > maxDownload())
            throw new IOException(datei + " is larger than max-download-size (" + maxDownload() + ")");
        fb.pruefe(900, false, "flash", partition, datei.toString());
    }

    public void kopieren(String name, long bytes, String sha256) throws IOException {
        fb.oem(900, "kopieren", name, Long.toString(bytes), sha256);
    }

    public List<String> gptUserdata(long bytes) throws IOException {
        return fb.oem(120, "gpt-userdata", Long.toString(bytes));
    }

    /** key=value file, applied to the root file system; the file is deleted afterwards. */
    public List<String> einstellungen(String text) throws IOException {
        Path f = arbeit.resolve("einstellungen.txt");
        try {
            Files.writeString(f, text, StandardCharsets.UTF_8);
            f.toFile().setReadable(false, false);
            f.toFile().setReadable(true, true);
            fb.stage(f);
        } finally {
            Files.deleteIfExists(f);
        }
        return fb.oem(300, "einstellungen");
    }

    public void protokoll(Path ziel) throws IOException {
        fb.oem(60, "protokoll");
        fb.getStaged(ziel);
    }

    /**
     * Sends a file as stream <art> in chunks of at most max-download-size. Each chunk is checked on the phone before
     * it goes to the target; a failed chunk is sent again. A stream already running with the same length and
     * checksum (after a broken connection or a restart of the installer) is resumed at the chunk the phone expects.
     * Returns the INFO lines of strom-ende.
     */
    public List<String> strom(String art, Path datei, String sha256, String titel) throws IOException {
        return strom(art, Ausschnitt.ganz(datei), sha256, titel);
    }

    /** As above for a range of a file (root file system inside a tuxling package). */
    public List<String> strom(String art, Ausschnitt quelle, String sha256, String titel) throws IOException {
        Path datei = quelle.datei();
        long bytes = quelle.bytes(), basis = quelle.start();
        long chunk = maxDownload();
        Map<String, String> st = felder(fb.oem(900, "strom-start", art, Long.toString(bytes), sha256));
        long naechstes = Long.parseLong(st.getOrDefault("naechstes", "0"));
        if (naechstes > 0) log.info("  " + titel + ": resumes at chunk " + (naechstes + 1) + "");
        long stuecke = (bytes + chunk - 1) / chunk;
        Path f = arbeit.resolve("stueck.bin");
        byte[] puffer = new byte[(int) Math.min(chunk, 64L << 20)];
        try (var ch = java.nio.channels.FileChannel.open(datei)) {
            for (long i = naechstes; i < stuecke; i++) {
                long pos = i * chunk;
                long n = Math.min(chunk, bytes - pos);
                MessageDigest md = Hilfe.sha256();
                try (OutputStream out = Files.newOutputStream(f)) {
                    long kopiert = 0;
                    while (kopiert < n) {
                        int m = (int) Math.min(puffer.length, n - kopiert);
                        var bb = java.nio.ByteBuffer.wrap(puffer, 0, m);
                        while (bb.hasRemaining()) if (ch.read(bb, basis + pos + kopiert + bb.position()) < 0) throw new IOException(datei + " ends early");
                        md.update(puffer, 0, m);
                        out.write(puffer, 0, m);
                        kopiert += m;
                    }
                }
                String sha = Hilfe.hex(md.digest());
                IOException letzter = null;
                int v;
                for (v = 0; v < VERSUCHE; v++) {
                    try {
                        fb.stage(f);
                        fb.oem(3600, "strom-stueck", Long.toString(i), Long.toString(n), sha);
                        break;
                    } catch (IOException e) {
                        letzter = e;
                        log.warnung(titel + ": chunk " + (i + 1) + "/" + stuecke + " not taken (" + e.getMessage() + "), sending again");
                        if (e.getMessage() != null && e.getMessage().startsWith("target ended")) throw e;
                        // after a broken connection the phone tells where to continue
                        try {
                            Map<String, String> s2 = felder(fb.oem(60, "strom-start", art, Long.toString(bytes), sha256));
                            long w = Long.parseLong(s2.getOrDefault("naechstes", "-1"));
                            if (w == i + 1) { letzter = null; break; }
                            if (w != i) throw new IOException("the phone expects chunk " + (w + 1) + " instead of " + (i + 1));
                        } catch (Fastboot.Abgelehnt a) {
                            throw a;
                        } catch (IOException x) {
                            pause();
                        }
                    }
                }
                if (v == VERSUCHE && letzter != null) throw letzter;
                log.fortschritt(titel, pos + n, bytes);
                log.info("  " + titel + ": chunk " + (i + 1) + "/" + stuecke + ", " + Hilfe.groesse(n) + ", sha256 checked");
            }
        } finally {
            Files.deleteIfExists(f);
        }
        return fb.oem(7200, "strom-ende");
    }

    /** Reads stream <art> from the phone into a file (backup), chunk by chunk with checksums. */
    public void lesestrom(String art, Path ziel, String titel) throws IOException {
        fb.oem(60, "lesestrom-start", art);
        long chunk = Math.min(maxDownload(), 64L << 20), gesamt = 0;
        Path f = arbeit.resolve("lesestueck.bin");
        try (OutputStream out = Files.newOutputStream(ziel)) {
            for (long i = 0; ; i++) {
                Map<String, String> m = null;
                IOException letzter = null;
                for (int v = 0; v < VERSUCHE && m == null; v++) {
                    try {
                        Map<String, String> x = felder(fb.oem(3600, "lesestrom", Long.toString(i), Long.toString(chunk)));
                        fb.getStaged(f);
                        byte[] d = Files.readAllBytes(f);
                        if (!Hilfe.sha256(d).equals(x.get("sha256"))) throw new IOException("wrong checksum");
                        out.write(d);
                        gesamt += d.length;
                        m = x;
                    } catch (Fastboot.Abgelehnt e) {
                        throw e;
                    } catch (IOException e) {
                        letzter = e;
                        pause();
                    }
                }
                if (m == null) throw letzter;
                log.fortschritt(titel, gesamt, -1);
                if ("1".equals(m.get("ende"))) break;
            }
        } finally {
            Files.deleteIfExists(f);
        }
    }

    /** Longer than the time after which the phone gives up a request nobody reads (stale answers). */
    private static void pause() throws IOException {
        try {
            Thread.sleep(5 * Ablauf.SEKUNDE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("cancelled");
        }
    }

    /** Reads a whole stream of bytes from an input (helper for files sent as a stream). */
    static String sha256(Path p, Meldung log, String titel) throws IOException {
        MessageDigest md = Hilfe.sha256();
        long g = Files.size(p), n = 0;
        byte[] b = new byte[1 << 20];
        try (InputStream in = Files.newInputStream(p)) {
            for (int r; (r = in.read(b)) > 0; ) {
                md.update(b, 0, r);
                n += r;
                log.fortschritt(titel, n, g);
            }
        }
        return Hilfe.hex(md.digest());
    }
}
