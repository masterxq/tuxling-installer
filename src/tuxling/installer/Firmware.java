package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Firmware images of the stock package that go to the Linux slot: every partition with a slot suffix that
 * flashfile.xml flashes, except boot (our boot image). The positive list (partition names without slot suffix, in
 * write order) is fixed in code; the description (resource flash.json) only adds file name and checksums. Never
 * preloader, gpt, super, userdata, metadata, nvdata, never erase steps. lk is written after everything else of a run.
 *
 * An image named {@code <partition>.img} in the firmware folder (default {@code <arbeit>/firmware}) replaces the one
 * of the package or the phone, but only when its sha256 is the stock checksum of the version in use or is listed in
 * {@code bekannt.txt} of that folder (lines {@code <partition> <sha256> <version> [text]}).
 */
public final class Firmware {
    public static final List<String> POSITIV = List.of("md1img", "scp", "sspm", "spmfw", "tee", "dtbo", "gz", "audio_dsp",
            "cam_vpu1", "cam_vpu2", "cam_vpu3", "logo", "vbmeta", "vbmeta_system", "lk");
    /** Bootloader of the slot: the last write of a run, read back by the PC afterwards. */
    public static final String LK = "lk";
    /** List of known own images in the firmware folder. */
    public static final String LISTE = "bekannt.txt";

    /** sha256 and bytes per stock version. */
    public record Abbild(String partition, String datei, Map<String, Object> sha256, Map<String, Object> bytes) { }

    /** Image of the firmware folder that replaces the one of the package or the phone. */
    public record Eigenes(String partition, Path datei, long bytes, String sha256, String fassung, String herkunft) { }

    /** Result of the check of one file in the firmware folder: eigenes or fehler is set. */
    public record Befund(String datei, Eigenes eigenes, String fehler) { }

    private record Bekannt(String partition, String sha256, String fassung, String text) { }

    private Firmware() { }

    public static List<Abbild> liste() throws IOException {
        String t = Komponente.ressourceText("flash.json");
        if (t == null) throw new IOException("flash.json missing in the jar");
        List<Abbild> l = new ArrayList<>();
        for (Object o : Json.liste(Json.objekt(Json.lies(t), "flash.json").get("partitionen"), "partitionen")) {
            Map<String, Object> m = Json.objekt(o, "flash.json");
            Abbild a = new Abbild(Json.text(m, "partition", null), Json.text(m, "datei", null),
                    m.containsKey("sha256") ? Json.objekt(m.get("sha256"), "sha256") : Map.of(),
                    m.containsKey("bytes") ? Json.objekt(m.get("bytes"), "bytes") : Map.of());
            if (!POSITIV.contains(a.partition)) throw new IOException("flash.json: " + a.partition + " is not in the list of allowed partitions");
            l.add(a);
        }
        if (l.size() != POSITIV.size()) throw new IOException("flash.json: not all allowed partitions described");
        l.sort((x, y) -> POSITIV.indexOf(x.partition) - POSITIV.indexOf(y.partition));
        return l;
    }

    /** Names of the .img files in the firmware folder (without checking them). */
    public static List<String> eigeneDateien(Path ordner) throws IOException {
        if (!Files.isDirectory(ordner)) return List.of();
        try (Stream<Path> s = Files.list(ordner)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".img") && Files.isRegularFile(p))
                    .map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    /**
     * Checks every .img file of the firmware folder. fassung null: known for any stock version (check before the
     * stock data is read); otherwise only the stock checksum of this version or a list entry for it counts.
     */
    public static List<Befund> pruefeEigene(Path ordner, List<Abbild> fw, String fassung) throws IOException {
        List<Befund> l = new ArrayList<>();
        List<String> dateien = eigeneDateien(ordner);
        if (dateien.isEmpty()) return l;
        List<Bekannt> liste = bekannt(ordner.resolve(LISTE));
        for (String d : dateien) {
            String part = d.substring(0, d.length() - 4);
            Abbild a = null;
            for (Abbild x : fw) if (x.partition.equals(part)) a = x;
            if (a == null) {
                l.add(new Befund(d, null, "not a firmware partition of the target slot (allowed: " + String.join(", ", POSITIV) + ")"));
                continue;
            }
            Path p = ordner.resolve(d);
            long bytes = Files.size(p);
            if (bytes == 0) { l.add(new Befund(d, null, "empty")); continue; }
            String sha;
            try (InputStream in = Files.newInputStream(p)) { sha = Hilfe.sha256(in); }
            Eigenes e = null;
            List<String> andere = new ArrayList<>();
            for (var x : a.sha256.entrySet()) {
                if (!sha.equals(x.getValue())) continue;
                if (fassung == null || fassung.equals(x.getKey())) { e = new Eigenes(part, p, bytes, sha, x.getKey(), "Stock " + x.getKey()); break; }
                andere.add(x.getKey());
            }
            for (Bekannt b : liste) {
                if (e != null) break;
                if (!b.partition.equals(part) || !b.sha256.equals(sha)) continue;
                if (fassung == null || fassung.equals(b.fassung))
                    e = new Eigenes(part, p, bytes, sha, b.fassung, LISTE + ": " + b.fassung + (b.text.isEmpty() ? "" : ", " + b.text));
                else andere.add(b.fassung);
            }
            if (e != null) l.add(new Befund(d, e, null));
            else if (!andere.isEmpty()) l.add(new Befund(d, null, "sha256 " + sha + " belongs to " + String.join(", ", andere) + ", not to " + fassung));
            else l.add(new Befund(d, null, "sha256 " + sha + " unknown: neither a stock image nor in " + LISTE));
        }
        return l;
    }

