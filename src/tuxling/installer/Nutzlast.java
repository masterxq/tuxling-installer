package tuxling.installer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Builds the content of vendor_boot_<slot> (docs/interface.md, section 1): header, tar payload, manifest. */
public final class Nutzlast {
    public static final int KOPF = 4096;
    public static final long PARTITION = 64L * 1024 * 1024;

    public record Datei(String komponente, String quelle, String ziel, int modus, byte[] daten, String sha256) { }

    public record Ergebnis(byte[] abbild, String fassung, List<String> komponenten, long nutzlastBytes,
                           String nutzlastSha256, List<Datei> dateien) { }

    private record Gelesen(Komponente k, Komponente.Eintrag e, String name, byte[] daten, String sha) { }

    private Nutzlast() { }

    /**
     * p: source of the stock files; kal: files of the calibration archive (name -> content), may be empty;
     * components that need missing calibration files must not be in auswahl (Kalibrierungen.verfuegbar).
     */
    public static Ergebnis baue(Stockquelle p, List<Komponente> auswahl, Map<String, byte[]> kal, String version,
                                Meldung log) throws IOException {
        // logical partitions in one go (from a zip: one pass over the needed chunks)
        Set<String> parts = new LinkedHashSet<>();
        for (Komponente k : auswahl) for (Komponente.Eintrag e : k.eintraege) if (e.art().equals("ext4")) parts.add(e.ort());
        if (!parts.isEmpty()) {
            log.info("Reading from super: " + String.join(", ", parts));
            p.logisch(parts);
        }
        List<Gelesen> gelesen = new ArrayList<>();
        for (Komponente k : auswahl) {
            for (Komponente.Eintrag e : k.eintraege) {
                for (var f : quelle(p, e, kal).entrySet())
                    gelesen.add(new Gelesen(k, e, f.getKey(), f.getValue(), Hilfe.sha256(f.getValue())));
            }
        }
        String fassung = fassung(p, gelesen);
        log.info("Stock version of the files: " + fassung);
        List<Datei> dateien = new ArrayList<>();
        Map<String, Datei> nachZiel = new TreeMap<>();
        for (Gelesen g : gelesen) {
            byte[] d = g.daten;
            Komponente.Eintrag e = g.e;
            String sha = g.sha;
            String ziel = e.muster() ? e.ziel() + g.name : e.ziel();
            Datei x = new Datei(g.k.id, e.quelle() + (e.muster() ? " (" + g.name + ")" : ""), ziel, e.modus(), d, sha);
            if (nachZiel.put(ziel, x) != null) throw new IOException("target " + ziel + " twice");
            dateien.add(x);
        }
        List<String> komponenten = new ArrayList<>();
        for (Komponente k : auswahl) komponenten.add(k.id);
        List<String> kopfzeilen = List.of("LISBON-STOCK 1", "format=1", "stock=" + fassung, "installer=" + version,
                "kompression=none", "komponenten=" + String.join(",", komponenten));
        StringBuilder man = new StringBuilder();
        for (String z : kopfzeilen) man.append(z).append('\n');
        for (Datei d : nachZiel.values()) man.append(d.sha256).append("  ").append(d.ziel).append('\n');
        Tar tar = new Tar(0);
        tar.datei("stock.manifest", 0644, man.toString().getBytes(StandardCharsets.UTF_8));
        for (Datei d : nachZiel.values()) tar.datei(d.ziel, d.modus, d.daten);
        byte[] nutz = tar.fertig();
        String sha = Hilfe.sha256(nutz);
        StringBuilder kopf = new StringBuilder();
        for (int i = 0; i < kopfzeilen.size(); i++) {
            kopf.append(kopfzeilen.get(i)).append('\n');
            if (i == 4) {
                kopf.append("nutzlast_bytes=").append(nutz.length).append('\n');
                kopf.append("nutzlast_sha256=").append(sha).append('\n');
            }
        }
        byte[] k = kopf.toString().getBytes(StandardCharsets.US_ASCII);
        if (k.length >= KOPF) throw new IOException("header too long");
        long gesamt = KOPF + (long) nutz.length;
        if (gesamt > PARTITION)
            throw new IOException("payload uncompressed " + Hilfe.groesse(gesamt) + ", vendor_boot holds "
                    + Hilfe.groesse(PARTITION) + " (xz would be needed, not built in)");
        byte[] abbild = new byte[(int) gesamt];
        System.arraycopy(k, 0, abbild, 0, k.length);
        System.arraycopy(nutz, 0, abbild, KOPF, nutz.length);
        return new Ergebnis(abbild, fassung, komponenten, nutz.length, sha, dateien);
    }

