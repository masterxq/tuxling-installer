package tuxling.installer.pruef;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import tuxling.installer.Abbilder;
import tuxling.installer.Aktualisierung;
import tuxling.installer.Apps;
import tuxling.installer.Auftrag;
import tuxling.installer.Bezug;
import tuxling.installer.Blockquelle;
import tuxling.installer.BootImage;
import tuxling.installer.Erkennung;
import tuxling.installer.Json;
import tuxling.installer.Sparse;
import tuxling.installer.Tar;
import tuxling.installer.Meldung;
import tuxling.installer.Zuletzt;

/** Checks of the format code without the stock package (no JUnit): java -cp ... tuxling.installer.pruef.Pruefungen */
public final class Pruefungen {
    private static int fehler, gut;

    private static void soll(boolean b, String was) {
        if (b) gut++;
        else { fehler++; System.out.println("ERROR: " + was); }
    }

    public static void main(String[] a) throws Exception {
        json();
        sparse();
        tar();
        boot();
        zuletzt();
        bezug();
        empfehlung();
        lkAntwort();
        usbNetz(a.length > 0 ? Path.of(a[0]) : null);
        proxy(a.length > 0 ? Path.of(a[0]) : null);
        System.out.println("Checks: " + gut + " passed, " + fehler + " failed");
        System.exit(fehler == 0 ? 0 : 1);
    }

    static Erkennung.SlotInhalt slot(String s, String art, String fassung, List<String> fw) {
        Abbilder.Bekannt b = art == null ? null : new Abbilder.Bekannt(art, fassung, "boot", 4096, "0".repeat(64), "0".repeat(64), "");
        return new Erkennung.SlotInhalt(s, true, b, fw);
    }

    /** Answer of "oem partition sha256" as the Motorola lk of the Moto G60s prints it (INFO lines). */
    static void lkAntwort() throws IOException {
        List<String> z = List.of("boot_a: offset=0x0, size=0x1000", "sha256sum: ",
                "3ba06f05e26277ea47662f79fc2c8ab114bc0b935602f70410fd32b36537", "289d");
        soll(Erkennung.lkAntwort(z, "boot_a", 0, 4096, "S").equals("3ba06f05e26277ea47662f79fc2c8ab114bc0b935602f70410fd32b36537289d"),
                "lk sha256: value over two lines");
        boolean versatz = false;
        try {
            Erkennung.lkAntwort(z, "boot_b", 0, 4096, "S");
        } catch (Erkennung.Versatz e) {
            versatz = true;
        }
        soll(versatz, "lk sha256: answer for another partition = shifted answers");
        versatz = false;
        try {
            Erkennung.lkAntwort(List.of("product: lisbon"), "boot_a", 0, 4096, "S");
        } catch (Erkennung.Versatz e) {
            versatz = true;
        }
        soll(versatz, "lk sha256: answer without a range = shifted answers");
    }

