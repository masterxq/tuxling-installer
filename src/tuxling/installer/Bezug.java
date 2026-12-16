package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Where the tuxling packages come from: the releases of the image repository. A package is downloaded once into
 * <work>/images and checked against the sha256 the release names; a file that lies there is complete and checked
 * (a download in progress is <name>.part and is continued). Nothing is deleted without being asked
 * (aufraeumen).
 */
public final class Bezug {
    /** Release list (GitHub API); the system property tuxling.releases names another one. */
    public static final String QUELLE = "https://api.github.com/repos/masterxq/tuxling-image/releases?per_page=30";
    public static final String NEUESTE = "latest";

    /** One release with a package for the model. lokal: the checked file in <work>/images, null = not downloaded. */
    public record Ausgabe(String fassung, String datum, String datei, long bytes, String url, String sha256, String summenUrl,
                          boolean neueste, Path lokal) {
        public String text() {
            return "tuxling " + fassung + (neueste ? " (latest)" : "") + (datum.isEmpty() ? "" : ", " + datum) + ", " + Hilfe.groesse(bytes)
                    + (lokal != null ? ", downloaded" : "");
        }
    }

    private Bezug() { }

    public static Path ordner(Path arbeit) { return arbeit.resolve("images"); }

    static String quelle() { return System.getProperty("tuxling.releases", QUELLE); }

