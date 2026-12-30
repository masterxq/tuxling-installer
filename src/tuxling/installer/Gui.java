package tuxling.installer;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

/**
 * Guided installation (Swing): mode, model, phone in the bootloader (checks, unlock, target slot, start of the
 * installer image), content of the phone and backup, stock data, partitions, packages and the update through this
 * PC, settings, summary with the equivalent command line, installation with progress. On the first start the risk
 * notice has to be confirmed. Every choice lands in an Auftrag; the run itself is the same
 * code as on the command line (Ablauf).
 */
public final class Gui {
    static final Color AKZENT = new Color(0xE8833A), AKZENT_HELL = new Color(0xFBEBDD), DUNKEL = new Color(0x0F1216),
            TEXT = new Color(0x23272E), GRAU = new Color(0x6B7380), LINIE = new Color(0xDDE6EE), FLAECHE = new Color(0xF5F7F9),
            OK = new Color(0x2E7D4F), WARN = new Color(0x9A5B00), WARN_HELL = new Color(0xFFF3DC), FEHLER = new Color(0xB3261E),
            FEHLER_HELL = new Color(0xFCE4E2), INFO_HELL = new Color(0xEEF3F8);
    static final String[] TITEL = {"Model", "Mode", "Connect the phone", "Phone content", "Stock data", "Partitions",
            "Packages", "Settings", "Summary", "Installation"};

    private final JFrame f = new JFrame("tuxling-installer");
    private final JPanel nav = new JPanel(), seite = new Seite();
    private final JButton zurueck = new JButton("Back"), weiter = new JButton("Next"), abbrechen = new JButton("Cancel");
    private final JLabel fussInfo = new JLabel();
    private final Auftrag a = new Auftrag();
    private final Map<String, String> zuletzt;
    private int s;
    private Geraet geraet;                 // phone as last read
    private List<String> telefone = new ArrayList<>();
    private boolean imImage, laeuft, fertig;
    private String aktivVorher;            // active slot in the bootloader before the installer image
    private Apps.Liste apps;
    private final Map<String, JCheckBox> appWahl = new LinkedHashMap<>();
    private JCheckBox verstanden;
    private boolean firmwareFehler;        // unknown image in the firmware folder
    private final JTextArea log = new JTextArea();
    private final List<JLabel> schrittMarken = new ArrayList<>();
    private final JProgressBar balken = new JProgressBar(0, 1000);
    private final JLabel status = new JLabel(" ");
    private String pin2 = "";
    private Erkennung.Ergebnis erkennung;  // content of the slots (bootloader: both, installer image: the other one)
    private boolean erkennungLaeuft;
    private final JCheckBox sicherungGeraet = new JCheckBox("", true), sicherungRootfs = new JCheckBox("Root file system area (/mobian as tar.gz)", false);

    private Gui() {
        zuletzt = new LinkedHashMap<>(Zuletzt.laden(Zuletzt.datei()));
        waehleModell(Enchilada.MODELL.equals(zuletzt.get("modell")) ? Enchilada.MODELL : "lisbon");
        if (zuletzt.containsKey("stock")) a.stock = zuletzt.get("stock");
        if (!a.stock.equals("phone") && !a.stock.isEmpty()) zuletzt.put("stockdatei", a.stock);
        a.kalibrierungen = pfad("kalibrierungen");
        a.firmware = pfad("firmware");
        a.debs = pfad("debs");
        if (a.debs == null && Files.isDirectory(a.arbeit.resolve("debs"))) a.debs = a.arbeit.resolve("debs");
        a.ja = true;
        Path ssh = sshVorschlag();
        if (ssh != null) a.sshSchluessel = ssh.toString();
    }

    private boolean op6() { return Enchilada.ist(a); }

    /** Key of the last choices for the package; every model has its own. */
    private String schluessel(String k) { return op6() ? k + "-" + a.modell : k; }

    /** The model decides about packages, releases, pages and apps: everything read for the other one is dropped. */
    private void waehleModell(String modell) {
        a.modell = modell;
        a.slot = null;
        a.androidGib = null;
        a.ohneAndroid = false;
        a.sauber = false;
        geraet = null;
        bootloader = null;
        a.lage.slots = null;
        erkennung = null;
        imImage = false;
        aktivVorher = null;
        appWahl.clear();
        schrittMarken.clear();
        ausgaben = null;
        wunsch = null;
        ladeText = null;
        tuxPfad = pfad(schluessel("tuxling"));
        if (tuxPfad != null && !Files.isRegularFile(tuxPfad)) tuxPfad = null;
        eigeneDatei = tuxPfad != null && !tuxPfad.toAbsolutePath().startsWith(Bezug.ordner(a.arbeit).toAbsolutePath());
        a.tuxling = tuxPfad;
        ladeAusgaben();
    }

    private Geraet bootloader;             // OnePlus 6: state read in the bootloader (slots), null = started in the image
    private Path tuxPfad;
    private boolean eigeneDatei;           // a file of the user instead of a release
    private List<Bezug.Ausgabe> ausgaben;  // releases, null = not asked yet or not reachable
    private String ausgabenFehler, ladeText;
    private boolean ausgabenLaeuft, ladeLaeuft;

    /** Asks for the release list in the background (the mode page shows it when it arrives). */
    private void ladeAusgaben() {
        ausgabenLaeuft = true;
        ausgabenFehler = null;
        String modell = a.modell;
        Thread t = new Thread(() -> {
            List<Bezug.Ausgabe> l = null;
            String fehler = null;
            try {
                l = Bezug.liste(modell, a.arbeit);
            } catch (IOException | RuntimeException e) {
                fehler = e.getMessage();
            }
            List<Bezug.Ausgabe> liste = l;
            String f2 = fehler;
            SwingUtilities.invokeLater(() -> {
                if (!modell.equals(a.modell)) return;
                ausgaben = liste;
                ausgabenFehler = f2;
                ausgabenLaeuft = false;
                // without a choice so far: the newest release if it is downloaded already
                if (!eigeneDatei && tuxPfad == null && liste != null && !liste.isEmpty() && liste.get(0).lokal() != null)
                    tuxPfad = liste.get(0).lokal();
                // no release to offer: the newest package downloaded earlier, the same one the list shows first
                if (!eigeneDatei && tuxPfad == null && (liste == null || liste.isEmpty())) {
                    try {
                        List<Path> da = Bezug.vorhanden(modell, a.arbeit);
                        if (!da.isEmpty()) tuxPfad = da.get(0);
                    } catch (IOException e) {
                        // nothing chosen
                    }
                }
                if (s == 1) zeige();
            });
        }, "releases");
        t.setDaemon(true);
        t.start();
    }

    /** Downloads the package of a release in the background and chooses it. */
    private void ladePaket(Bezug.Ausgabe x) {
        ladeLaeuft = true;
        ladeText = "Download starts …";
        zeige();
        Meldung m = new Meldung() {
            private long zuletztGezeigt;

            private void zeig(String t) {
                SwingUtilities.invokeLater(() -> { ladeText = t; if (ladeMarke != null) ladeMarke.setText(t); });
            }

            public void info(String text) { zeig(text); }

            public void warnung(String text) { zeig(text); }

            @Override
            public void fortschritt(String was, long jetzt, long gesamt) {
                long t = System.currentTimeMillis();
                if (t - zuletztGezeigt < 300 && jetzt < gesamt) return;
                zuletztGezeigt = t;
                zeig(was + ": " + Hilfe.groesse(jetzt) + " of " + Hilfe.groesse(gesamt) + (gesamt > 0 ? " (" + jetzt * 100 / gesamt + " %)" : ""));
            }
        };
        Thread t = new Thread(() -> {
            Path p = null;
            String fehler = null;
            try {
                p = Bezug.lade(x, a.arbeit, m);
            } catch (IOException | RuntimeException e) {
                fehler = e.getMessage();
            }
            Path pfad = p;
            String f2 = fehler;
            SwingUtilities.invokeLater(() -> {
                ladeLaeuft = false;
                ladeText = f2 == null ? null : "Download failed: " + f2;
                if (pfad != null) { tuxPfad = pfad; eigeneDatei = false; }
                ladeAusgaben();
                if (s == 1) zeige();
            });
        }, "download");
        t.setDaemon(true);
        t.start();
    }

    private JLabel ladeMarke;

    /** Checks of the files of the mode page (no error = Next possible). */
    private List<Dateien.Befund> dateiBefunde() {
        a.tuxling = tuxPfad;
        List<Dateien.Befund> l = new ArrayList<>();
        l.add(befund("tuxling", a.tuxling, () -> Dateien.tuxling(a.tuxling, a.modell)));
        return l;
    }

    private final Map<String, Dateien.Befund> befunde = new java.util.HashMap<>();

    /** File check, kept while path, size and time of the file stay the same (the footer asks often). */
    private Dateien.Befund befund(String feld, Path p, java.util.function.Supplier<Dateien.Befund> pruefen) {
        String k = feld + "|" + p;
        try {
            if (p != null && Files.exists(p)) k += "|" + Files.size(p) + "|" + Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            // checked again next time
        }
        return befunde.computeIfAbsent(k, x -> pruefen.get());
    }

    private Path pfad(String k) {
        String v = zuletzt.get(k);
        return v == null ? null : Path.of(v);
    }

    static Path sshVorschlag() {
        Path d = Path.of(System.getProperty("user.home"), ".ssh");
        for (String n : new String[] {"id_ed25519.pub", "id_ecdsa.pub", "id_rsa.pub"}) if (Files.isRegularFile(d.resolve(n))) return d.resolve(n);
        return null;
    }

    public static void starte() {
        SwingUtilities.invokeLater(() -> new Gui().zeigeFenster());
    }

    // ------------------------------------------------------------------------------------------------------------
    // frame
    // ------------------------------------------------------------------------------------------------------------