    /** Proposal of the target slot for the cases the bootloader can show. */
    static void empfehlung() {
        java.util.Set<String> u = java.util.Set.of("S3RLS32.114-25-13");
        String f = "S3RLS32.114-25-13";
        Erkennung.Empfehlung e = Erkennung.empfehle(new java.util.LinkedHashMap<>(Map.of("a", slot("a", "android", f, List.of()),
                "b", slot("b", "tuxling", "DK77", null))), "b", f, u);
        soll("b".equals(e.ziel()) && e.stockVomTelefon() && e.eindeutig() && e.text().startsWith("Android " + f + " is on slot a and stays;"),
                "proposal: Android a, tuxling b -> b, stock from the phone: " + e);
        e = Erkennung.empfehle(new java.util.LinkedHashMap<>(Map.of("a", slot("a", "android", "S3RLS32.114-25-3", null),
                "b", slot("b", "installer", "X", null))), "a", "S3RLS32.114-25-3", u);
        soll("b".equals(e.ziel()) && !e.stockVomTelefon() && e.text().contains("stock package S3RLS32.114-25-13 is needed"),
                "proposal: Android 25-3 -> package needed: " + e);
        e = Erkennung.empfehle(new java.util.LinkedHashMap<>(Map.of("a", slot("a", "android", f, List.of("lk_a")),
                "b", slot("b", "android", f, List.of()))), "a", f, u);
        soll("a".equals(e.ziel()) && e.stockVomTelefon() && e.text().contains("as well"),
                "proposal: Android on both, b with matching firmware stays: " + e);
        e = Erkennung.empfehle(new java.util.LinkedHashMap<>(Map.of("a", slot("a", null, null, null),
                "b", slot("b", null, null, null))), "a", f, u);
        soll(e.ziel() == null && !e.eindeutig() && !e.warnungen().isEmpty() && e.text().contains("no slot holds its boot image"),
                "proposal: both unknown -> no target, warning: " + e);
        e = Erkennung.empfehle(new java.util.LinkedHashMap<>(Map.of("a", slot("a", null, null, null),
                "b", slot("b", "tuxling", "DK77", null))), "a", "", u);
        soll("b".equals(e.ziel()) && e.eindeutig() && !e.stockVomTelefon() && e.text().contains("No Android found"),
                "proposal: no Android, tuxling b -> b, package: " + e);
    }

    /** Last used paths of the GUI: written and read back, only known keys, missing file = nothing. */
    static void bezug() throws IOException {
        Path d = Files.createTempDirectory("tuxling-bezug-");
        String h = "ab".repeat(32);
        String j = "[{\"tag_name\":\"v20270101.0000\",\"draft\":true,\"assets\":[]},"
                + "{\"tag_name\":\"v20261216.0645\",\"published_at\":\"2026-12-16T07:44:34Z\",\"assets\":["
                + "{\"name\":\"SHA256SUMS\",\"size\":90,\"browser_download_url\":\"https://example.org/S\"},"
                + "{\"name\":\"tuxling-lisbon-20261216.0645.zip\",\"size\":5,\"digest\":\"sha256:" + h + "\","
                + "\"browser_download_url\":\"https://example.org/a.zip\"}]},"
                + "{\"tag_name\":\"v20261201.0000\",\"assets\":[{\"name\":\"tuxling-lisbon-20261201.0000.zip\",\"size\":7,"
                + "\"browser_download_url\":\"https://example.org/b.zip\"}]},"
                + "{\"tag_name\":\"v20261101.0000\",\"assets\":[{\"name\":\"tuxling-enchilada-20261101.0000.zip\",\"size\":7,"
                + "\"digest\":\"sha256:" + h + "\",\"browser_download_url\":\"https://example.org/c.zip\"}]}]";
        List<Bezug.Ausgabe> l = Bezug.parse(j, "lisbon", d);
        soll(l.size() == 1 && l.get(0).fassung().equals("20261216.0645") && l.get(0).neueste() && l.get(0).sha256().equals(h)
                && l.get(0).lokal() == null && l.get(0).datum().equals("2026-12-16"),
                "releases: draft, release without checksum and other model left out: " + l);
        Path z = Files.createDirectories(Bezug.ordner(d)).resolve("tuxling-lisbon-20261216.0645.zip");
        Files.write(z, new byte[5]);
        Files.write(Bezug.ordner(d).resolve("tuxling-lisbon-20261201.0000.zip.part"), new byte[3]);
        l = Bezug.parse(j, "lisbon", d);
        soll(z.equals(l.get(0).lokal()) && Bezug.lade(l.get(0), d, Meldung.STILL).equals(z), "releases: a downloaded package is taken as it lies there");
        soll(Bezug.vorhanden("lisbon", d).equals(List.of(z)) && Bezug.belegt(d) == 8, "releases: downloaded packages and their size");
        soll(Bezug.istWahl("latest") && Bezug.istWahl("v20261216.0645") && Bezug.istWahl("20261216.0645") && !Bezug.istWahl("t.zip"),
                "releases: latest and versions are choices, file names are not");
        soll(Bezug.aufraeumen(d, z) == 3 && Files.exists(z) && Bezug.aufraeumen(d, null) == 5, "releases: clean up keeps the chosen package");
        Files.delete(Bezug.ordner(d));
        Files.delete(d);
    }