    /** The checked images of the firmware folder by partition; any unknown file stops the run. */
    public static Map<String, Eigenes> eigene(Path ordner, List<Abbild> fw, String fassung) throws IOException {
        Map<String, Eigenes> m = new LinkedHashMap<>();
        List<String> ab = new ArrayList<>();
        for (Befund b : pruefeEigene(ordner, fw, fassung)) {
            if (b.fehler != null) ab.add(ordner.resolve(b.datei) + ": " + b.fehler);
            else m.put(b.eigenes.partition(), b.eigenes);
        }
        if (!ab.isEmpty()) throw new Ablauf.Abbruch(Ablauf.PRUEFUNG, "own firmware: " + String.join("; ", ab));
        return m;
    }

    /** bekannt.txt: "<partition> <sha256> <version> [text]" per line, # starts a comment. Missing file = empty. */
    private static List<Bekannt> bekannt(Path p) throws IOException {
        List<Bekannt> l = new ArrayList<>();
        if (!Files.isRegularFile(p)) return l;
        int nr = 0;
        for (String z : Files.readAllLines(p, StandardCharsets.UTF_8)) {
            nr++;
            int c = z.indexOf('#');
            String t = (c >= 0 ? z.substring(0, c) : z).trim();
            if (t.isEmpty()) continue;
            String[] f = t.split("\\s+", 4);
            if (f.length < 3 || !POSITIV.contains(f[0]) || !f[1].matches("[0-9a-f]{64}"))
                throw new Ablauf.Abbruch(Ablauf.AUFRUF, p + ":" + nr + ": expected <partition> <sha256> <version> [text]");
            l.add(new Bekannt(f[0], f[1], f[2], f.length > 3 ? f[3].trim() : ""));
        }
        return l;
    }

    /** Partition name in flashfile.xml without slot suffix (the package flashes slot a). */
    static String ohneSlot(String partition) {
        return partition != null && partition.matches(".*_[ab]") ? partition.substring(0, partition.length() - 2) : partition;
    }

    /**
     * Checks the images against flashfile.xml (same file for the partition, MD5) and the expected sha256; returns
     * the stock version whose checksums all match.
     */
    public static String pruefe(Paket p, List<Abbild> auswahl, Meldung log) throws IOException {
        Map<String, String> ist = new java.util.HashMap<>();
        for (Abbild a : auswahl) {
            Paket.FlashSchritt s = null;
            for (Paket.FlashSchritt f : p.flashSchritte())
                if (a.partition.equals(ohneSlot(f.partition())) && f.operation().equals("flash")) s = f;
            if (s == null) throw new IOException("flashfile.xml does not flash " + a.partition + "");
            if (!a.datei.equals(s.datei())) throw new IOException("flashfile.xml: " + a.partition + " from " + s.datei() + ", expected " + a.datei);
            byte[] d = p.lies(a.datei);
            if (s.md5() != null) {
                String md5 = Hilfe.hex(md5().digest(d));
                if (!md5.equalsIgnoreCase(s.md5())) throw new IOException(a.datei + ": MD5 " + md5 + " instead of " + s.md5() + " (flashfile.xml)");
            }
            ist.put(a.partition, Hilfe.sha256(d));
        }
        Set<String> kandidaten = new LinkedHashSet<>();
        if (!p.fassung().isEmpty()) kandidaten.add(p.fassung());
        for (Abbild a : auswahl) kandidaten.addAll(a.sha256.keySet());
        List<String> erste = null;
        for (String f : kandidaten) {
            List<String> ab = new ArrayList<>();
            for (Abbild a : auswahl) {
                Object soll = a.sha256.get(f);
                if (!ist.get(a.partition).equals(soll)) ab.add(a.datei + ": sha256 " + ist.get(a.partition));
            }
            if (ab.isEmpty()) return f;
            if (erste == null) erste = ab;
        }
        throw new IOException("firmware images match no supported stock version: " + erste);
    }

    /**
     * Firmware from the phone: the partitions of the Android slot must hold the images of this version (first
     * "bytes" bytes, sha256 computed on the phone). Then the installer image copies them to the Linux slot.
     */
    public static void pruefeTelefon(Telefon t, String androidSlot, String fassung, List<Abbild> auswahl, Meldung log)
            throws IOException {
        List<String> ab = new ArrayList<>();
        for (Abbild a : auswahl) {
            Object n = a.bytes.get(fassung), soll = a.sha256.get(fassung);
            if (!(n instanceof Number) || soll == null) { ab.add(a.partition + ": no data for " + fassung); continue; }
            String ist = t.pruefsumme(a.partition + "_" + androidSlot, 0, ((Number) n).longValue());
            if (!ist.equals(soll)) ab.add(a.partition + "_" + androidSlot + " is not " + fassung);
            else log.info("  " + a.partition + "_" + androidSlot + ": " + fassung + " (sha256 checked)");
        }
        if (!ab.isEmpty())
            throw new IOException("firmware on slot " + androidSlot + " does not match the stock data (" + fassung + "): "
                    + String.join("; ", ab) + ". Take the stock data from the image then");
    }

    public static long bytes(Abbild a, String fassung) throws IOException {
        Object n = a.bytes.get(fassung);
        if (!(n instanceof Number)) throw new IOException(a.partition + ": length for " + fassung + " missing in flash.json");
        return ((Number) n).longValue();
    }

    private static MessageDigest md5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