    /** A value of --tuxling that names a release instead of a file: latest, 20261216.0645, v20261216.0645. */
    public static boolean istWahl(String s) { return s.equals(NEUESTE) || s.matches("v?[0-9]{8}\\.[0-9]{4}"); }

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    private static HttpRequest.Builder anfrage(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "tuxling-installer");
    }

    private static String hole(String url) throws IOException {
        try {
            HttpResponse<String> r = client().send(anfrage(url).timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() != 200) throw new IOException(url + ": HTTP " + r.statusCode());
            return r.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(url + ": interrupted");
        } catch (IllegalArgumentException e) {
            throw new IOException(url + ": " + e.getMessage());
        }
    }

    /** Releases with a package for the model, newest first (as the release list gives them). */
    public static List<Ausgabe> liste(String modell, Path arbeit) throws IOException {
        return parse(hole(quelle()), modell, arbeit);
    }

    public static List<Ausgabe> parse(String json, String modell, Path arbeit) throws IOException {
        List<Ausgabe> l = new ArrayList<>();
        for (Object o : Json.liste(Json.lies(json), "release list")) {
            Map<String, Object> r = Json.objekt(o, "release");
            if (Json.wahr(r, "draft", false) || Json.wahr(r, "prerelease", false)) continue;
            String tag = Json.text(r, "tag_name", ""), fassung = tag.startsWith("v") ? tag.substring(1) : tag;
            String name = "tuxling-" + modell + "-" + fassung + ".zip", url = null, sha = null, summen = null;
            long bytes = -1;
            for (Object x : Json.liste(r.get("assets"), "assets")) {
                Map<String, Object> as = Json.objekt(x, "asset");
                String n = Json.text(as, "name", "");
                if (n.equals("SHA256SUMS")) summen = Json.text(as, "browser_download_url", null);
                if (!n.equals(name)) continue;
                url = Json.text(as, "browser_download_url", null);
                bytes = Json.zahl(as, "size", -1);
                String d = Json.text(as, "digest", "");
                if (d.matches("sha256:[0-9a-f]{64}")) sha = d.substring(7);
            }
            if (url == null || bytes < 0 || !url.startsWith("https://") && !url.startsWith("http://127.0.0.1:")) continue;
            if (sha == null && summen == null) continue;
            Path lokal = ordner(arbeit).resolve(name);
            boolean da = Files.isRegularFile(lokal) && Files.size(lokal) == bytes;
            String datum = Json.text(r, "published_at", "");
            l.add(new Ausgabe(fassung, datum.length() >= 10 ? datum.substring(0, 10) : "", name, bytes, url, sha, summen, l.isEmpty(),
                    da ? lokal : null));
        }
        return l;
    }

    /** Packages for the model that lie in <work>/images, newest name first. */
    public static List<Path> vorhanden(String modell, Path arbeit) throws IOException {
        Path o = ordner(arbeit);
        if (!Files.isDirectory(o)) return List.of();
        try (Stream<Path> s = Files.list(o)) {
            return s.filter(p -> p.getFileName().toString().matches("tuxling-" + modell + "-.+\\.zip") && Files.isRegularFile(p))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList();
        }
    }

    /** Bytes of everything in <work>/images (packages and downloads in progress). */
    public static long belegt(Path arbeit) throws IOException {
        Path o = ordner(arbeit);
        if (!Files.isDirectory(o)) return 0;
        long n = 0;
        try (Stream<Path> s = Files.list(o)) {
            for (Path p : s.toList()) if (Files.isRegularFile(p)) n += Files.size(p);
        }
        return n;
    }

    /** Deletes every file in <work>/images except behalten (may be null); returns the freed bytes. */
    public static long aufraeumen(Path arbeit, Path behalten) throws IOException {
        Path o = ordner(arbeit);
        if (!Files.isDirectory(o)) return 0;
        long n = 0;
        try (Stream<Path> s = Files.list(o)) {
            for (Path p : s.toList()) {
                if (!Files.isRegularFile(p) || behalten != null && p.toAbsolutePath().equals(behalten.toAbsolutePath())) continue;
                n += Files.size(p);
                Files.delete(p);
            }
        }
        return n;
    }

    private static String summe(Ausgabe a) throws IOException {
        if (a.sha256() != null) return a.sha256();
        for (String z : hole(a.summenUrl()).split("\n")) {
            String[] t = z.trim().split("\\s+");
            if (t.length == 2 && t[1].replaceFirst("^\\*", "").equals(a.datei()) && t[0].matches("[0-9a-f]{64}")) return t[0];
        }
        throw new IOException("SHA256SUMS of tuxling " + a.fassung() + " does not name " + a.datei());
    }

    /**
     * The package of a release as a checked file in <work>/images: taken as it lies there, else downloaded (a
     * download in progress is continued) and checked against the sha256 of the release.
     */
    public static Path lade(Ausgabe a, Path arbeit, Meldung log) throws IOException {
        Path o = Files.createDirectories(ordner(arbeit)), ziel = o.resolve(a.datei()), teil = o.resolve(a.datei() + ".part");
        if (Files.isRegularFile(ziel) && Files.size(ziel) == a.bytes()) return ziel;
        String soll = summe(a);
        long da = Files.isRegularFile(teil) ? Files.size(teil) : 0;
        if (da > a.bytes()) { Files.delete(teil); da = 0; }
        if (da < a.bytes()) {
            log.info((da > 0 ? "Continuing the download of " : "Downloading ") + a.datei() + " (" + Hilfe.groesse(a.bytes()) + ") to " + o);
            HttpRequest.Builder q = anfrage(a.url());
            if (da > 0) q.header("Range", "bytes=" + da + "-");
            try {
                HttpResponse<InputStream> r = client().send(q.build(), HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream in = r.body()) {
                    if (r.statusCode() == 200) da = 0;
                    else if (r.statusCode() != 206 || da == 0) throw new IOException(a.url() + ": HTTP " + r.statusCode());
                    try (OutputStream out = da > 0 ? Files.newOutputStream(teil, StandardOpenOption.APPEND) : Files.newOutputStream(teil)) {
                        byte[] b = new byte[1 << 20];
                        long n = da;
                        for (int k; (k = in.read(b)) > 0; ) {
                            out.write(b, 0, k);
                            n += k;
                            log.fortschritt("Download " + a.datei(), n, a.bytes());
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("download interrupted; the next run continues it");
            } catch (IOException e) {
                throw new IOException("download of " + a.datei() + " stopped (" + e.getMessage() + "); the next run continues it");
            }
            if (Files.size(teil) != a.bytes())
                throw new IOException(a.datei() + ": " + Files.size(teil) + " of " + a.bytes() + " bytes received; the next run continues the download");
        }
        String ist = Ausschnitt.ganz(teil).sha256(log, "Checksum " + a.datei());
        if (!ist.equals(soll)) {
            Files.delete(teil);
            throw new IOException(a.datei() + " has sha256 " + ist + ", the release says " + soll + "; the download was deleted");
        }
        Files.move(teil, ziel, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        log.info(a.datei() + ": sha256 matches the release, kept in " + o);
        return ziel;
    }

    /**
     * --tuxling latest|<version>: the file of that release. Without network the package in <work>/images is taken
     * (for latest the newest one there, with a warning).
     */
    public static Path waehle(String wahl, String modell, Path arbeit, Meldung log) throws IOException {
        String fassung = wahl.startsWith("v") ? wahl.substring(1) : wahl;
        List<Ausgabe> l;
        try {
            l = liste(modell, arbeit);
        } catch (IOException e) {
            List<Path> v = vorhanden(modell, arbeit);
            Path p = wahl.equals(NEUESTE) ? (v.isEmpty() ? null : v.get(0)) : ordner(arbeit).resolve("tuxling-" + modell + "-" + fassung + ".zip");
            if (p == null || !Files.isRegularFile(p))
                throw new IOException("release list not loaded (" + e.getMessage() + ") and no such package in " + ordner(arbeit));
            log.warnung("release list not loaded (" + e.getMessage() + "), taking " + p);
            return p;
        }
        for (Ausgabe a : l) if (wahl.equals(NEUESTE) ? a.neueste() : a.fassung().equals(fassung)) return lade(a, arbeit, log);
        throw new IOException(wahl.equals(NEUESTE) ? "no release with a package for " + modell : "no release " + fassung + " with a package for " + modell);
    }
}
