package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The app choice is data: apps.list in the package repository, one app per line, fields separated by tabs:
 *   package  display name  description  models (comma separated)  preselected (yes|no)  [components]
 * The optional sixth field names Debian components (contrib, non-free; comma separated) that the phone adds to its
 * package sources before it installs the app.
 * Lines starting with # are comments. Without network the copy in the jar (res/apps.list) is used.
 */
public final class Apps {
    public static final String QUELLE = "https://raw.githubusercontent.com/masterxq/pocket-debs/main/apps.list";

    public record App(String paket, String name, String beschreibung, List<String> modelle, boolean vorausgewaehlt,
                      List<String> komponenten) { }

    /** Debian components an app may ask for. */
    public static final String KOMPONENTEN = "(contrib|non-free)(,(contrib|non-free))*";

    public record Liste(List<App> apps, String herkunft) {
        public List<App> fuer(String modell) {
            List<App> l = new ArrayList<>();
            for (App a : apps) if (a.modelle.contains(modell)) l.add(a);
            return l;
        }
    }

    private Apps() { }

    public static List<App> parse(String text) throws IOException {
        List<App> l = new ArrayList<>();
        int nr = 0;
        for (String z : text.split("\n")) {
            nr++;
            if (z.isBlank() || z.startsWith("#")) continue;
            String[] t = z.split("\t");
            if (t.length < 5 || t.length > 6 || !t[0].matches("[a-z0-9][a-z0-9+.-]+") || !t[4].matches("yes|no")
                    || (t.length == 6 && !t[5].matches(KOMPONENTEN)))
                throw new IOException("apps.list line " + nr + ": expected package, name, description, models, yes|no"
                        + " and optionally components (tab separated)");
            l.add(new App(t[0], t[1], t[2], List.of(t[3].split(",")), t[4].equals("yes"),
                    t.length == 6 ? List.of(t[5].split(",")) : List.of()));
        }
        return l;
    }

    /** The apps preselected for the model, with the components they need, into the order. */
    public static void vorauswahl(Auftrag a, Meldung log) throws IOException {
        for (App x : lade(a.appsListe, log).fuer(a.modell)) {
            if (!x.vorausgewaehlt()) continue;
            a.pakete.add(x.paket());
            for (String k : x.komponenten()) if (!a.komponenten.contains(k)) a.komponenten.add(k);
        }
    }

    /** quelle: URL, file or null (package repository); falls back to the copy in the jar. */
    public static Liste lade(String quelle, Meldung log) throws IOException {
        String q = quelle != null ? quelle : QUELLE;
        try {
            String t;
            if (q.startsWith("https://")) {
                HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
                HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(q)).timeout(Duration.ofSeconds(10)).build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode());
                t = r.body();
            } else {
                t = Files.readString(Path.of(q));
            }
            return new Liste(parse(t), q);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            if (quelle != null && !quelle.startsWith("https://")) throw new IOException(quelle + ": " + e.getMessage());
            log.warnung("app list not loaded (" + q + ": " + e.getMessage() + "), taking the built-in one");
            try (InputStream in = Apps.class.getResourceAsStream("/apps.list")) {
                if (in == null) throw new IOException("apps.list missing in the jar");
                return new Liste(parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)), "built in");
            }
        }
    }
}