    private void zeigeFenster() {
        f.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        f.setIconImage(Logo.bild(64));
        JPanel titel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 6));
        titel.setBackground(DUNKEL);
        JLabel t = new JLabel("tuxling-installer", new Logo(22), JLabel.LEFT);
        t.setForeground(new Color(0xE6E9ED));
        t.setIconTextGap(10);
        titel.add(t);
        nav.setLayout(new BoxLayout(nav, BoxLayout.Y_AXIS));
        nav.setBackground(FLAECHE);
        nav.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, LINIE),
                BorderFactory.createEmptyBorder(16, 0, 16, 0)));
        nav.setPreferredSize(new Dimension(232, 10));
        seite.setBackground(Color.WHITE);
        seite.setBorder(BorderFactory.createEmptyBorder(22, 30, 22, 30));
        JPanel fuss = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        fuss.setBackground(Color.WHITE);
        fuss.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, LINIE));
        fussInfo.setForeground(GRAU);
        fussInfo.setFont(fussInfo.getFont().deriveFont(12f));
        fuss.add(fussInfo);
        fuss.add(Box.createHorizontalStrut(30));
        fuss.add(abbrechen);
        fuss.add(zurueck);
        fuss.add(weiter);
        haupt(weiter);
        zurueck.addActionListener(e -> geh(-1));
        weiter.addActionListener(e -> weiter());
        abbrechen.addActionListener(e -> abbrechen());
        JPanel mitte = new JPanel(new BorderLayout());
        mitte.add(nav, BorderLayout.WEST);
        JScrollPane sp = new JScrollPane(seite);
        sp.setBorder(null);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        mitte.add(sp, BorderLayout.CENTER);
        f.getContentPane().add(titel, BorderLayout.NORTH);
        f.getContentPane().add(mitte, BorderLayout.CENTER);
        f.getContentPane().add(fuss, BorderLayout.SOUTH);
        f.setSize(1040, 720);
        f.setLocationRelativeTo(null);
        zeige();
        new javax.swing.Timer(1000, e -> sucheLeise()).start();
        f.setVisible(true);
        if (!"verstanden".equals(zuletzt.get("risiko"))) SwingUtilities.invokeLater(this::risiko);
    }

    /** Risk notice on the first start: the installer is usable only after "I understand". */
    private void risiko() {
        JDialog d = new JDialog(f, "Before you start", true);
        d.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        JPanel p = senkrecht();
        p.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        p.add(ueberschrift("Risk"));
        p.add(hinweis("fehler", "<b>tuxling-installer replaces software of your phone.</b><ul>"
                + "<li>A failed or interrupted installation can leave the phone unusable until it is repaired.</li>"
                + "<li>Unlocking the bootloader erases all data in Android. Changing the size of the Android storage erases it as well.</li>"
                + "<li>Android on the other slot can stay. To go back to Android only, flash the stock package of the manufacturer.</li>"
                + "<li>tuxling is a community project without any connection to Motorola, Lenovo, OnePlus, MediaTek or Qualcomm,"
                + " and comes without warranty (GPL-3.0-or-later).</li></ul>"));
        JPanel kn = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        kn.setOpaque(false);
        JButton nein = new JButton("Quit"), ja = new JButton("I understand");
        haupt(ja);
        nein.addActionListener(e -> { d.dispose(); f.dispose(); System.exit(0); });
        ja.addActionListener(e -> {
            zuletzt.put("risiko", "verstanden");
            merke();
            d.dispose();
        });
        kn.add(nein);
        kn.add(ja);
        p.add(kn);
        d.getContentPane().add(p);
        d.pack();
        d.setLocationRelativeTo(f);
        d.setVisible(true);
    }

    private static void haupt(JButton b) {
        b.setBackground(AKZENT);
        b.setForeground(Color.WHITE);
        b.setFont(b.getFont().deriveFont(Font.BOLD));
    }

    /** Pages that belong to this mode. */
    private boolean aktiv(int i) {
        return !(op6() && i == 4) && (a.neu() || (i != 5 && i != 6 && i != 7));
    }

    private void geh(int r) {
        int n = s + r;
        while (n > 0 && n < TITEL.length - 1 && !aktiv(n)) n += r;
        if (n < 0 || n >= TITEL.length) return;
        s = n;
        gesucht = false;
        zeige();
    }

    private void zeige() {
        nav.removeAll();
        int nr = 0;
        for (int i = 0; i < TITEL.length; i++) {
            if (!aktiv(i)) continue;
            if (i == 3) {
                JLabel tr = new JLabel("IN THE INSTALLER IMAGE");
                tr.setForeground(new Color(0x9AA3AE));
                tr.setFont(tr.getFont().deriveFont(11f));
                tr.setBorder(BorderFactory.createEmptyBorder(12, 18, 6, 18));
                nav.add(tr);
            }
            JLabel l = new JLabel((i < s ? "✓  " : ++nr + "  ") + TITEL[i]);
            if (i < s) nr++;
            l.setBorder(BorderFactory.createEmptyBorder(7, 18, 7, 18));
            l.setForeground(i <= s ? TEXT : GRAU);
            if (i == s) l.setFont(l.getFont().deriveFont(Font.BOLD));
            if (i < s) l.setForeground(OK);
            nav.add(l);
        }
        nav.revalidate();
        nav.repaint();
        seite.removeAll();
        JPanel p = senkrecht();
        switch (s) {
            case 0 -> modellSeite(p);
            case 1 -> modusSeite(p);
            case 2 -> { if (op6()) verbindenOp6(p); else verbindenSeite(p); }
            case 3 -> { if (op6()) inhaltOp6(p); else inhaltSeite(p); }
            case 4 -> stockSeite(p);
            case 5 -> { if (op6()) partOp6(p); else partSeite(p); }
            case 6 -> paketSeite(p);
            case 7 -> einstSeite(p);
            case 8 -> zusSeite(p);
            default -> laufSeite(p);
        }
        seite.add(p, BorderLayout.NORTH);
        seite.revalidate();
        seite.repaint();
        fuss();
    }

    private void fuss() {
        zurueck.setEnabled(s > 0 && s != 3 && s != 9 && !laeuft);
        zurueck.setToolTipText(s == 3 ? "The installer image runs; back to the bootloader with Cancel" : null);
        abbrechen.setVisible(imImage && s >= 3 && s < 9);
        String w = "Next";
        boolean d = !laeuft;
        if (s == 2) {
            w = imImage ? "Next" : "Start the installer image";
            d = !laeuft && geraet != null && (imImage || (Ablauf.pruefeBootloader(geraet, a.modell).isEmpty() && (op6() || a.slot != null
                    && stockGueltig())));
        }
        if (s == 0) d = !ladeLaeuft;
        if (s == 1) d = dateiBefunde().stream().noneMatch(Dateien.Befund::fehler);
        if (s == 3 && op6()) d = !laeuft && a.slot != null && !zielUnstartbar();
        if (s == 4) d = !laeuft && !firmwareFehler && stockGueltig();
        if (s == 8) { w = a.neu() ? "Install" : "Repair"; d = verstanden != null && verstanden.isSelected(); }
        if (s == 9) { w = fertig ? "Close" : "Running …"; d = fertig || !laeuft && !fertig; }
        weiter.setText(w);
        weiter.setEnabled(d);
        weiter.setBackground(!d ? LINIE : s == 8 ? FEHLER : AKZENT);
        String ser = geraet != null ? geraet.serial() : "";
        fussInfo.setText(ser.isEmpty() ? "" : "Connected: " + ser + " · " + (imImage ? "installer image (fastboot, is-userspace: yes)" : "bootloader (fastboot)"));
    }

    private void weiter() {
        if (s == 9) { if (fertig) f.dispose(); return; }
        if (s == 1 || s == 4) merke();
        if (s == 2 && !imImage) { if (op6() || bestaetigeBoot()) starteImage(); return; }
        if (s == 2 && imImage) { pruefeImage(); return; }
        if (s == 7 && !einstellungenGueltig()) return;
        if (s == 8) { s = 9; zeige(); installiere(); return; }
        geh(1);
    }

    private void merke() {
        Map<String, String> m = new LinkedHashMap<>(zuletzt);
        m.put("modell", a.modell);
        if (tuxPfad != null) m.put(schluessel("tuxling"), tuxPfad.toString());
        else m.remove(schluessel("tuxling"));
        m.remove("installer"); m.remove("boot"); m.remove("rootfs");
        if (!op6()) m.put("stock", a.stock);
        if (a.kalibrierungen != null) m.put("kalibrierungen", a.kalibrierungen.toString());
        if (a.firmware != null) m.put("firmware", a.firmware.toString());
        else m.remove("firmware");
        if (a.debs != null) m.put("debs", a.debs.toString());
        if (a.sicherung != null) m.put("sicherung", a.sicherung.toString());
        try {
            Zuletzt.speichern(Zuletzt.datei(), m);
        } catch (IOException e) {
            // not essential
        }
    }

    private void abbrechen() {
        if (JOptionPane.showConfirmDialog(f, "Back to the bootloader? " + (op6() ? "Nothing was written." : "boot_" + a.slot + " keeps the installer image.")
                + (!op6() && aktivVorher != null && !aktivVorher.equals(a.slot) ? "\nThen slot " + aktivVorher + " becomes active again:\nfastboot -s "
                + geraet.serial() + " --set-active=" + aktivVorher : ""), "Cancel", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        hintergrund("Restart into the bootloader", () -> {
            Fastboot fb = new Fastboot(a.fastboot, geraet.serial(), meldung());
            fb.rebootBootloader();
            fb.warte(false, a.warteSekunden);
            if (!op6() && aktivVorher != null && !aktivVorher.equals(a.slot)) fb.setActive(aktivVorher);
            return null;
        }, x -> { imImage = false; geraet = null; s = 2; zeige(); });
    }

    // ------------------------------------------------------------------------------------------------------------
    // pages
    // ------------------------------------------------------------------------------------------------------------

    private void modusSeite(JPanel p) {
        p.add(ueberschrift("Mode"));
        p.add(fett("What do you want to do?"));
        ButtonGroup g = new ButtonGroup();
        p.add(wahl(g, a.neu(), "New installation", "Install tuxling on one slot. Android on the other slot can stay.",
                () -> a.befehl = "install"));
        p.add(wahl(g, !a.neu(), "Repair", op6() ? "Write the boot image again. Apps, settings and data stay."
                : "Write boot image, firmware and stock data again. Apps, settings and data stay.",
                () -> a.befehl = "repair"));
        p.add(abstand(10));
        JPanel k = karte("tuxling");
        k.add(grau(umbruch("One package per tuxling version (tuxling-" + a.modell + "-<version>.zip) with the installer image, the boot image"
                + " and the root file system and their checksums. Later updates come through the package manager of the phone,"
                + " so any release is a good start.")));
        paketWahl(k);
        if (tuxPfad != null || eigeneDatei) for (Dateien.Befund b : dateiBefunde()) k.add(befundZeile(b));
        ablageZeile(k);
        p.add(k);
    }

    private record Eintrag(String text, Bezug.Ausgabe ausgabe, Path datei, boolean eigene) {
        @Override
        public String toString() { return text; }
    }

    /** Choice of the package: the releases (newest first), packages downloaded earlier, or a file of the user. */
    private void paketWahl(JPanel k) {
        List<Eintrag> l = new ArrayList<>();
        Eintrag gewaehlt = null;
        if (ausgaben != null) for (Bezug.Ausgabe x : ausgaben) l.add(new Eintrag(x.text(), x, x.lokal(), false));
        try {
            for (Path d : Bezug.vorhanden(a.modell, a.arbeit)) {
                boolean bekannt = false;
                for (Eintrag e : l) bekannt |= d.equals(e.datei());
                if (!bekannt) l.add(new Eintrag(d.getFileName() + ", " + Hilfe.groesse(Files.size(d)) + ", downloaded", null, d, false));
            }
        } catch (IOException e) {
            // shown as not downloaded
        }
        Eintrag eigen = new Eintrag("File on this computer …", null, null, true);
        l.add(eigen);
        if (eigeneDatei) gewaehlt = eigen;
        else {
            for (Eintrag e : l) if (tuxPfad != null && tuxPfad.equals(e.datei())) gewaehlt = e;
            if (gewaehlt == null && wunsch != null) for (Eintrag e : l) if (e.ausgabe() != null && e.ausgabe().fassung().equals(wunsch)) gewaehlt = e;
            if (gewaehlt == null) gewaehlt = l.get(0);
        }
        JComboBox<Eintrag> c = new JComboBox<>(l.toArray(new Eintrag[0]));
        c.setSelectedItem(gewaehlt);
        c.setEnabled(!ladeLaeuft);
        c.addActionListener(e -> {
            Eintrag x = (Eintrag) c.getSelectedItem();
            if (x == null) return;
            eigeneDatei = x.eigene();
            wunsch = x.ausgabe() != null ? x.ausgabe().fassung() : null;
            tuxPfad = x.eigene() ? pfad(schluessel("eigen")) : x.datei();
            ladeText = null;
            zeige();
        });
        k.add(feldZeile("Version", c));
        if (ausgabenLaeuft) k.add(grau("Asking for the releases …"));
        else if (ausgabenFehler != null) {
            JPanel z = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
            z.setOpaque(false);
            z.setAlignmentX(Component.LEFT_ALIGNMENT);
            z.add(farbig("Releases not reachable (" + ausgabenFehler + ")   ", WARN));
            JButton b = new JButton("Try again");
            b.addActionListener(e -> { ladeAusgaben(); zeige(); });
            z.add(b);
            k.add(z);
        }
        if (gewaehlt.eigene()) {
            k.add(dateiZeile("tuxling package", tuxPfad, false, x -> { tuxPfad = x; if (x != null) zuletzt.put(schluessel("eigen"), x.toString()); zeige(); }));
        } else if (gewaehlt.datei() == null && gewaehlt.ausgabe() != null) {
            Bezug.Ausgabe x = gewaehlt.ausgabe();
            JPanel z = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
            z.setOpaque(false);
            z.setAlignmentX(Component.LEFT_ALIGNMENT);
            JButton b = new JButton("Download (" + Hilfe.groesse(x.bytes()) + ")");
            b.setEnabled(!ladeLaeuft);
            b.addActionListener(e -> ladePaket(x));
            z.add(b);
            ladeMarke = new JLabel(ladeText == null ? "" : "   " + ladeText);
            ladeMarke.setForeground(ladeText != null && ladeText.startsWith("Download failed") ? FEHLER : GRAU);
            z.add(ladeMarke);
            k.add(z);
        }
    }

    private String wunsch;                 // release chosen in the list (version), null = the first entry

    /** Where the downloaded packages lie and how much room they take, with the way to remove them. */
    private void ablageZeile(JPanel k) {
        Path o = Bezug.ordner(a.arbeit);
        long bytes = 0;
        int n = 0;
        try {
            bytes = Bezug.belegt(a.arbeit);
            n = Bezug.vorhanden(a.modell, a.arbeit).size();
        } catch (IOException e) {
            // shown as empty
        }
        JPanel z = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
        z.setOpaque(false);
        z.setAlignmentX(Component.LEFT_ALIGNMENT);
        k.add(grau(umbruch("Downloads are kept in " + o + " (" + n + (n == 1 ? " package, " : " packages, ") + Hilfe.groesse(bytes) + ")")));
        if (bytes > 0) {
            JButton auf = new JButton("Open folder");
            auf.addActionListener(e -> {
                try {
                    java.awt.Desktop.getDesktop().open(o.toFile());
                } catch (IOException | RuntimeException x) {
                    fehler("Open " + o + ": " + x.getMessage());
                }
            });
            z.add(auf);
            z.add(Box.createHorizontalStrut(8));
            JButton weg = new JButton("Clean up");
            weg.setEnabled(!ladeLaeuft);
            weg.addActionListener(e -> {
                Path behalten = !eigeneDatei ? tuxPfad : null;
                String frage = "Delete the downloaded packages in " + o + (behalten != null ? " except " + behalten.getFileName() : "") + "?";
                if (JOptionPane.showConfirmDialog(f, frage, "Clean up", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
                try {
                    Bezug.aufraeumen(a.arbeit, behalten);
                } catch (IOException x) {
                    fehler("Clean up: " + x.getMessage());
                }
                ladeAusgaben();
                zeige();
            });
            z.add(weg);
        }
        k.add(z);
    }

    private JLabel befundZeile(Dateien.Befund b) {
        String t = (b.fehler() ? "\u2717 " : b.stufe().equals(Dateien.WARNUNG) ? "! " : "\u2713 ") + b.feld() + ": " + b.text();
        JLabel l = new JLabel(umbruch(t));
        l.setForeground(b.fehler() ? FEHLER : b.stufe().equals(Dateien.WARNUNG) ? WARN : OK);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    /** Stock data possible: from the phone only with a recognised supported Android on the other slot; else a valid package. */
    private boolean stockGueltig() {
        if (a.stock.equals("phone")) return telefonStockMoeglich(a.slot);
        Dateien.Befund b = befund("stock", Path.of(a.stock), () -> Dateien.stock(a.stock, a.arbeit));
        return b != null && !b.fehler();
    }

    /** Android of a supported version with matching firmware on the other slot (or unknown: the check in the image decides). */
    private boolean telefonStockMoeglich(String ziel) {
        if (ziel == null) return false;
        if (erkennung == null) return !erkennungLaeuft;
        Erkennung.SlotInhalt o = erkennung.slot(Ablauf.anderer(ziel));
        if (o == null || !o.geprueft()) return true;
        return o.android() && Dateien.unterstuetzt().contains(o.boot().fassung()) && o.fwAbweichungen() != null && o.fwAbweichungen().isEmpty();
    }

    private void modellSeite(JPanel p) {
        JPanel w = new JPanel(new BorderLayout(20, 0));
        w.setOpaque(false);
        w.add(new JLabel(new Logo(96)), BorderLayout.WEST);
        JPanel t = senkrecht();
        t.add(abstand(18));
        t.add(ueberschrift("Welcome to tuxling"));
        t.add(unter("Linux for your phone. Later updates of tuxling run on the phone through its package manager."));
        w.add(t, BorderLayout.CENTER);
        p.add(w);
        p.add(abstand(14));
        p.add(fett("Which phone do you install on?"));
        ButtonGroup g = new ButtonGroup();
        JComponent l = wahl(g, !op6(), "Motorola Moto G60s", "codename lisbon \u00b7 XT2133", () -> { waehleModell("lisbon"); zeige(); });
        JComponent o = wahl(g, op6(), "OnePlus 6", "codename enchilada \u00b7 A6000, A6003", () -> { waehleModell(Enchilada.MODELL); zeige(); });
        if (ladeLaeuft) { sperre(l); sperre(o); }
        p.add(l);
        p.add(o);
    }

    private void telefonListe(JPanel p) {
        if (telefone.isEmpty() && !gesucht) {
            p.add(unter("Searching for phones \u2026"));
            SwingUtilities.invokeLater(this::sucheLeise);
            return;
        }
        if (telefone.isEmpty() && notmodus) {
            p.add(hinweis("fehler", "<b>The phone is in the emergency mode of Qualcomm (EDL). It is not broken.</b> The display stays black"
                    + " and it does not react to a short press of the power button. This happens when volume keys are held while the cable is"
                    + " connected and the phone is off.<ol><li><b>Unplug the USB cable.</b></li><li>Hold <b>Volume up + Power</b>, up to 30"
                    + " seconds, until \u201cFastboot Mode\u201d appears. Do not touch Volume down.</li><li>Connect the cable again.</li></ol>"
                    + "If Android starts instead: switch the phone off without the cable and hold the keys again."));
            statusZeile(p);
            return;
        }
        if (telefone.isEmpty()) {
            p.add(hinweis("fehler", "<b>No phone in fastboot mode found.</b> A phone that runs Android or tuxling is not found.<ol>"
                    + (op6() ? "<li><b>Unplug the USB cable</b> (with it the phone can end up in an emergency mode with a black display).</li>"
                    + "<li>Switch the phone off.</li><li>Hold <b>Volume up + Power</b> until the bootloader (\u201cFastboot Mode\u201d) appears."
                    + " Do not touch Volume down.</li><li>Connect the USB cable.</li></ol>"
                    : "<li>Connect the phone by USB.</li><li>Switch it off.</li><li>Hold <b>Volume down + Power</b> until the bootloader"
                    + " appears.</li></ol>")
                    + "The installer keeps searching and goes on by itself as soon as the phone is there."
                    + (suchFehler == null ? "" : "<br><br><b>" + esc(suchFehler) + "</b>")));
            statusZeile(p);
            return;
        }
        JPanel k = karte("Phones found");
        ButtonGroup g = new ButtonGroup();
        for (String t : telefone) {
            JRadioButton r = new JRadioButton(t + (geraet != null && geraet.serial().equals(t)
                    ? "   " + (imImage ? "installer image" : "bootloader") : ""), geraet != null && geraet.serial().equals(t));
            r.setOpaque(false);
            r.addActionListener(e -> lies(t));
            g.add(r);
            k.add(r);
        }
        JButton suchen = new JButton("Search again");
        suchen.addActionListener(e -> suche());
        k.add(suchen);
        p.add(k);
        statusZeile(p);
    }

    private void verbindenSeite(JPanel p) {
        p.add(ueberschrift("Connect the phone"));
        telefonListe(p);
        if (geraet == null) return;
        if (imImage) {
            p.add(hinweis("info", "The installer image runs already (slot " + a.slot + ", " + geraet.inhalt().getOrDefault("installer", "?")
                    + "). Next checks that it is the chosen one (an older one is replaced) and reads the content of the phone."));
            return;
        }
        JPanel c = karte("Check");
        for (String x : Ablauf.pruefeBootloader(geraet, a.modell)) c.add(rot("\u2717 " + x));
        c.add(pruefZeile("Model", geraet.var("product") + " " + geraet.var("sku"), geraet.var("product").equals(a.modell)));
        JPanel bl = zeile();
        bl.add(pruefMarke("Bootloader", geraet.entsperrt() ? "unlocked (" + geraet.var("securestate") + ")" : "locked", geraet.entsperrt()));
        if (!geraet.entsperrt()) {
            JButton e = new JButton("Unlock …");
            e.addActionListener(x -> entsperrDialog());
            bl.add(e);
        }
        c.add(bl);
        String ak = geraet.akku();
        c.add(pruefZeile("Battery", ak.isEmpty() ? "not reported by the bootloader (the installer image checks it)" : ak, true));
        c.add(pruefZeile("Slots", "active: " + geraet.aktiverSlot() + " \u00b7 a " + geraet.slotText("a") + " \u00b7 b " + geraet.slotText("b"),
                Ablauf.anderer(geraet.aktiverSlot()) != null));
        String fa = geraet.androidFassung();
        c.add(pruefZeile("Android started last", fa.isEmpty() ? "unknown" : fa + " (bootloader, for comparison only)", true));
        p.add(c);
        if (!Ablauf.pruefeBootloader(geraet, a.modell).isEmpty()) return;
        JPanel ik = karte("What lies on the slots");
        if (erkennungLaeuft) ik.add(grau("Checking the slots by their checksums (nothing is read out or written) …"));
        else if (erkennung == null) ik.add(rot(umbruch("Not known: the bootloader computes no checksums. Choose the target slot yourself:"
                + " the slot without the Android to keep.")));
        else for (Erkennung.SlotInhalt x : erkennung.slots().values()) {
            String fw = x.fwAbweichungen() == null ? "" : x.fwAbweichungen().isEmpty() ? " \u00b7 firmware " + x.boot().fassung()
                    : " \u00b7 firmware differs: " + String.join(", ", x.fwAbweichungen());
            JLabel l = new JLabel(umbruch("Slot " + x.slot() + ": " + x.text() + fw));
            l.setForeground(x.boot() == null ? WARN : TEXT);
            ik.add(l);
        }
        p.add(ik);
        if (erkennungLaeuft) return;
        if (erkennung != null) {
            Erkennung.Empfehlung em = erkennung.empfehlung();
            StringBuilder h = new StringBuilder("<b>Proposal</b><br>");
            for (String x : em.saetze()) h.append(x.replace("&", "&amp;").replace("<", "&lt;")).append("<br>");
            p.add(hinweis(em.warnungen().isEmpty() ? "info" : "warn", h.toString()));
        }
        JPanel z = zeile();
        z.add(new JLabel("Target slot for tuxling   "));
        ButtonGroup sg = new ButtonGroup();
        for (String sl : new String[] {"a", "b"}) {
            JRadioButton r = new JRadioButton(sl, sl.equals(a.slot));
            r.setOpaque(false);
            r.addActionListener(e -> {
                a.slot = sl;
                if (a.stock.equals("phone") && !telefonStockMoeglich(sl)) a.stock = zuletzt.getOrDefault("stockdatei", "");
                zeige();
            });
            sg.add(r);
            z.add(r);
        }
        z.add(grau(erkennung != null && erkennung.empfehlung().ziel() != null ? "   proposed: " + erkennung.empfehlung().ziel()
                : "   the slot that does not hold the Android to keep"));
        p.add(z);
        List<String> w = new ArrayList<>();
        if (erkennung != null) w.addAll(erkennung.warnungenFuer(a.slot));
        else if (a.slot != null && a.slot.equals(geraet.aktiverSlot())) w.add("Slot " + a.slot + " is the active slot: right only if tuxling is there.");
        for (String x : w) p.add(hinweis("fehler", x.replace("&", "&amp;").replace("<", "&lt;")));
        stockWahl(p, true);
        if (a.slot != null)
            p.add(hinweis("warn", "\u201cStart the installer image\u201d writes boot_" + a.slot + " (after a confirmation) and the phone"
                    + " starts it. Android on slot " + Ablauf.anderer(a.slot) + " stays untouched."));
    }

    // ---- pages of the OnePlus 6 ----

    private void verbindenOp6(JPanel p) {
        p.add(ueberschrift("Connect the phone"));
        telefonListe(p);
        if (geraet == null) return;
        if (imImage) {
            p.add(hinweis("info", "The installer image runs already (" + esc(geraet.inhalt().getOrDefault("installer", "?"))
                    + "). Next checks that it is the chosen one (another one is replaced) and reads the content of the phone."));
            return;
        }
        List<String> ab = Ablauf.pruefeBootloader(geraet, a.modell);
        JPanel c = karte("Check");
        for (String x : ab) c.add(rot("\u2717 " + x));
        c.add(pruefZeile("Model", geraet.var("product") + " (OnePlus 6 or 6T, the installer image checks it)",
                Enchilada.PRODUKTE.contains(geraet.var("product"))));
        JPanel bl = zeile();
        bl.add(pruefMarke("Bootloader", geraet.entsperrt() ? "unlocked" : "locked", geraet.entsperrt()));
        if (!geraet.entsperrt()) {
            JButton e = new JButton("Unlock …");
            e.addActionListener(x -> entsperreOp6());
            bl.add(e);
        }
        c.add(bl);
        c.add(pruefZeile("Battery", geraet.akku() + " (the installer image checks the level)", true));
        for (String sl : new String[] {"a", "b"})
            c.add(pruefZeile("Slot " + sl + (sl.equals(geraet.aktiverSlot()) ? " (active)" : ""), Enchilada.slotText(geraet, sl),
                    !Enchilada.slotUnstartbar(geraet, sl)));
        p.add(c);
        if (!ab.isEmpty()) return;
        p.add(hinweis("info", "<b>\u201cStart the installer image\u201d starts it from memory and writes nothing.</b> It reads both slots;"
                + " the slot for tuxling is chosen on the next page.<br>No stock package is needed: tuxling takes the firmware from the phone"
                + " itself at the first start."));
    }

    /** OnePlus 6: does the bootloader report the chosen slot as not bootable? */
    private boolean zielUnstartbar() { return bootloader != null && a.slot != null && Enchilada.slotUnstartbar(bootloader, a.slot); }

    private void entsperreOp6() {
        Object[] k = {"Unlock", "Cancel"};
        if (JOptionPane.showOptionDialog(f, "<html><div style='width:480px'><p><b>Unlocking erases all data in Android.</b></p><br>"
                + "<p>\u201cOEM unlocking\u201d must be on in Android: Settings, About phone, tap the build number 7 times; then System,"
                + " Developer options, OEM unlocking.</p><br><p>The phone asks on its display: select with the volume keys, confirm with"
                + " the power button. It then erases its data and restarts."
                + " Back to the bootloader: unplug the cable, switch it off, hold Volume up + Power, connect the cable.</p></div></html>",
                "Unlock the bootloader", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, k, k[1]) != 0) return;
        String ser = geraet.serial();
        hintergrund("Unlock", () -> Enchilada.entsperre(new Fastboot(a.fastboot, ser, meldung())), l -> {
            JOptionPane.showMessageDialog(f, "Now confirm on the phone (volume keys, then the power button).\nWhen it has restarted, bring it"
                    + " back into the bootloader: unplug the cable, switch it off, hold Volume up + Power, connect the cable.");
            geraet = null;
            telefone = new ArrayList<>();
            gesucht = false;
            zeige();
        });
    }

    private boolean altesRootfs() {
        String v = geraet.inhalt().getOrDefault("rootfs.version", "");
        return !v.isEmpty() && !v.equals("empty") && !v.equals("no-filesystem");
    }

    private void inhaltOp6(JPanel p) {
        p.add(ueberschrift("Content of the phone"));
        p.add(unter("The installer image runs from memory. Nothing has been written so far."));
        Map<String, String> in = geraet.inhalt();
        JPanel k = karte("Phone");
        k.add(grau("Partition table: " + switch (in.getOrDefault("gpt.layout", "?")) {
            case "stock" -> "original (userdata up to the end, no room for tuxling yet)";
            case "linux" -> "with a partition for tuxling";
            default -> "not known to the installer";
        }));
        k.add(grau("Android storage (userdata): " + Teilung.gib(zahl(in.get("gpt.userdata_bytes")))));
        long b = zahl(in.get("rootfs.bytes"));
        k.add(grau("tuxling: " + (altesRootfs() ? in.get("rootfs.version") + " \u00b7 kernel " + in.getOrDefault("rootfs.kernel", "-")
                + (b > 0 ? " \u00b7 " + Hilfe.groesse(b) + ", " + zahl(in.get("rootfs.used")) * 100 / b + " % used" : "") : "not installed")));
        if (in.containsKey("battery.percent")) k.add(grau("Battery: " + in.get("battery.percent") + " %"));
        p.add(k);
        if (a.lage.slots != null) {
            JPanel sl = karte("What lies on the slots");
            for (SlotLeser.Inhalt x : a.lage.slots.values()) sl.add(grau(umbruch("Slot " + x.slot() + ": " + x.text())));
            p.add(sl);
            JPanel z = karte("Slot for tuxling");
            ButtonGroup zg = new ButtonGroup();
            String vor = SlotLeser.vorschlag(a.lage.slots, geraet.var("current-slot"));
            for (String x : List.of("a", "b"))
                z.add(wahl(zg, x.equals(a.slot), "Slot " + x + (x.equals(vor) ? " (recommended)" : ""),
                        a.lage.slots.get(x).android() ? "The Android on this slot is replaced, slot " + Ablauf.anderer(x) + " is not written."
                                : "Slot " + Ablauf.anderer(x) + " is not written.", () -> { a.slot = x; Enchilada.beginne(a); zeige(); }));
            p.add(z);
            boolean weg = SlotLeser.androidGehtVerloren(a.lage.slots, a.slot);
            p.add(hinweis(weg ? "fehler" : a.slot.equals(vor) && a.lage.slots.get(Ablauf.anderer(a.slot)).vollstaendig() ? "info" : "warn",
                    esc(String.join("\n", SlotLeser.urteil(a.lage.slots, a.slot))).replace("\n", "<br>")));
            if (zielUnstartbar())
                p.add(hinweis("fehler", "<b>The bootloader reports slot " + a.slot + " as not bootable.</b> tuxling needs the firmware of this slot."
                        + " The command line can copy it from the other one: --model enchilada install --copy-firmware."));
        }
        if (!a.neu() || !altesRootfs()) return;
        JPanel d = karte("Data of the installed system");
        ButtonGroup g = new ButtonGroup();
        d.add(wahl(g, !a.sauber, "Keep my data", "/home, /root, networks and Bluetooth devices stay; the system is replaced.",
                () -> { a.sauber = false; a.androidGib = null; a.ohneAndroid = false; zeige(); }));
        d.add(wahl(g, a.sauber, "Start from scratch", "New file system, everything in tuxling is erased.", () -> { a.sauber = true; zeige(); }));
        p.add(d);
        JPanel sk = karte("Backup before writing (recommended)");
        sicherungOp6.setOpaque(false);
        sk.add(sicherungOp6);
        if (a.sicherung == null) a.sicherung = pfad("sicherung") != null ? pfad("sicherung") : a.arbeit.resolve("backup");
        sk.add(dateiZeile("Target folder", a.sicherung, true, x -> a.sicherung = x));
        p.add(sk);
    }

    private final JCheckBox sicherungOp6 = new JCheckBox("Whole file system of tuxling as tar.gz", true);

    private void partOp6(JPanel p) {
        Map<String, String> in = geraet.inhalt();
        boolean stock = !"linux".equals(in.get("gpt.layout"));
        long max = zahl(in.get("gpt.max_userdata_bytes")), ist = zahl(in.get("gpt.userdata_bytes"));
        int gib = Math.max(1, Math.min(100, (int) (max >> 30)));
        p.add(ueberschrift("Partitions"));
        p.add(unter("Split of the storage between Android and tuxling. Now: Android " + Teilung.gib(ist) + "."));
        // a new split moves the partition of tuxling: only with a new file system
        boolean fest = !stock && altesRootfs() && !a.sauber;
        if (stock && a.userdataBytes() < 0) a.androidGib = Math.min(7, gib);
        JCheckBox aendern = new JCheckBox("Change the split", a.userdataBytes() >= 0);
        JCheckBox behalten = new JCheckBox("Keep Android", !a.ohneAndroid);
        JSpinner sp = new JSpinner(new SpinnerNumberModel(Math.max(1, Math.min(gib, a.androidGib != null ? a.androidGib
                : (int) (ist >> 30))), 1, gib, 1));
        aendern.setOpaque(false);
        behalten.setOpaque(false);
        if (!stock) p.add(aendern);
        p.add(behalten);
        JPanel z = zeile();
        z.add(new JLabel("Storage for Android (GiB)  "));
        z.add(sp);
        p.add(z);
        Teilung t = new Teilung();
        p.add(t);
        Runnable neu = () -> {
            boolean an = !fest && (stock || aendern.isSelected());
            a.ohneAndroid = an && !behalten.isSelected();
            a.androidGib = an && behalten.isSelected() ? (Integer) sp.getValue() : null;
            if (an && !stock) a.sauber = true;
            aendern.setEnabled(!fest);
            behalten.setEnabled(an);
            sp.setEnabled(an && behalten.isSelected());
            t.setze(a.userdataBytes() >= 0 ? a.userdataBytes() : ist, max + Enchilada.MIN_LINUX);
        };
        behalten.addActionListener(e -> neu.run());
        aendern.addActionListener(e -> neu.run());
        sp.addChangeListener(e -> neu.run());
        neu.run();
        if (fest) p.add(hinweis("info", "The split stays because your data is kept. To change it, choose \u201cStart from scratch\u201d on the"
                + " page before."));
        else p.add(hinweis("warn", "A new split erases the storage of Android (userdata): Android starts like new afterwards."
                + (stock ? "" : " tuxling gets a new file system as well.")));
    }

    /** Status line and progress bar of the actions in the background (recognition, start of the installer image). */
    private void statusZeile(JPanel p) {
        if (!laeuft) return;
        status.setAlignmentX(Component.LEFT_ALIGNMENT);
        status.setForeground(AKZENT);
        p.add(status);
        balken.setStringPainted(false);
        balken.setAlignmentX(Component.LEFT_ALIGNMENT);
        balken.setMaximumSize(new Dimension(760, 14));
        p.add(balken);
        p.add(abstand(10));
    }

    /**
     * Choice of the stock data: from the phone only if Android of a supported version with matching firmware is on
     * the other slot, else the stock package is required right away (checked when chosen).
     */
    private void stockWahl(JPanel p, boolean karteTitel) {
        JPanel k = karteTitel ? karte("Stock data") : senkrecht();
        boolean tel = telefonStockMoeglich(a.slot);
        Erkennung.SlotInhalt o = erkennung == null || a.slot == null ? null : erkennung.slot(Ablauf.anderer(a.slot));
        if (!tel && a.stock.equals("phone")) a.stock = zuletzt.getOrDefault("stockdatei", "");
        ButtonGroup g = new ButtonGroup();
        String telText = o != null && o.android() ? "Android " + o.boot().fassung() + " on slot " + o.slot() + " (recognised by its checksums)"
                : "Android on slot " + (a.slot == null ? "<other>" : Ablauf.anderer(a.slot)) + " (checked in the installer image)";
        JComponent t = wahl(g, a.stock.equals("phone"), "Read from the phone", tel ? telText
                : "not possible: " + (o == null ? "choose the target slot" : o.android() ? "Android " + o.boot().fassung()
                + (Dateien.unterstuetzt().contains(o.boot().fassung()) ? " with other firmware" : " is not supported") : "no Android on slot " + o.slot()),
                () -> { a.stock = "phone"; zeige(); });
        if (!tel) sperre(t);
        k.add(t);
        k.add(wahl(g, !a.stock.equals("phone"), "From a downloaded stock package", "Exactly this file is needed:<br>" + Main.STOCK_DATEI,
                () -> { if (a.stock.equals("phone")) a.stock = zuletzt.getOrDefault("stockdatei", ""); zeige(); }));
        if (!a.stock.equals("phone")) {
            k.add(dateiZeile("Stock package", a.stock.isEmpty() ? null : Path.of(a.stock), false, x -> {
                a.stock = x == null ? "" : x.toString();
                if (x != null) zuletzt.put("stockdatei", a.stock);
                zeige();
            }));
            Dateien.Befund b = befund("stock", Path.of(a.stock), () -> Dateien.stock(a.stock, a.arbeit));
            if (b != null) k.add(befundZeile(b));
        }
        p.add(k);
    }

    private void inhaltSeite(JPanel p) {
        p.add(ueberschrift("Content of the phone"));
        p.add(unter("The installer image runs. Now the content of the phone can be read."));
        Map<String, String> in = geraet.inhalt();
        JPanel k = karte("Slots");
        for (String sl : new String[] {"a", "b"}) {
            boolean ziel = sl.equals(a.slot);
            Erkennung.SlotInhalt x = erkennung == null ? null : erkennung.slot(sl);
            String sys = ziel ? "tuxling " + in.getOrDefault("rootfs.version", "-") + " \u00b7 kernel " + in.getOrDefault("rootfs.kernel", "-")
                    : x != null && x.geprueft() ? x.text() : "Android " + geraet.androidFassung() + " (bootloader: started last)";
            String st = in.containsKey("vendor_boot_" + sl + ".stock") ? in.get("vendor_boot_" + sl + ".stock") + " \u00b7 "
                    + in.getOrDefault("vendor_boot_" + sl + ".components", "").split(",").length + " components" : "\u2014";
            k.add(fett(sl + (ziel ? "  (target)" : "  (Android)")));
            k.add(grau("   System: " + sys));
            k.add(grau("   Stock data (vendor_boot): " + st));
        }
        String ort = in.getOrDefault("rootfs.location", "?");
        long b = zahl(in.get("rootfs.bytes")), bel = zahl(in.get("rootfs.used"));
        k.add(grau("Root file system area: " + ort + (b > 0 ? " \u00b7 " + Hilfe.groesse(b) + " \u00b7 " + (bel * 100 / b) + " % used" : "")));
        if (in.containsKey("battery.percent")) k.add(grau("Battery: " + in.get("battery.percent") + " %"));
        p.add(k);
        JPanel sk = karte("Backup before writing (recommended)");
        List<String> gp = Ablauf.geraetePartitionen(in);
        long summe = 0;
        for (String n : gp) summe += zahl(in.get("size." + n));
        sicherungGeraet.setText("<html>Device-specific partitions: " + gp.size() + (summe > 0 ? ", " + Hilfe.groesse(summe) : "")
                + "<br><span style='color:#6B7380'>" + String.join(", ", gp) + "</span></html>");
        sicherungGeraet.setOpaque(false);
        sicherungRootfs.setOpaque(false);
        sk.add(sicherungGeraet);
        sk.add(grau(umbruch("Calibration, radio, IMEI and security data of this phone. They are in no stock package and cannot"
                + " be downloaded again. The firmware of the slots is not backed up: it is part of the public stock package.")));
        sk.add(sicherungRootfs);
        if (a.sicherung == null) a.sicherung = pfad("sicherung") != null ? pfad("sicherung") : a.arbeit.resolve("backup");
        sk.add(dateiZeile("Target folder", a.sicherung, true, x -> a.sicherung = x));
        sk.add(grau(umbruch("Into " + a.sicherung.resolve(geraet.serial()) + ", every content once as <partition>-<sha256>.img.")));
        p.add(sk);
    }

    private void stockSeite(JPanel p) {
        p.add(ueberschrift("Stock data"));
        p.add(unter("Files from Android that tuxling needs (firmware, runtime for GPS and fingerprint). Only whole files are copied."));
        stockWahl(p, false);
        firmwareKarte(p);
        JPanel k = karte("Calibrations");
        Path kp = a.kalibrierungen != null ? a.kalibrierungen : a.arbeit.resolve("calibrations.tar.gz");
        Kalibrierungen kal;
        try {
            kal = Files.isRegularFile(kp) ? Kalibrierungen.lies(kp) : Kalibrierungen.keine();
        } catch (IOException e) {
            kal = Kalibrierungen.keine();
            k.add(rot(kp + ": " + e.getMessage()));
        }
        k.add(dateiZeile("Archive", kp, false, x -> { a.kalibrierungen = x; zeige(); }));
        if (!Files.isRegularFile(kp)) a.kalibrierungen = null;
        String warnung = null;
        try {
            List<Komponente> alle = Komponente.alle();
            List<String> namen = Kalibrierungen.namen(alle);
            k.add(fett((namen.size() - kal.fehlend(alle).size()) + "/" + namen.size() + " found"));
            for (String n : namen) k.add(kal.dateien.containsKey(n) ? gruen("\u2713 " + n) : rot("missing: " + n));
            Map<String, String> bt = kal.betroffen(alle);
            if (!bt.isEmpty()) warnung = "<b>Continue without calibrations?</b> That works, but these parts then use general values"
                    + " only: " + String.join("; ", bt.values());
        } catch (IOException e) {
            k.add(rot(e.getMessage()));
        }
        p.add(k);
        if (warnung != null) p.add(hinweis("warn", warnung));
    }

    /** The whole target slot from one version; own images of the firmware folder with their check. */
    private void firmwareKarte(JPanel p) {
        JPanel k = karte("Firmware of slot " + a.slot);
        k.add(grau(umbruch("All " + Firmware.POSITIV.size() + " partitions from the same version as the stock data: "
                + String.join(", ", Firmware.POSITIV) + ". lk_" + a.slot + " (bootloader of the slot) is written last"
                + " and read back.")));
        Path o = a.firmwareOrdner();
        k.add(dateiZeile("Own images", o, true, x -> {
            a.firmware = x == null || x.equals(a.arbeit.resolve("firmware")) ? null : x;
            zeige();
        }));
        firmwareFehler = false;
        try {
            List<Firmware.Befund> l = Firmware.pruefeEigene(o, Firmware.liste(), null);
            if (l.isEmpty()) k.add(grau("none (" + o.getFileName() + "/<partition>.img replaces the image from the package or the phone)"));
            for (Firmware.Befund b : l) {
                if (b.fehler() == null) k.add(gruen("✓ " + b.datei() + ": " + b.eigenes().herkunft()));
                else { k.add(rot(umbruch(b.datei() + ": " + b.fehler()))); firmwareFehler = true; }
            }
        } catch (IOException e) {
            k.add(rot(e.getMessage()));
            firmwareFehler = true;
        }
        p.add(k);
        if (firmwareFehler)
            p.add(hinweis("fehler", "<b>Unknown image in the firmware folder.</b> Remove it or record it with its checksum in "
                    + Firmware.LISTE + " (line: partition sha256 version text)."));
    }

    private void partSeite(JPanel p) {
        Map<String, String> in = geraet.inhalt();
        long max = zahl(in.get("gpt.max_userdata_bytes")), ist = zahl(in.get("gpt.userdata_bytes"));
        int gib = (int) (max >> 30);
        p.add(ueberschrift("Partitions"));
        p.add(unter("Split of the storage (" + gib + " GiB usable). Now: Android " + Teilung.gib(ist) + "."));
        JCheckBox behalten = new JCheckBox("Keep Android", !a.ohneAndroid);
        behalten.setOpaque(false);
        p.add(behalten);
        int vor = a.androidGib != null ? a.androidGib : ist > 0 && ist < max ? (int) Math.max(2, ist >> 30) : 7;
        JSpinner sp = new JSpinner(new SpinnerNumberModel(vor, 2, Math.max(2, gib - 4), 1));
        JPanel z = zeile();
        z.add(new JLabel("Storage for Android (GiB)  "));
        z.add(sp);
        JCheckBox aendern = new JCheckBox("Change the split", a.androidGib != null || a.ohneAndroid);
        aendern.setOpaque(false);
        p.add(aendern);
        p.add(z);
        Teilung t = new Teilung();
        p.add(t);
        Runnable neu = () -> {
            a.ohneAndroid = aendern.isSelected() && !behalten.isSelected();
            a.androidGib = aendern.isSelected() && behalten.isSelected() ? (Integer) sp.getValue() : null;
            sp.setEnabled(aendern.isSelected() && behalten.isSelected());
            behalten.setEnabled(aendern.isSelected());
            long ud = a.userdataBytes() >= 0 ? a.userdataBytes() : ist;
            t.setze(ud, max);
        };
        behalten.addActionListener(e -> neu.run());
        aendern.addActionListener(e -> neu.run());
        sp.addChangeListener(e -> neu.run());
        neu.run();
        p.add(hinweis("info", "The installer image writes the split. If the size for Android changes, Android starts afterwards with"
                + " empty storage (factory state)."));
    }

    private final JCheckBox upgradeAn = new JCheckBox("Update the system (apt upgrade)", true);

    private void paketSeite(JPanel p) {
        p.add(ueberschrift("Packages"));
        p.add(unter("After its first start the phone updates itself through this PC and installs the chosen apps. Everything else"
                + " can be installed later with Discover."));
        p.add(hinweis("info", "During the update the installer offers an HTTP proxy only on the USB network of this phone; the network"
                + " setup of the PC does not change. Keep the phone connected until the installation reports the end of the update."
                + " Without it the phone keeps the state of the image."));
        if (Enchilada.ist(a))
            p.add(hinweis("info", "The phone always fetches the script that takes the colours of its cameras from Android. If GitHub cannot be"
                    + " reached, the cameras work with neutral colours until \"sudo update-camera-tuning\" is run on the phone."));
        upgradeAn.setOpaque(false);
        upgradeAn.setSelected(a.upgrade);
        upgradeAn.addActionListener(e -> a.upgrade = upgradeAn.isSelected());
        p.add(upgradeAn);
        if (apps == null) {
            p.add(grau("Loading the app list …"));
            hintergrund("Load the app list", () -> Apps.lade(a.appsListe, meldung()), l -> { apps = l; zeige(); });
            return;
        }
        JPanel k = karte("Apps");
        k.add(grau("From apps.list of the package repository (" + apps.herkunft() + ")."));
        for (Apps.App x : apps.fuer(a.modell)) {
            JCheckBox c = appWahl.computeIfAbsent(x.paket(), n -> new JCheckBox("", x.vorausgewaehlt()));
            c.setText("<html><b>" + x.name() + "</b>  <span style='color:#6B7380'>" + x.beschreibung()
                    + (x.komponenten().isEmpty() ? "" : " (enables Debian " + String.join(", ", x.komponenten()) + ")") + "</span></html>");
            c.setOpaque(false);
            k.add(c);
        }
        p.add(k);
        JPanel d = karte("Own packages (.deb)");
        d.add(dateiZeile("Folder", a.debs, true, x -> { a.debs = x; zeige(); }));
        if (a.debs != null && Files.isDirectory(a.debs)) {
            try (Stream<Path> st = Files.list(a.debs)) {
                List<String> n = st.map(x -> x.getFileName().toString()).filter(x -> x.endsWith(".deb")).sorted().toList();
                d.add(grau(n.size() + " packages found" + (n.isEmpty() ? "" : ": " + String.join(", ", n.subList(0, Math.min(3, n.size()))) + (n.size() > 3 ? ", …" : ""))));
            } catch (IOException e) {
                d.add(rot(e.getMessage()));
            }
        }
        p.add(d);
    }

    private final JTextField nameFeld = new JTextField(20);
    private final JPasswordField pinFeld = new JPasswordField(12), pin2Feld = new JPasswordField(12);
    private final JCheckBox sshAn = new JCheckBox("SSH access with a key (root)");

    private void einstSeite(JPanel p) {
        p.add(ueberschrift("Settings"));
        p.add(unter("Everything else (language, time zone, accounts) Plasma asks on the first start."));
        if (nameFeld.getText().isEmpty()) {
            String ser = geraet.serial();
            nameFeld.setText("tuxling-" + ser.substring(Math.max(0, ser.length() - 4)).toLowerCase(java.util.Locale.ROOT));
        }
        JPanel k = karte("Phone");
        k.add(feldZeile("Phone name", nameFeld));
        k.add(grau("Reachable from the PC as " + nameFeld.getText() + ".local"));
        if (Ablauf.pinBleibt(a, geraet.inhalt())) {
            k.add(feldZeile("PIN", new JLabel(Ablauf.PIN_BLEIBT)));
        } else {
            k.add(feldZeile("PIN", pinFeld));
            k.add(feldZeile("Repeat the PIN", pin2Feld));
        }
        p.add(k);
                JPanel s2 = karte("SSH");
        sshAn.setOpaque(false);
        sshAn.setSelected(a.sshSchluessel != null && !a.sshSchluessel.equals("none"));
        s2.add(sshAn);
        Path vor = a.sshSchluessel != null && !a.sshSchluessel.equals("none") ? Path.of(a.sshSchluessel) : sshVorschlag();
        s2.add(dateiZeile("Key", vor, false, x -> { a.sshSchluessel = x == null ? null : x.toString(); zeige(); }));
        if (vor != null) {
            try {
                String z = Files.readAllLines(vor).get(0);
                s2.add(grau(z.length() > 60 ? z.substring(0, 40) + "…" + z.substring(z.length() - 16) : z));
            } catch (IOException | IndexOutOfBoundsException e) {
                s2.add(rot(vor + " not readable"));
            }
        }
        p.add(s2);
    }

    private boolean einstellungenGueltig() {
        a.name = nameFeld.getText().trim().isEmpty() ? null : nameFeld.getText().trim();
        // typed before the choice changed to keeping the data
        if (Ablauf.pinBleibt(a, geraet.inhalt())) { pinFeld.setText(""); pin2Feld.setText(""); }
        String pin = new String(pinFeld.getPassword());
        pin2 = new String(pin2Feld.getPassword());
        if (!pin.equals(pin2)) { fehler("The PINs do not match."); return false; }
        a.pin = pin.isEmpty() ? null : pin;
        if (!sshAn.isSelected()) a.sshSchluessel = "none";
        else if (a.sshSchluessel == null || a.sshSchluessel.equals("none")) {
            Path v = sshVorschlag();
            a.sshSchluessel = v == null ? "none" : v.toString();
        }
        try {
            Ablauf.einstellungen(a, "", List.of());
            return true;
        } catch (IOException e) {
            fehler(e.getMessage());
            return false;
        }
    }

    private void zusSeite(JPanel p) {
        a.pakete = new ArrayList<>();
        for (var e : appWahl.entrySet()) if (e.getValue().isSelected()) a.pakete.add(e.getKey());
        a.komponenten = new ArrayList<>();
        if (apps != null)
            for (Apps.App x : apps.apps())
                if (a.pakete.contains(x.paket()))
                    for (String k : x.komponenten()) if (!a.komponenten.contains(k)) a.komponenten.add(k);
        a.sicherungPartitionen = op6() ? null : new LinkedHashSet<>();
        if (op6()) {
            a.sicherungRootfs = false;
            a.ohneSicherung = a.neu() && (!altesRootfs() || !sicherungOp6.isSelected());
            if (!a.neu()) a.sicherung = null;
        } else {
            if (sicherungGeraet.isSelected()) a.sicherungPartitionen.add(Auftrag.GERAET);
            a.sicherungRootfs = sicherungRootfs.isSelected();
            if (a.sicherungPartitionen.isEmpty() && !a.sicherungRootfs) a.sicherung = null;
            else if (a.sicherung == null) a.sicherung = pfad("sicherung") != null ? pfad("sicherung") : a.arbeit.resolve("backup");
        }
        a.pinDatei = a.pin != null ? Path.of("-") : null;
        a.telefon = geraet.serial();
        a.androidErsetzen = op6() && a.lage.slots != null && SlotLeser.androidGehtVerloren(a.lage.slots, a.slot);
        p.add(ueberschrift("Summary"));
        p.add(unter("Please check. Nothing is written before \u201c" + (a.neu() ? "Install" : "Repair") + "\u201d."));
        JPanel k = karte("Plan");
        for (String z : Ablauf.plan(a, a.slot)) k.add(new JLabel("• " + z));
        p.add(k);
        StringBuilder w = new StringBuilder("<b>Please note:</b><ul>");
        for (String z : op6() ? Enchilada.warnungen(a, null) : Ablauf.warnungen(a, a.slot)) w.append("<li>").append(z).append("</li>");
        p.add(hinweis("fehler", w + "</ul>"));
        verstanden = new JCheckBox("Understood, " + (a.neu() ? "install" : "repair"));
        verstanden.setOpaque(false);
        verstanden.addActionListener(e -> fuss());
        p.add(verstanden);
        JPanel b = karte("As a command");
        JTextArea t = new JTextArea(a.befehlText("java -jar tuxling-installer.jar")
                + (a.pin != null ? "\n# PIN on stdin, one line" : ""));
        t.setEditable(false);
        t.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        t.setBackground(DUNKEL);
        t.setForeground(new Color(0xE6E9ED));
        t.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        b.add(t);
        p.add(b);
    }

    private void laufSeite(JPanel p) {
        p.add(ueberschrift(a.neu() ? "Installation" : "Repair"));
        p.add(unter("Keep the phone connected, also after its restart: the update runs through this PC. A broken connection resumes at the last chunk."));
        JPanel k = karte("Steps");
        if (schrittMarken.isEmpty()) for (String t : Ablauf.schritte(a)) schrittMarken.add(new JLabel("○  " + t));
        for (JLabel l : schrittMarken) k.add(l);
        balken.setStringPainted(true);
        k.add(balken);
        p.add(k);
        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        log.setBackground(DUNKEL);
        log.setForeground(new Color(0xC9CED6));
        JScrollPane sp = new JScrollPane(log);
        sp.setPreferredSize(new Dimension(700, 220));
        p.add(sp);
    }

    // ------------------------------------------------------------------------------------------------------------
    // work in the background
    // ------------------------------------------------------------------------------------------------------------

    interface Arbeit<T> { T tu() throws IOException; }

    private <T> void hintergrund(String was, Arbeit<T> arbeit, Consumer<T> danach) { hintergrund(was, arbeit, danach, null, null); }

    private <T> void hintergrund(String was, Arbeit<T> arbeit, Consumer<T> danach, Runnable immer) { hintergrund(was, arbeit, danach, immer, null); }

    /** Work outside the event thread; immer runs after success and failure; beiFehler replaces the error dialog. */
    private <T> void hintergrund(String was, Arbeit<T> arbeit, Consumer<T> danach, Runnable immer, Consumer<Throwable> beiFehler) {
        laeuft = true;
        status.setText(was + " …");
        balken.setIndeterminate(true);
        fuss();
        if (s == 2) SwingUtilities.invokeLater(this::zeige);
        f.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        Thread t = new Thread(() -> {
            try {
                T r = arbeit.tu();
                SwingUtilities.invokeLater(() -> {
                    laeuft = false;
                    f.setCursor(null);
                    if (immer != null) immer.run();
                    danach.accept(r);
                    fuss();
                });
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> {
                    laeuft = false;
                    f.setCursor(null);
                    if (immer != null) immer.run();
                    fuss();
                    if (beiFehler != null) beiFehler.accept(e);
                    else if (e instanceof Erkennung.Versatz) versatz(e);
                    else fehler(was + ": " + e.getMessage());
                    zeige();
                });
            }
        }, was);
        t.setDaemon(true);
        t.start();
    }

    /** The bootloader answers shifted: offer its restart (reboot-bootloader writes nothing). */
    private void versatz(Throwable e) {
        Object[] k = {"Restart the bootloader", "Close"};
        if (JOptionPane.showOptionDialog(f, "<html><div style='width:480px'>" + esc(e.getMessage()) + "</div></html>", "Bootloader",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, k, k[0]) != 0) return;
        String ser = geraet != null ? geraet.serial() : telefone.size() == 1 ? telefone.get(0) : null;
        if (ser == null) return;
        hintergrund("Restart the bootloader", () -> {
            Fastboot fb = new Fastboot(a.fastboot, ser, meldung());
            fb.rebootBootloader();
            Ablauf.pause(3);
            fb.warte(false, a.warteSekunden, "Waiting for the bootloader", meldung());
            return ser;
        }, this::lies);
    }

    /**
     * After a stop (start of the installer image or installation): state of the phone in plain words and the
     * recommendation; Retry, Back to Android, Back to the bootloader.
     */
    private void abbruch(Throwable e) {
        List<String> titel = Ablauf.schritte(a);
        List<String> b = a.lage.bericht(titel, e);
        for (String z : b) log.append(z + "\n");
        StringBuilder h = new StringBuilder("<html><div style='width:560px'>");
        for (int i = 0; i < b.size(); i++) h.append(i == 0 || i == b.size() - 1 ? "<p><b>" + esc(b.get(i)) + "</b></p>" : "<p>" + esc(b.get(i)) + "</p>").append("<br>");
        h.append("</div></html>");
        Object[] k = {"Retry", "Back to Android", "Back to the bootloader", "Close"};
        int r = JOptionPane.showOptionDialog(f, h.toString(), "Stopped", JOptionPane.DEFAULT_OPTION, JOptionPane.ERROR_MESSAGE, null, k, k[0]);
        String ser = geraet != null ? geraet.serial() : null;
        if (r == 0) {
            if (s == 9) { fertig = false; installiere(); }
            else if (s == 2 && !imImage) starteImage();
            else pruefeImage();
        } else if (r == 1 && ser != null) {
            boolean loeschen = a.lage.loeschenNoetig();
            if (loeschen && JOptionPane.showConfirmDialog(f, "The size of userdata was changed. Android starts only after userdata and"
                    + " metadata are erased: all Android data is lost.\nErase and start Android?", "Back to Android",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            a.userdataLoeschen = loeschen;
            String android = op6() ? Enchilada.androidSlot(a.lage) : a.lage.android;
            hintergrund("Back to Android", () -> {
                Auftrag z = zielAuftrag(android);
                return Ablauf.zuAndroid(new Fastboot(a.fastboot, ser, meldung()), z, meldung());
            }, x -> {
                JOptionPane.showMessageDialog(f, "Android starts on slot " + x + ". The installer can be closed.");
                fertig = true;
                fuss();
            });
        } else if (r == 2 && ser != null) {
            hintergrund("Back to the bootloader", () -> Ablauf.zumBootloader(new Fastboot(a.fastboot, ser, meldung()), a, meldung()), g -> {
                imImage = false;
                geraet = null;
                laeuft = false;
                fertig = false;
                s = 2;
                schrittMarken.clear();
                lies(ser);
            });
        }
    }

    /** Order for back-to-android with the Android slot as --slot (known from the recognition or the run). */
    private Auftrag zielAuftrag(String android) {
        Auftrag z = new Auftrag();
        z.fastboot = a.fastboot;
        z.arbeit = a.arbeit;
        z.modell = a.modell;
        z.warteSekunden = a.warteSekunden;
        z.userdataLoeschen = a.userdataLoeschen;
        z.tuxling = a.tuxling;
        z.installerImage = a.installerImage;
        z.slot = android;
        return z;
    }

    private void suche() {
        hintergrund("Search for phones", () -> Fastboot.geraete(a.fastboot), this::gefunden);
    }

    private void gefunden(List<String> l) {
        suchFehler = null;
        telefone = l;
        if (l.size() == 1 && geraet == null) lies(l.get(0));
        else zeige();
    }

    private boolean suchtLeise;
    private boolean gesucht;               // the first search on this page is over: "no phone found" is a result
    private boolean notmodus;              // OnePlus 6: connected in the emergency mode instead of fastboot
    private String suchFehler;             // why the search in the background fails (fastboot missing), null = it works

    /** Called by a timer: while the connection page shows no phone, look for one; the page is drawn again only when something changed. */
    private void sucheLeise() {
        if (s != 2 || !telefone.isEmpty() || laeuft || suchtLeise) return;
        suchtLeise = true;
        Thread t = new Thread(() -> {
            List<String> l = List.of();
            String fehler = null;
            try {
                l = Fastboot.geraete(a.fastboot);
            } catch (IOException | RuntimeException e) {
                fehler = "Search for phones: " + e.getMessage();
            }
            List<String> g = l;
            String x = fehler;
            boolean nm = l.isEmpty() && op6() && Fastboot.notmodus();
            SwingUtilities.invokeLater(() -> {
                suchtLeise = false;
                if (s != 2 || !telefone.isEmpty() || laeuft) return;
                if (!g.isEmpty()) gefunden(g);
                else if (!gesucht || nm != notmodus || !java.util.Objects.equals(x, suchFehler)) {
                    notmodus = nm;
                    gesucht = true;
                    suchFehler = x;
                    zeige();
                }
            });
        }, "Search for phones");
        t.setDaemon(true);
        t.start();
    }

    /** OnePlus 6: only the state of the bootloader or the content from the installer image. */
    private void liesOp6(String serial) {
        hintergrund("Read the phone", () -> Enchilada.geraet(new Fastboot(a.fastboot, serial, meldung()), a.arbeit, meldung()), g -> {
            geraet = g;
            imImage = g.userspace();
            if (!imImage) {
                bootloader = g;
                aktivVorher = g.aktiverSlot();
            }
            zeige();
        });
    }

    /** OnePlus 6: starts the installer image from memory or replaces another one that runs already. */
    private void starteOp6() {
        a.slot = null;
        Enchilada.beginne(a);
        if (bootloader != null && a.lage.vorher == null) a.lage.vorher = bootloader.aktiverSlot();
        hintergrund("Start the installer image", () -> {
            Fastboot fb = new Fastboot(a.fastboot, geraet.serial(), meldung());
            a.tuxling = tuxPfad;
            Dateien.Teile t = Dateien.teile(a, meldung());
            Geraet jetzt = Enchilada.geraet(fb, a.arbeit, meldung());
            if (jetzt.userspace()) Enchilada.ersetzeAnderesImage(fb, jetzt, t.installer(), a, meldung());
            else Enchilada.starteInstallerImage(fb, jetzt, t.installer(), a, meldung());
            Geraet g = Enchilada.geraet(fb, a.arbeit, meldung());
            Enchilada.pruefeModell(g.inhalt());
            a.lage.slots = SlotLeser.beide(SlotLeser.telefon(new Telefon(fb, a.arbeit.resolve("uebertragung"), meldung()), meldung()), meldung());
            return g;
        }, g -> {
            geraet = g;
            imImage = true;
            a.slot = SlotLeser.vorschlag(a.lage.slots, g.var("current-slot"));
            Enchilada.beginne(a);
            s = 3;
            zeige();
        }, null, this::abbruch);
    }

    private void lies(String serial) {
        if (op6()) { liesOp6(serial); return; }
        erkennung = null;
        erkennungLaeuft = true;
        hintergrund("Read the phone", () -> {
            Fastboot fb = new Fastboot(a.fastboot, serial, meldung());
            meldung().status("Reading the phone …", 0, 0);
            Geraet g = Ablauf.geraet(fb, a.arbeit, meldung());
            SwingUtilities.invokeLater(() -> {
                geraet = g;
                imImage = g.userspace();
                if (imImage) a.slot = g.var("current-slot");
                else aktivVorher = g.aktiverSlot();
                zeige();
            });
            if (!g.userspace() && !Ablauf.pruefeBootloader(g, a.modell).isEmpty()) return new Object[] {g, null};
            a.tuxling = tuxPfad;
            return new Object[] {g, Ablauf.erkenne(fb, g, a, meldung())};
        }, r -> {
            erkennungLaeuft = false;
            geraet = (Geraet) r[0];
            erkennung = (Erkennung.Ergebnis) r[1];
            imImage = geraet.userspace();
            if (!imImage && erkennung != null && erkennung.empfehlung().ziel() != null) a.slot = erkennung.empfehlung().ziel();
            if (!imImage && erkennung != null && !erkennung.empfehlung().stockVomTelefon() && a.stock.equals("phone"))
                a.stock = zuletzt.getOrDefault("stockdatei", "");
            zeige();
        }, () -> erkennungLaeuft = false);
    }

    /** Confirmation before the first write: boot_<s> gets the installer image (lisbon cannot start from memory). */
    private boolean bestaetigeBoot() {
        List<String> w = new ArrayList<>();
        if (erkennung != null) w.addAll(erkennung.warnungenFuer(a.slot));
        StringBuilder h = new StringBuilder("<html><div style='width:520px'>");
        for (String x : w) h.append("<p style='color:#B3261E'><b>").append(esc(x)).append("</b></p><br>");
        for (String x : Ablauf.bootWarnung(a.slot, erkennung)) h.append("<p>").append(esc(x)).append("</p><br>");
        h.append("</div></html>");
        Object[] knoepfe = {"Write boot_" + a.slot + " and start", "Cancel"};
        int r = JOptionPane.showOptionDialog(f, h.toString(), "Write boot_" + a.slot + "?", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, knoepfe, knoepfe[1]);
        return r == 0;
    }

    private static String esc(String t) { return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    private void starteImage() {
        if (op6()) { starteOp6(); return; }
        a.lage.slot = a.slot;
        a.lage.android = Ablauf.anderer(a.slot);
        Erkennung.SlotInhalt o = erkennung == null ? null : erkennung.slot(Ablauf.anderer(a.slot));
        a.lage.androidFassung = o != null && o.android() ? o.boot().fassung() : null;
        hintergrund("Start the installer image", () -> {
            Fastboot fb = new Fastboot(a.fastboot, geraet.serial(), meldung());
            a.tuxling = tuxPfad;
            Ablauf.pruefeDateien(a);
            Dateien.Teile t = Dateien.teile(a, meldung());
            a.lage.schritt("Start the installer image", "running");
            Ablauf.starteInstallerImage(fb, geraet, a.slot, t.installer(), a, meldung());
            a.lage.schritt("Start the installer image", "ok");
            a.lage.modus = "installer image";
            Geraet g = Ablauf.geraet(fb, a.arbeit, meldung());
            return new Object[] {g, Ablauf.erkenne(fb, g, a, meldung())};
        }, r -> {
            Geraet g = (Geraet) r[0];
            geraet = new Geraet(g.serial(), true, g.vars(), g.inhalt());
            erkennung = (Erkennung.Ergebnis) r[1];
            imImage = true;
            s = 3;
            zeige();
        }, null, this::abbruch);
    }

    /** Installer image running: replace it if it is not the chosen one, read the content again, then page 4. */
    private void pruefeImage() {
        if (op6()) { starteOp6(); return; }
        hintergrund("Check the installer image", () -> {
            Fastboot fb = new Fastboot(a.fastboot, geraet.serial(), meldung());
            a.tuxling = tuxPfad;
            Ablauf.pruefeDateien(a);
            Dateien.Teile t = Dateien.teile(a, meldung());
            Ablauf.ersetzeAeltereImage(fb, geraet, a.slot, t.installer(), a, meldung());
            Geraet g = Ablauf.geraet(fb, a.arbeit, meldung());
            return new Object[] {g, Ablauf.erkenne(fb, g, a, meldung())};
        }, r -> {
            geraet = (Geraet) r[0];
            erkennung = (Erkennung.Ergebnis) r[1];
            s = 3;
            zeige();
        }, null, this::abbruch);
    }

    private void entsperrDialog() {
        JDialog d = new JDialog(f, "Unlock the bootloader", true);
        JPanel p = senkrecht();
        p.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        JTextArea daten = new JTextArea("reading …", 3, 50);
        daten.setLineWrap(true);
        daten.setEditable(false);
        daten.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        p.add(new JLabel("Copy this unlock data (from fastboot oem get_unlock_data):"));
        p.add(new JScrollPane(daten));
        p.add(grau("Enter it on the unlock page of Motorola and request the key by e-mail."));
        JTextField schl = new JTextField(30);
        p.add(feldZeile("Key", schl));
        p.add(hinweis("fehler", "<b>Unlocking resets the phone.</b> All data in Android (userdata) is erased. The phone"
                + " restarts afterwards; back to the bootloader with Volume down + Power."));
        JPanel kn = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        kn.setOpaque(false);
        JButton ab = new JButton("Cancel"), ok = new JButton("Unlock");
        ok.setBackground(FEHLER);
        ok.setForeground(Color.WHITE);
        ab.addActionListener(e -> d.dispose());
        ok.addActionListener(e -> {
            String key = schl.getText().trim();
            if (key.isEmpty()) return;
            d.dispose();
            hintergrund("Unlock", () -> new Fastboot(a.fastboot, geraet.serial(), meldung()).pruefe(120, false, "oem", "unlock", key),
                    l -> { JOptionPane.showMessageDialog(f, String.join("\n", l)); geraet = null; suche(); });
        });
        kn.add(ab);
        kn.add(ok);
        p.add(kn);
        d.getContentPane().add(p);
        d.pack();
        d.setLocationRelativeTo(f);
        Thread t = new Thread(() -> {
            String txt;
            try {
                txt = Ablauf.entsperrdaten(new Fastboot(a.fastboot, geraet.serial(), meldung()));
            } catch (IOException e) {
                txt = "not readable: " + e.getMessage();
            }
            String x = txt;
            SwingUtilities.invokeLater(() -> daten.setText(x));
        });
        t.setDaemon(true);
        t.start();
        d.setVisible(true);
    }

    private void installiere() {
        laeuft = true;
        a.tuxling = tuxPfad;
        fuss();
        Meldung m = meldung();
        Thread t = new Thread(() -> {
            try {
                Meldung md = Main.mitDatei(m, a);
                Ablauf.lauf(a, md, null, (nr, zustand) -> SwingUtilities.invokeLater(() -> {
                    if (nr >= schrittMarken.size()) return;
                    JLabel l = schrittMarken.get(nr);
                    String txt = l.getText().substring(3);
                    l.setText((zustand.equals("ok") ? "✓  " : zustand.equals("warning") ? "!  " : "●  ") + txt);
                    l.setForeground(zustand.equals("ok") ? OK : zustand.equals("warning") ? WARN : AKZENT);
                }));
                SwingUtilities.invokeLater(() -> { fertig = true; laeuft = false; balken.setValue(1000); fuss(); });
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> {
                    laeuft = false;
                    fertig = true;
                    log.append("ERROR: " + e.getMessage() + "\n");
                    fuss();
                    abbruch(e);
                });
            }
        }, "installation");
        t.setDaemon(true);
        t.start();
    }

    private Meldung meldung() {
        return new Meldung() {
            public void info(String text) { SwingUtilities.invokeLater(() -> { log.append(text + "\n"); log.setCaretPosition(log.getDocument().getLength()); }); }

            public void warnung(String text) { info("WARNING: " + text); }

            public void fortschritt(String was, long jetzt, long gesamt) {
                SwingUtilities.invokeLater(() -> {
                    if (gesamt > 0) balken.setValue((int) (jetzt * 1000 / gesamt));
                    balken.setString(was + ": " + Hilfe.groesse(jetzt) + (gesamt > 0 ? " of " + Hilfe.groesse(gesamt) : ""));
                });
            }

            public void prozent(String was, int prozent) {
                SwingUtilities.invokeLater(() -> {
                    balken.setValue(prozent * 10);
                    balken.setString(was + ": " + prozent + " %");
                });
            }

            public void status(String text, int schritt, int von) {
                info(text);
                SwingUtilities.invokeLater(() -> {
                    status.setText(text);
                    balken.setIndeterminate(von <= 0);
                    if (von > 0) balken.setValue((int) Math.min(1000, schritt * 1000L / von));
                    balken.setString(text);
                });
            }
        };
    }

    private void fehler(String text) {
        JOptionPane.showMessageDialog(f, text, "Error", JOptionPane.ERROR_MESSAGE);
    }

    // ------------------------------------------------------------------------------------------------------------
    // building blocks
    // ------------------------------------------------------------------------------------------------------------

    static long zahl(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static JPanel senkrecht() {
        JPanel p = new JPanel() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void addImpl(Component c, Object o, int i) {
                if (c instanceof JComponent j) j.setAlignmentX(Component.LEFT_ALIGNMENT);
                super.addImpl(c, o, i);
            }
        };
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        return p;
    }

    /** Page area: follows the width of the window, scrolls vertically. */
    private static final class Seite extends JPanel implements javax.swing.Scrollable {
        private static final long serialVersionUID = 1L;

        Seite() { super(new BorderLayout()); }

        public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }

        public int getScrollableUnitIncrement(java.awt.Rectangle r, int o, int d) { return 16; }

        public int getScrollableBlockIncrement(java.awt.Rectangle r, int o, int d) { return r.height - 32; }

        public boolean getScrollableTracksViewportWidth() { return true; }

        public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private static JPanel zeile() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private static Component abstand(int h) { return Box.createVerticalStrut(h); }

    private static JLabel ueberschrift(String t) {
        JLabel l = new JLabel(t);
        l.setFont(l.getFont().deriveFont(Font.BOLD, 20f));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static JLabel unter(String t) {
        JLabel l = new JLabel("<html><div style='width:540px'>" + t + "</div></html>");
        l.setForeground(GRAU);
        l.setBorder(BorderFactory.createEmptyBorder(4, 0, 14, 0));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static JLabel fett(String t) {
        JLabel l = new JLabel(t);
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        return l;
    }

    private static JLabel farbig(String t, Color c) {
        JLabel l = new JLabel(t);
        l.setForeground(c);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static JLabel grau(String t) { return farbig(t, GRAU); }

    /** Text wrapped to the width of a card. */
    private static String umbruch(String t) {
        return "<html><div style='width:500px'>" + t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</div></html>";
    }

    private static JLabel gruen(String t) { return farbig(t, OK); }

    private static JLabel rot(String t) { return farbig(t, FEHLER); }

    private static JPanel karte(String titel) {
        JPanel p = senkrecht();
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(0, 0, 12, 0), BorderFactory.createLineBorder(LINIE, 1, true)),
                BorderFactory.createEmptyBorder(10, 14, 10, 14)));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fett(titel));
        return p;
    }

    private static JComponent hinweis(String art, String html) {
        JLabel l = new JLabel("<html><div style='width:480px'>" + html + "</div></html>");
        Color hg = art.equals("warn") ? WARN_HELL : art.equals("fehler") ? FEHLER_HELL : INFO_HELL;
        Color rand = art.equals("warn") ? new Color(0xE8A33A) : art.equals("fehler") ? FEHLER : new Color(0x8BA6C2);
        l.setOpaque(true);
        l.setBackground(hg);
        l.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 4, 0, 0, rand),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel p = senkrecht();
        p.setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 0));
        p.add(l);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private static JComponent wahl(ButtonGroup g, boolean an, String titel, String text, Runnable gewaehlt) {
        JRadioButton r = new JRadioButton("<html><b>" + titel + "</b><br><span style='color:#6B7380'>" + text + "</span></html>", an);
        r.setOpaque(true);
        r.setBackground(an ? AKZENT_HELL : Color.WHITE);
        r.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(an ? AKZENT : LINIE, 2, true),
                BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        r.setBorderPainted(true);
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        r.setMaximumSize(new Dimension(760, 110));
        if (gewaehlt != null) r.addActionListener(e -> gewaehlt.run());
        g.add(r);
        JPanel p = senkrecht();
        p.setBorder(BorderFactory.createEmptyBorder(0, 0, 10, 0));
        p.add(r);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private static void sperre(JComponent c) {
        c.setEnabled(false);
        for (Component x : c.getComponents()) x.setEnabled(false);
    }

    private static JPanel pruefZeile(String was, String wert, boolean gut) {
        JPanel z = zeile();
        z.add(pruefMarke(was, wert, gut));
        return z;
    }

    private static JLabel pruefMarke(String was, String wert, boolean gut) {
        JLabel l = new JLabel("<html><span style='color:#6B7380'>" + was + ":</span> " + wert + "  <b>" + (gut ? "✓" : "✗") + "</b></html>");
        l.setForeground(gut ? TEXT : FEHLER);
        return l;
    }

    private static JPanel feldZeile(String was, JComponent feld) {
        JPanel z = zeile();
        JLabel l = new JLabel(was);
        l.setForeground(GRAU);
        l.setPreferredSize(new Dimension(170, 24));
        z.add(l);
        z.add(feld);
        return z;
    }

    private JPanel dateiZeile(String was, Path wert, boolean ordner, Consumer<Path> gesetzt) {
        JTextField t = new JTextField(wert == null ? "" : wert.toString(), 34);
        t.addActionListener(e -> gesetzt.accept(t.getText().isBlank() ? null : Path.of(t.getText().trim())));
        t.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                gesetzt.accept(t.getText().isBlank() ? null : Path.of(t.getText().trim()));
                fuss();
            }
        });
        JButton b = new JButton("Choose …");
        b.addActionListener(e -> {
            JFileChooser c = new JFileChooser(wert != null ? wert.toFile() : a.arbeit.toFile());
            if (ordner) c.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (c.showOpenDialog(f) == JFileChooser.APPROVE_OPTION) {
                t.setText(c.getSelectedFile().toString());
                gesetzt.accept(c.getSelectedFile().toPath());
                fuss();
            }
        });
        JPanel z = feldZeile(was, t);
        z.add(b);
        return z;
    }

    /** Bar of the split between Android and tuxling. */
    private static final class Teilung extends JComponent {
        private static final long serialVersionUID = 1L;
        private long android, gesamt;

        Teilung() {
            setPreferredSize(new Dimension(700, 40));
            setMaximumSize(new Dimension(760, 40));
            setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        void setze(long a, long g) { android = a; gesamt = g; repaint(); }

        static String gib(long b) { return String.format("%.1f GiB", b / (double) (1L << 30)); }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth() - 2, h = 32;
            int aw = gesamt > 0 ? (int) (w * android / gesamt) : 0;
            aw = Math.max(android > 0 ? 140 : 0, aw);
            g.setColor(new Color(0x8BA6C2));
            g.fillRect(1, 4, aw, h);
            g.setColor(AKZENT);
            g.fillRect(1 + aw, 4, w - aw, h);
            g.setColor(Color.WHITE);
            g.setFont(getFont().deriveFont(Font.BOLD, 12f));
            if (aw > 0) g.drawString("Android " + gib(android), 8, 25);
            g.drawString("tuxling " + gib(Math.max(0, gesamt - android)), aw + 10, 25);
        }
    }

    /** The tuxling logo (penguin phone), drawn from its shapes on a 120 x 120 grid. */
    static final class Logo implements Icon {
        private final int n;

        Logo(int n) { this.n = n; }

        public int getIconWidth() { return n; }

        public int getIconHeight() { return n; }

        static java.awt.Image bild(int n) {
            java.awt.image.BufferedImage b = new java.awt.image.BufferedImage(n, n, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = b.createGraphics();
            new Logo(n).paintIcon(null, g, 0, 0);
            g.dispose();
            return b;
        }

        public void paintIcon(Component c, Graphics g0, int x, int y) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(x, y);
            g.scale(n / 120.0, n / 120.0);
            g.setColor(AKZENT);
            g.fill(new RoundRectangle2D.Double(34, 104, 18, 8, 8, 8));
            g.fill(new RoundRectangle2D.Double(68, 104, 18, 8, 8, 8));
            g.setColor(new Color(0x2B313A));
            g.fill(new RoundRectangle2D.Double(28, 8, 64, 100, 36, 36));
            g.setColor(DUNKEL);
            g.fill(new RoundRectangle2D.Double(52, 15, 16, 4, 4, 4));
            Path2D k = new Path2D.Double();
            k.moveTo(38, 48);
            k.curveTo(38, 32, 52, 28, 60, 40);
            k.curveTo(68, 28, 82, 32, 82, 48);
            k.lineTo(82, 88);
            k.quadTo(82, 98, 72, 98);
            k.lineTo(48, 98);
            k.quadTo(38, 98, 38, 88);
            k.closePath();
            g.setColor(new Color(0xDDE6EE));
            g.fill(k);
            g.setColor(DUNKEL);
            g.fill(new java.awt.geom.Ellipse2D.Double(51 - 3.2, 45 - 3.2, 6.4, 6.4));
            g.fill(new java.awt.geom.Ellipse2D.Double(69 - 3.2, 45 - 3.2, 6.4, 6.4));
            Path2D s = new Path2D.Double();
            s.moveTo(53, 53);
            s.lineTo(67, 53);
            s.lineTo(60, 62);
            s.closePath();
            g.setColor(AKZENT);
            g.fill(s);
            g.setStroke(new BasicStroke(1));
            g.dispose();
        }
    }
}
