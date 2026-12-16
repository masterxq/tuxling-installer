package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One component of the stock data, read from its JSON description (resource komponenten/<id>.json). A file entry
 * names the source, the target below the payload tree and the expected sha256 per stock version.
 *
 * Source forms:
 *   ext4:<logical partition>:<path>        file in an ext4 partition in super; the last path component may be a
 *                                          pattern with * and ?, then the target ends with / and sha256 maps
 *                                          every matched name to its checksum (the set must match exactly)
 *   ramdisk:<image>:<path>                 file in the ramdisk of a boot image of the package
 *   abbild:<image>                         a whole image file of the package
 *   kalibrierung:<file name>               file of the calibration archive (flat tar.gz, results of the generators
 *                                          that do not run in the installer; not part of the installer)
 * Option: "modus" (octal, default 644). Files are taken whole and unchanged.
 */
public final class Komponente {
    public final String id, titel;
    public final boolean standard;
    public final List<Eintrag> eintraege = new ArrayList<>();

    public record Eintrag(String art, String ort, String pfad, String ziel, int modus, Map<String, Object> sha256) {
        public boolean muster() { return pfad != null && (pfad.contains("*") || pfad.contains("?")); }

        public String quelle() { return art + ":" + ort + (pfad != null ? ":" + pfad : ""); }
    }

    /** Component ids in order, from the resource komponenten/liste.txt (one id per line). */
    public static List<String> ids() throws IOException {
        String t = ressourceText("komponenten/liste.txt");
        if (t == null) throw new IOException("komponenten/liste.txt missing in the jar");
        List<String> l = new ArrayList<>();
        for (String z : t.split("\n")) {
            z = z.replaceAll("#.*", "").trim();
            if (!z.isEmpty()) l.add(z);
        }
        return l;
    }

    public Komponente(Map<String, Object> j) {
        id = Json.text(j, "id", null);
        titel = Json.text(j, "titel", id);
        standard = Json.wahr(j, "standard", true);
        for (Object o : Json.liste(j.get("dateien"), id + ".dateien")) {
            Map<String, Object> e = Json.objekt(o, id);
            String q = Json.text(e, "quelle", null);
            String[] t = q.split(":", 3);
            String art = t[0];
            if (!List.of("ext4", "ramdisk", "abbild", "kalibrierung").contains(art))
                throw new IllegalArgumentException(id + ": source " + q + " unknown");
            if (art.equals("abbild") || art.equals("kalibrierung") ? t.length != 2 : t.length != 3)
                throw new IllegalArgumentException(id + ": source " + q + " malformed");
            String ziel = Json.text(e, "ziel", null);
            if (ziel.startsWith("/") || ziel.contains("..")) throw new IllegalArgumentException(id + ": target " + ziel);
            for (String k : e.keySet())
                if (!List.of("quelle", "ziel", "modus", "sha256").contains(k))
                    throw new IllegalArgumentException(id + ": key " + k + " unknown (whole files only)");
            Map<String, Object> sha = e.containsKey("sha256") ? Json.objekt(e.get("sha256"), id) : Map.of();
            Eintrag x = new Eintrag(art, t[1], t.length > 2 ? t[2] : null, ziel,
                    Integer.parseInt(Json.text(e, "modus", "644"), 8), sha);
            if (x.muster() != ziel.endsWith("/"))
                throw new IllegalArgumentException(id + ": target " + ziel + " must end in / for a pattern (and only then)");
            eintraege.add(x);
        }
    }

    /** All component descriptions from the jar (resource komponenten/<id>.json), in the order of liste.txt. */
    public static List<Komponente> alle() throws IOException {
        List<Komponente> l = new ArrayList<>();
        for (String id : ids()) {
            String text = ressourceText("komponenten/" + id + ".json");
            if (text == null) throw new IOException("description komponenten/" + id + ".json missing in the jar");
            Komponente k = new Komponente(Json.objekt(Json.lies(text), id));
            if (!k.id.equals(id)) throw new IOException("komponenten/" + id + ".json: id is " + k.id);
            l.add(k);
        }
        return l;
    }

    static String ressourceText(String name) throws IOException {
        try (InputStream in = Komponente.class.getResourceAsStream("/" + name)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** File names this component needs from the calibration archive. */
    public List<String> kalibrierungen() {
        List<String> l = new ArrayList<>();
        for (Eintrag e : eintraege) if (e.art.equals("kalibrierung")) l.add(e.ort);
        return l;
    }

    /** Glob with * and ? to regex. */
    static boolean passt(String muster, String name) {
        StringBuilder r = new StringBuilder();
        for (char c : muster.toCharArray()) {
            if (c == '*') r.append("[^/]*");
            else if (c == '?') r.append("[^/]");
            else r.append(java.util.regex.Pattern.quote(String.valueOf(c)));
        }
        return name.matches(r.toString());
    }
}
