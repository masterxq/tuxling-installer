package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * The calibration archive: a flat tar.gz with the results of the generators (camera tunings, speech parameters).
 * It is not part of the installer; the user keeps it next to the work folder. Files are found by name.
 */
public final class Kalibrierungen {
    public final Map<String, byte[]> dateien;
    public final Path pfad;

    private Kalibrierungen(Path pfad, Map<String, byte[]> d) {
        this.pfad = pfad;
        this.dateien = d;
    }

    public static Kalibrierungen keine() { return new Kalibrierungen(null, Map.of()); }

    public static Kalibrierungen lies(Path p) throws IOException {
        Map<String, byte[]> m = new TreeMap<>();
        try (InputStream in = new GZIPInputStream(Files.newInputStream(p))) {
            for (var e : Tar.lies(in).entrySet()) {
                String n = e.getKey().replaceFirst("^\\./", "");
                if (n.contains("/")) throw new IOException(p + ": " + n + " lies in a folder (the archive is flat)");
                m.put(n, e.getValue());
            }
        }
        return new Kalibrierungen(p, m);
    }

    /** All file names the components ask for, in component order. */
    public static List<String> namen(List<Komponente> ks) {
        List<String> l = new ArrayList<>();
        for (Komponente k : ks) for (String n : k.kalibrierungen()) if (!l.contains(n)) l.add(n);
        return l;
    }

    public List<String> fehlend(List<Komponente> ks) {
        List<String> l = new ArrayList<>();
        for (String n : namen(ks)) if (!dateien.containsKey(n)) l.add(n);
        return l;
    }

    /** Components that can be built with this archive. */
    public boolean verfuegbar(Komponente k) {
        for (String n : k.kalibrierungen()) if (!dateien.containsKey(n)) return false;
        return true;
    }

    /** What works badly without the missing files: component id -> title. */
    public Map<String, String> betroffen(List<Komponente> ks) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Komponente k : ks) if (!verfuegbar(k)) m.put(k.id, k.titel);
        return m;
    }
}