    static void zuletzt() throws IOException {
        Path d = Files.createTempDirectory("lisbon-zuletzt-");
        Path f = d.resolve("tuxling-installer/last-used.properties");
        soll(Zuletzt.laden(f).isEmpty(), "last used: empty without a file");
        Map<String, String> w = Map.of("stock", "/a b/fw-25-13", "boot", "/x/boot ä.img", "rootfs", "/x/r.tar.gz", "slot", "b",
                "serial", "GEHEIM");
        Zuletzt.speichern(f, w);
        Map<String, String> r = Zuletzt.laden(f);
        soll(r.equals(Map.of("stock", "/a b/fw-25-13", "boot", "/x/boot ä.img", "rootfs", "/x/r.tar.gz", "slot", "b")),
                "last used: paths and slot read back: " + r);
        soll(!Files.readString(f).contains("GEHEIM"), "last used: no serial number in the file");
        Files.delete(f);
        Files.delete(f.getParent());
        Files.delete(d);
    }

    static void json() {
        String t = "{\"a\": [1, -2, 3.5, true, null, \"x\\\"y\\u00e4\"], \"b\": {}}";
        Object o = Json.lies(t);
        soll(Json.lies(Json.schreibe(o)).equals(o), "JSON: write and read give the same");
        boolean f = false;
        try { Json.lies("{\"a\": 1,}"); } catch (IllegalArgumentException e) { f = true; }
        soll(f, "JSON: comma before } refused");
        f = false;
        try { Json.lies("{\"a\": 1, \"a\": 2}"); } catch (IllegalArgumentException e) { f = true; }
        soll(f, "JSON: duplicate key refused");
    }

