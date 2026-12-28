package tuxling.installer;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Last used paths and slot of the GUI and the confirmed risk notice, kept in
 * ~/.config/tuxling-installer/last-used.properties. Only the keys of SCHLUESSEL are written (paths, slot, model, risk
 * confirmation, never a serial number).
 */
public final class Zuletzt {
    public static final String[] SCHLUESSEL = {"tuxling", "installer", "boot", "rootfs", "eigen", "stock", "kalibrierungen", "firmware", "debs", "sicherung",
        "slot", "risiko", "modell", "tuxling-enchilada", "eigen-enchilada"};

    private Zuletzt() { }

    public static Path datei() {
        return Path.of(System.getProperty("user.home"), ".config", "tuxling-installer", "last-used.properties");
    }

    /** Values of the known keys; missing or unreadable file: empty map. */
    public static Map<String, String> laden(Path d) {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(d, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            return Map.of();
        }
        Map<String, String> m = new LinkedHashMap<>();
        for (String k : SCHLUESSEL) {
            String v = p.getProperty(k, "").trim();
            if (!v.isEmpty()) m.put(k, v);
        }
        return m;
    }

    public static void speichern(Path d, Map<String, String> werte) throws IOException {
        Properties p = new Properties();
        for (String k : SCHLUESSEL) p.setProperty(k, werte.getOrDefault(k, "").trim());
        Files.createDirectories(d.toAbsolutePath().getParent());
        try (Writer w = Files.newBufferedWriter(d, StandardCharsets.UTF_8)) {
            p.store(w, "tuxling-installer: last used paths and slot");
        }
    }
}