    /** Files of one entry: name (pattern match or last path component) -> content. */
    static Map<String, byte[]> quelle(Stockquelle p, Komponente.Eintrag e, Map<String, byte[]> kal) throws IOException {
        Map<String, byte[]> r = new TreeMap<>();
        switch (e.art()) {
            case "ext4": {
                Ext4 fs = p.ext4(e.ort());
                String pfad = e.pfad();
                if (e.muster()) {
                    int s = pfad.lastIndexOf('/');
                    Ext4.Inode dir = fs.suche(pfad.substring(0, Math.max(1, s)));
                    if (dir == null || !dir.istVerzeichnis()) throw new IOException(e.quelle() + ": folder missing");
                    for (Ext4.DirEintrag d : fs.liste(dir)) {
                        if (!Komponente.passt(pfad.substring(s + 1), d.name())) continue;
                        Ext4.Inode in = fs.inode(d.inode());
                        if (!in.istDatei()) throw new IOException(e.quelle() + ": " + d.name() + " is not a file");
                        r.put(d.name(), fs.lies(in));
                    }
                    if (r.isEmpty()) throw new IOException(e.quelle() + ": no file matches");
                } else {
                    Ext4.Inode in = fs.suche(pfad);
                    if (in == null) throw new IOException(e.quelle() + ": missing");
                    if (!in.istDatei()) throw new IOException(e.quelle() + ": not a file");
                    r.put(name(pfad), fs.lies(in));
                }
                break;
            }
            case "ramdisk": {
                BootImage.CpioEintrag c = p.ramdisk(e.ort()).get(e.pfad().replaceFirst("^/+", ""));
                if (c == null || !c.istDatei()) throw new IOException(e.quelle() + ": missing or not a file");
                r.put(name(e.pfad()), c.daten());
                break;
            }
            case "abbild":
                r.put(e.ort(), p.lies(e.ort()));
                break;
            case "kalibrierung": {
                byte[] d = kal.get(e.ort());
                if (d == null) throw new IOException(e.ort() + " missing in the calibration archive");
                r.put(e.ort(), d);
                break;
            }
            default:
                throw new IOException("source " + e.art() + " unknown");
        }
        return r;
    }

    private static String name(String p) { return p.substring(p.lastIndexOf('/') + 1); }

    /**
     * The stock version whose expected checksums all match. The version named in flashfile.xml is tried first,
     * then every other known version (another region with the same images passes this way).
     */
    private static String fassung(Stockquelle p, List<Gelesen> gelesen) throws IOException {
        Set<String> kandidaten = new LinkedHashSet<>();
        if (!p.fassung().isEmpty()) kandidaten.add(p.fassung());
        for (Gelesen g : gelesen) kandidaten.addAll(g.e.sha256().keySet());
        Map<String, List<String>> fehler = new LinkedHashMap<>();
        for (String f : kandidaten) {
            List<String> l = abweichungen(gelesen, f);
            if (l.isEmpty()) return f;
            fehler.put(f, l);
        }
        StringBuilder b = new StringBuilder("The files match no supported stock version.");
        for (var x : fehler.entrySet()) {
            b.append("\n  against ").append(x.getKey()).append(": ").append(x.getValue().size()).append(" deviations");
            for (String s : x.getValue().subList(0, Math.min(8, x.getValue().size()))) b.append("\n    ").append(s);
        }
        throw new IOException(b.toString());
    }

    static List<String> abweichungen(List<Gelesen> gelesen, String fassung) {
        List<String> l = new ArrayList<>();
        Map<Komponente.Eintrag, Set<String>> gesehen = new HashMap<>();
        for (Gelesen g : gelesen) {
            Object soll = g.e.sha256().get(fassung);
            if (g.e.muster()) {
                gesehen.computeIfAbsent(g.e, x -> new LinkedHashSet<>()).add(g.name);
                if (!(soll instanceof Map)) { l.add(g.e.quelle() + ": no checksums for " + fassung); continue; }
                Object s = ((Map<?, ?>) soll).get(g.name);
                if (s == null) l.add(g.e.quelle() + ": " + g.name + " unexpected");
                else if (!s.equals(g.sha)) l.add(g.e.quelle() + ": " + g.name + " sha256 " + g.sha);
            } else {
                if (soll == null) l.add(g.e.quelle() + ": no checksum for " + fassung);
                else if (!soll.equals(g.sha)) l.add(g.e.quelle() + ": sha256 " + g.sha);
            }
        }
        for (var x : gesehen.entrySet()) {
            Object soll = x.getKey().sha256().get(fassung);
            if (soll instanceof Map)
                for (Object n : ((Map<?, ?>) soll).keySet())
                    if (!x.getValue().contains(n)) l.add(x.getKey().quelle() + ": " + n + " missing");
        }
        return l;
    }

    /** For a new stock version: the checksums of all entries as they are in this package (JSON fragments). */
    public static Map<Komponente.Eintrag, Object> istPruefsummen(Stockquelle p, Collection<Komponente> ks,
                                                                 Map<String, byte[]> kal) throws IOException {
        Set<String> parts = new LinkedHashSet<>();
        for (Komponente k : ks) for (Komponente.Eintrag e : k.eintraege) if (e.art().equals("ext4")) parts.add(e.ort());
        if (!parts.isEmpty()) p.logisch(parts);
        Map<Komponente.Eintrag, Object> r = new LinkedHashMap<>();
        for (Komponente k : ks) {
            for (Komponente.Eintrag e : k.eintraege) {
                if (e.art().equals("kalibrierung") && !kal.containsKey(e.ort())) continue;
                Map<String, byte[]> q = quelle(p, e, kal);
                if (e.muster()) {
                    Map<String, String> m = new TreeMap<>();
                    for (var f : q.entrySet()) m.put(f.getKey(), Hilfe.sha256(f.getValue()));
                    r.put(e, m);
                } else {
                    r.put(e, Hilfe.sha256(q.values().iterator().next()));
                }
            }
        }
        return r;
    }
}