    /** Sparse image with RAW, FILL, DONT_CARE, CRC32 chunks, block size 4096, 10 blocks. */
    static void sparse() throws IOException {
        int bs = 4096;
        byte[] erwartet = new byte[10 * bs];
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ByteBuffer h = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(Sparse.MAGIC).putShort((short) 1).putShort((short) 0).putShort((short) 28).putShort((short) 12)
                .putInt(bs).putInt(10).putInt(5).putInt(0);
        o.write(h.array());
        byte[] roh = new byte[2 * bs];
        for (int i = 0; i < roh.length; i++) roh[i] = (byte) (i * 7 + 3);
        o.write(chunk(0xCAC3, 2, 12));                     // blocks 0-1 don't care
        o.write(chunk(0xCAC1, 2, 12 + roh.length));        // blocks 2-3 raw
        o.write(roh);
        System.arraycopy(roh, 0, erwartet, 2 * bs, roh.length);
        o.write(chunk(0xCAC2, 3, 16));                     // blocks 4-6 fill
        o.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0x11223344).array());
        for (int i = 4 * bs; i < 7 * bs; i++) erwartet[i] = (byte) (0x11223344 >>> (8 * (i & 3)));
        o.write(chunk(0xCAC4, 0, 16));                     // crc
        o.write(new byte[4]);
        o.write(chunk(0xCAC3, 3, 12));                     // blocks 7-9 don't care
        byte[] img = o.toByteArray();
        Blockquelle q = Sparse.bild(List.of(Blockquelle.speicher(img)));
        soll(q.groesse() == erwartet.length, "sparse: size");
        soll(Arrays.equals(q.lies(0, erwartet.length), erwartet), "sparse: content with random access");
        soll(Arrays.equals(q.lies(3 * bs - 5, 10), Arrays.copyOfRange(erwartet, 3 * bs - 5, 3 * bs + 5)), "sparse: read across a chunk boundary");
        byte[] strom = new byte[erwartet.length];
        Sparse.strom(new ByteArrayInputStream(img), new Sparse.Besucher() {
            public void roh(long block, long n, InputStream d) throws IOException {
                byte[] x = d.readAllBytes();
                System.arraycopy(x, 0, strom, (int) (block * bs), x.length);
            }

            public void fuellung(long block, long n, int m) {
                for (long i = block * bs; i < (block + n) * bs; i++) strom[(int) i] = (byte) (m >>> (8 * (i & 3)));
            }
        });
        soll(Arrays.equals(strom, erwartet), "sparse: content as a stream");
        soll(Sparse.ersterDatenblock(new ByteArrayInputStream(img)) == 2, "sparse: first data block");
    }

    private static byte[] chunk(int typ, int bloecke, int gesamt) {
        return ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putShort((short) typ).putShort((short) 0)
                .putInt(bloecke).putInt(gesamt).array();
    }

    static void tar() throws IOException {
        Tar t = new Tar(0);
        String lang = "a/" + "b".repeat(120) + "/datei";
        String sehrLang = "c".repeat(170) + "/" + "d".repeat(110);
        t.datei("kurz.txt", 0644, "hallo".getBytes(StandardCharsets.UTF_8));
        t.datei(lang, 0755, new byte[1000]);
        t.datei(sehrLang, 0644, new byte[513]);
        byte[] ar = t.fertig();
        soll(ar.length % 512 == 0, "tar: length a multiple of 512");
        Map<String, byte[]> m = Tar.lies(new ByteArrayInputStream(ar));
        soll(m.keySet().equals(new java.util.LinkedHashSet<>(List.of("kurz.txt", lang, sehrLang))), "tar: names (ustar prefix, pax)");
        soll(Arrays.equals(m.get("kurz.txt"), "hallo".getBytes(StandardCharsets.UTF_8)), "tar: content");
        boolean f = false;
        try { new Tar(0).datei("../x", 0644, new byte[0]); } catch (IOException e) { f = true; }
        soll(f, "tar: .. refused");
    }

    /** Boot image v2 with a gzip cpio ramdisk. */
    static void boot() throws IOException {
        int seite = 2048;
        byte[] kernel = new byte[3000];
        ByteArrayOutputStream cp = new ByteArrayOutputStream();
        cpio(cp, "init", 0100755, "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
        cpio(cp, "system/lib64/libc.so", 0100644, new byte[] {1, 2, 3});
        cpio(cp, "system/bin/sh", 0120777, "toybox".getBytes(StandardCharsets.UTF_8));
        cpio(cp, "TRAILER!!!", 0, new byte[0]);
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(gz)) { g.write(cp.toByteArray()); }
        byte[] rd = gz.toByteArray();
        int kseiten = (kernel.length + seite - 1) / seite, rseiten = (rd.length + seite - 1) / seite;
        byte[] img = new byte[seite * (1 + kseiten + rseiten)];
        ByteBuffer h = ByteBuffer.wrap(img).order(ByteOrder.LITTLE_ENDIAN);
        h.put("ANDROID!".getBytes(StandardCharsets.US_ASCII)).putInt(kernel.length).putInt(0x40080000).putInt(rd.length)
                .putInt(0x47c80000).putInt(0).putInt(0).putInt(0x4bc80000).putInt(seite).putInt(2);
        byte[] cl = "console=ttyS0 loglevel=3".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(cl, 0, img, 64, cl.length);
        System.arraycopy(rd, 0, img, seite * (1 + kseiten), rd.length);
        BootImage b = new BootImage(img);
        soll(b.version == 2 && b.cmdline().equals("console=ttyS0 loglevel=3"), "boot: header and cmdline");
        soll(b.laenge() == seite * (1L + kseiten + rseiten), "boot: length up to the end of the ramdisk");
        Map<String, BootImage.CpioEintrag> m = b.ramdiskDateien();
        soll(m.containsKey("system/lib64/libc.so") && Arrays.equals(m.get("system/lib64/libc.so").daten(), new byte[] {1, 2, 3}),
                "boot: file from the ramdisk");
        soll(m.get("system/bin/sh").istLink(), "boot: symlink in the ramdisk recognized");
    }

    private static void cpio(ByteArrayOutputStream o, String name, int modus, byte[] d) throws IOException {
        byte[] n = (name + "\0").getBytes(StandardCharsets.UTF_8);
        String h = String.format("070701%08x%08x%08x%08x%08x%08x%08x%08x%08x%08x%08x%08x%08x", 1, modus, 0, 0, 1, 0, d.length,
                0, 0, 0, 0, n.length, 0);
        o.write(h.getBytes(StandardCharsets.US_ASCII));
        o.write(n);
        while (o.size() % 4 != 0) o.write(0);
        o.write(d);
        while (o.size() % 4 != 0) o.write(0);
    }


    /** USB network of lisbon: the derivation of the installer equals /usr/lib/tuxling/usb-netz of the phone. */
    static void usbNetz(Path tuxling) throws Exception {
        if (tuxling == null) return;
        for (String serial : new String[] {"TEST0001", "QX11TEST0002", "x"}) {
            Process pr = new ProcessBuilder("sh", tuxling.resolve("rootfs/common/files/usr/lib/tuxling/usb-netz").toString(), serial)
                    .redirectErrorStream(true).start();
            String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
            pr.waitFor();
            Aktualisierung.Usb u = Aktualisierung.usb(serial);
            String mac = String.format("%02x:%02x:%02x:%02x:%02x:%02x", u.pcMac()[0], u.pcMac()[1], u.pcMac()[2], u.pcMac()[3],
                    u.pcMac()[4], u.pcMac()[5]);
            soll(out.contains("IP4=" + u.telefon().getHostAddress() + "\n") && out.contains("IP4_PC=" + u.pc().getHostAddress() + "\n")
                    && out.contains("HOST_MAC=" + mac + "\n") && out.contains("IP4_PREFIXLEN=" + u.praefix() + "\n"),
                    "USB network " + serial + ": installer and usb-netz agree: " + out.replace("\n", " "));
        }
    }

    static String http(int port, String anfrage) throws IOException {
        try (java.net.Socket c = new java.net.Socket("127.0.0.1", port)) {
            c.getOutputStream().write(anfrage.getBytes(StandardCharsets.ISO_8859_1));
            c.getOutputStream().flush();
            return new String(c.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    /**
     * Update through the installer on the loopback network: requests of the phone, refused proxy targets, and (with the
     * tuxling repo) the phone side installer-update with stubs for apt-get and apt-helper against the proxy.
     */
    static void proxy(Path tuxling) throws Exception {
        List<Apps.App> al = Apps.parse("# c\nweiler\tWeiler\tGame\tlisbon\tyes\naac\tAAC\tCodec\tlisbon,enchilada\tno\tnon-free\n");
        soll(al.size() == 2 && al.get(0).komponenten().isEmpty() && al.get(1).komponenten().equals(List.of("non-free")),
                "apps.list: optional components field: " + al);
        boolean abgelehnt = false;
        try { Apps.parse("aac\tAAC\tCodec\tlisbon\tno\tmain\n"); } catch (java.io.IOException e) { abgelehnt = true; }
        soll(abgelehnt, "apps.list: a component other than contrib and non-free is refused");
        Path liste = Files.createTempFile("apps-", ".list");
        Files.writeString(liste, "one\tOne\tx\tlisbon,enchilada\tyes\ntwo\tTwo\tx\tenchilada\tno\nthree\tThree\tx\tlisbon\tyes\n"
                + "four\tFour\tx\tenchilada\tyes\tnon-free\n");
        Auftrag av = new Auftrag();
        av.modell = "enchilada";
        av.appsListe = liste.toString();
        Apps.vorauswahl(av, Meldung.STILL);
        Files.delete(liste);
        soll(av.pakete.equals(List.of("one", "four")) && av.komponenten.equals(List.of("non-free")),
                "apps.list: preselected apps of the model with their components: " + av.pakete + " " + av.komponenten);
        soll(String.join(" ", new Auftrag().befehl()).contains("--apps none"), "command line without apps says so");
        Auftrag ak = new Auftrag();
        ak.pakete = List.of("aac");
        ak.komponenten = List.of("non-free");
        soll(Aktualisierung.auftrag(ak, "ZY0000", List.of()).contains("update.apps=aac\nupdate.components=non-free\n"),
                "update order: components of the chosen apps");
        java.net.InetAddress lo = java.net.InetAddress.getByName("127.0.0.1");
        Aktualisierung.Usb u = new Aktualisierung.Usb(null, java.net.InetAddress.getByName("127.0.0.2"), lo, 0x7f000000, 8);
        int port;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, lo)) { port = s.getLocalPort(); }
        Path d = Files.createTempDirectory("tuxling-proxy-");
        Path deb = d.resolve("meine-app_1.0_arm64.deb");
        Files.write(deb, ("!<arch>\n" + "x".repeat(70000)).getBytes(StandardCharsets.US_ASCII));
        List<Aktualisierung.Deb> debs = Aktualisierung.debs(d, Meldung.KONSOLE);
        List<String> meldungen = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Meldung m = new Meldung() {
            public void info(String t) { meldungen.add(t); }

            public void warnung(String t) { meldungen.add("WARNING: " + t); }
        };
        String token = Aktualisierung.neuesToken();
        boolean[] ergebnis = {false};
        Thread t = new Thread(() -> ergebnis[0] = Aktualisierung.diene(lo, u, token, debs, port, 20_000, 20_000, m));
        t.start();
        Thread.sleep(500);
        String r = http(port, "GET /tuxling/hello?token=falsch HTTP/1.0\r\n\r\n");
        soll(r.startsWith("HTTP/1.0 403"), "proxy: hello with a wrong token refused: " + r);
        r = http(port, "GET /tuxling/hello?token=" + token + " HTTP/1.0\r\n\r\n");
        soll(r.startsWith("HTTP/1.0 200") && r.matches("(?s).*\r\n\r\ntuxling-installer \\d+\n"), "proxy: hello: " + r);
        r = http(port, "CONNECT example.org:22 HTTP/1.1\r\nHost: example.org:22\r\n\r\n");
        soll(r.startsWith("HTTP/1.0 403"), "proxy: CONNECT to a port other than 443 refused: " + r);
        r = http(port, "GET http://example.org:8080/x HTTP/1.1\r\nHost: example.org:8080\r\n\r\n");
        soll(r.startsWith("HTTP/1.0 403"), "proxy: GET to a port other than 80 refused: " + r);
        r = http(port, "GET /etc/passwd HTTP/1.0\r\n\r\n");
        soll(r.startsWith("HTTP/1.0 403"), "proxy: other paths refused: " + r);
        r = http(port, "GET /tuxling/debs/fremd.deb?token=" + token + " HTTP/1.0\r\n\r\n");
        soll(r.startsWith("HTTP/1.0 404"), "proxy: unknown .deb: " + r);
        if (tuxling != null) {
            Path w = Files.createTempDirectory("tuxling-update-");
            Path bin = Files.createDirectories(w.resolve("bin"));
            Path log = w.resolve("apt.log");
            // apt-get: logs its arguments, reports progress on fd 3 like apt
            Files.writeString(bin.resolve("apt-get"), "#!/bin/sh\necho \"apt-get $*\" >> " + log + "\n"
                    + "case \"$*\" in *Acquire::http::Proxy=http://127.0.0.1:" + port + "/*) ;; *) exit 9 ;; esac\n"
                    + "case \"$*\" in *' clean'*) exit 0 ;; *' install '*) mkdir -p $TUXLING_APT_DIR/apt.conf.d; : > $TUXLING_APT_DIR/apt.conf.d/50appstream ;; esac\n"
                    + "printf 'dlstatus:1:20.5:Fetching x\\n' >&3 2>/dev/null; sleep 1.1; printf 'pmstatus:x:80:Unpacking x\\n' >&3 2>/dev/null\n");
            // apt-helper download-file URL TARGET SHA256:HASH
            Files.writeString(bin.resolve("apt-helper"), "#!/bin/sh\nwhile [ \"$1\" = -o ]; do shift 2; done\n"
                    + "python3 -I -c 'import sys,urllib.request,hashlib; d=urllib.request.urlopen(sys.argv[1]).read();"
                    + " open(sys.argv[2],\"wb\").write(d); sys.exit(0 if \"SHA256:\"+hashlib.sha256(d).hexdigest()==sys.argv[3] else 1)' \"$2\" \"$3\" \"$4\"\n");
            bin.resolve("apt-get").toFile().setExecutable(true);
            bin.resolve("apt-helper").toFile().setExecutable(true);
            Path dir = Files.createDirectories(w.resolve("installer"));
            Files.writeString(dir.resolve("update.conf"), "port=" + port + "\nhost=127.0.0.1\ntoken=" + token + "\nupgrade=yes\n"
                    + "apps=weiler linauto-ui\ncomponents=non-free\ndebs=" + debs.get(0).name() + ":" + debs.get(0).sha256() + "\n");
            Path aptdir = Files.createDirectories(w.resolve("apt"));
            Files.writeString(aptdir.resolve("sources.list"), "deb [arch=arm64] http://deb.debian.org/debian forky main non-free-firmware\n");
            ProcessBuilder pb = new ProcessBuilder("bash", tuxling.resolve("rootfs/common/files/usr/lib/tuxling/installer-update").toString())
                    .redirectErrorStream(true);
            pb.environment().put("PATH", bin + ":" + System.getenv("PATH"));
            pb.environment().put("TUXLING_UPDATE_DIR", dir.toString());
            pb.environment().put("TUXLING_APT_HELPER", bin.resolve("apt-helper").toString());
            pb.environment().put("TUXLING_UPDATE_WARTEN", "10");
            pb.environment().put("TUXLING_APT_DIR", aptdir.toString());
            Process pr = pb.start();
            String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int rc = pr.waitFor();
            t.join(20_000);
            String apt = Files.exists(log) ? Files.readString(log) : "";
            soll(rc == 0 && ergebnis[0], "installer-update: done reported to the installer (rc " + rc + "): " + out + " " + meldungen);
            soll(apt.contains(" update") && apt.contains("--with-new-pkgs upgrade")
                    && apt.contains("install weiler linauto-ui " + dir.resolve("debs").resolve(debs.get(0).name())),
                    "installer-update: apt update, upgrade, install of the apps and the fetched .deb: " + apt);
            soll(apt.lastIndexOf(" update\n") > apt.indexOf(" install "),
                    "installer-update: an app that brings appstream gets the app catalogue: " + apt);
            soll(meldungen.stream().anyMatch(x -> x.contains("upgrade 80 %: Unpacking x")), "installer-update: apt progress reaches the installer: " + meldungen);
            Path komp = aptdir.resolve("sources.list.d/debian-components.list");
            soll(Files.exists(komp) && Files.readString(komp).equals("deb http://deb.debian.org/debian forky non-free\n"),
                    "installer-update: components of the order added to the package sources: " + (Files.exists(komp) ? Files.readString(komp) : "missing"));
            soll(!Files.exists(dir.resolve("update.conf")) && !Files.exists(dir.resolve("debs")), "installer-update: order removed afterwards");
            try (var st = Files.walk(w)) { st.sorted(java.util.Comparator.reverseOrder()).forEach(x -> x.toFile().delete()); }
        } else {
            http(port, "POST /tuxling/status?token=" + token + "&step=done&percent=100 HTTP/1.0\r\nContent-Length: 2\r\n\r\nok");
            t.join(20_000);
            soll(ergebnis[0], "proxy: done ends the service");
        }
        Files.delete(deb);
        Files.delete(d);
    }
}
