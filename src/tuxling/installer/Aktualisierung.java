package tuxling.installer;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Update right after an installation. The installer writes an order into the new root file system (oem
 * einstellungen, lines update.<key>=<value>); after the first start the phone (installer-update of the tuxling
 * packages) looks for the installer on its USB network and runs apt through an HTTP proxy that the installer offers
 * there: update, upgrade if chosen, the chosen apps and the own .deb files, which the installer serves itself. The
 * proxy listens only on the address of the PC in the USB network of this phone and answers only that network; the
 * network setup of the PC is not touched. The phone reports its progress; without the installer it keeps the state
 * of the image.
 *
 * Requests besides the proxy (same port, each with token=<order token>): GET /tuxling/hello (answer
 * "tuxling-installer <unix time>", the phone takes the time of the PC from it when its clock is off),
 * POST /tuxling/status?step=<s>&percent=<n> (body: one line), GET /tuxling/debs/<name>.
 */
public final class Aktualisierung {
    public static final int PORT = 48011;
    /** Longest silence of the phone while apt runs. */
    static final long STILLE_MS = 900_000;

    /** An own .deb file as the phone fetches it. */
    public record Deb(Path datei, String name, String sha256, long bytes) { }

    /** A message of the phone. */
    record Status(String schritt, int prozent, String text) { }

    /**
     * USB network of the phone as the PC sees it: MAC of the PC side (null if unknown), the address of the phone
     * and of the PC (null if the phone hands it out from a range), and the network.
     */
    public record Usb(byte[] pcMac, InetAddress telefon, InetAddress pc, int netz, int praefix) {
        boolean imNetz(InetAddress x) {
            if (!(x instanceof Inet4Address)) return false;
            int m = praefix == 0 ? 0 : -1 << (32 - praefix);
            return (ganz(x) & m) == (netz & m);
        }
    }

    private Aktualisierung() { }

    /** Whether a run updates the phone afterwards. */
    public static boolean noetig(Auftrag a) {
        return a.neu() && (a.upgrade || !a.pakete.isEmpty() || a.debs != null);
    }

    public static String neuesToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** The .deb files of the folder (sorted by name), with their checksums. */
    public static List<Deb> debs(Path ordner, Meldung log) throws IOException {
        List<Deb> l = new ArrayList<>();
        if (ordner == null) return l;
        List<Path> d;
        try (Stream<Path> s = Files.list(ordner)) {
            d = s.filter(p -> p.getFileName().toString().endsWith(".deb") && Files.isRegularFile(p)).sorted().toList();
        }
        for (Path p : d) {
            String n = p.getFileName().toString();
            if (!n.matches("[0-9A-Za-z._+~-]+\\.deb")) throw new Ablauf.Abbruch(Ablauf.AUFRUF, n + ": file name not usable for apt");
            l.add(new Deb(p, n, Telefon.sha256(p, log, "Checksum " + n), Files.size(p)));
        }
        return l;
    }

    /** The order lines for oem einstellungen. */
    public static String auftrag(Auftrag a, String serial, List<Deb> debs) {
        StringBuilder b = new StringBuilder();
        b.append("update.port=").append(PORT).append('\n');
        Usb u = usb(a.modell, serial);
        if (u.pc() != null) b.append("update.host=").append(u.pc().getHostAddress()).append('\n');
        b.append("update.token=").append(a.token).append('\n');
        b.append("update.upgrade=").append(a.upgrade ? "yes" : "no").append('\n');
        if (!a.pakete.isEmpty()) b.append("update.apps=").append(String.join(" ", a.pakete)).append('\n');
        if (!a.pakete.isEmpty() && !a.komponenten.isEmpty())
            b.append("update.components=").append(String.join(" ", a.komponenten)).append('\n');
        if (!debs.isEmpty()) {
            List<String> l = new ArrayList<>();
            for (Deb d : debs) l.add(d.name() + ":" + d.sha256());
            b.append("update.debs=").append(String.join(" ", l)).append('\n');
        }
        return b.toString();
    }

    /**
     * lisbon: identity of the USB network from the serial number, the same derivation as /usr/lib/tuxling/usb-netz on
     * the phone (h<n> = byte n of SHA-256 over the serial): PC MAC 06:h0..h4, a /30 in 172.16.0.0/16 with block
     * (h5 h6) & 0x3fff, a block in 172.16.42.0/24 moves to 172.16.43.0/24; phone first address, PC second.
     * enchilada (Mobian): phone 10.66.0.1/24, the PC gets an address of that network.
     */
    public static Usb usb(String modell, String serial) {
        try {
            if (Enchilada.MODELL.equals(modell)) {
                InetAddress t = InetAddress.getByAddress(new byte[] {10, 66, 0, 1});
                return new Usb(null, t, null, ganz(t), 24);
            }
            String s = serial.replaceAll("[^0-9A-Za-z]", "");
            if (s.isEmpty()) s = "unknown";
            byte[] h = Hilfe.sha256().digest(s.getBytes(StandardCharsets.US_ASCII));
            byte[] mac = {6, h[0], h[1], h[2], h[3], h[4]};
            int n = (((h[5] & 0xff) << 8) | (h[6] & 0xff)) & 0x3fff;
            int x = n >> 6;
            if (x == 42) x = 43;
            int y = (n & 63) * 4;
            InetAddress t = InetAddress.getByAddress(new byte[] {(byte) 172, 16, (byte) x, (byte) (y + 1)});
            InetAddress pc = InetAddress.getByAddress(new byte[] {(byte) 172, 16, (byte) x, (byte) (y + 2)});
            return new Usb(mac, t, pc, ganz(t), 30);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static int ganz(InetAddress x) {
        byte[] b = x.getAddress();
        return ((b[0] & 0xff) << 24) | ((b[1] & 0xff) << 16) | ((b[2] & 0xff) << 8) | (b[3] & 0xff);
    }

    /** The address of the PC on the USB network of the phone, null while there is none. */
    static InetAddress pcAdresse(Usb u) throws SocketException {
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!ni.isUp() || ni.isLoopback()) continue;
            if (u.pcMac() != null && !Arrays.equals(u.pcMac(), ni.getHardwareAddress())) continue;
            for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                InetAddress x = ia.getAddress();
                if (!u.imNetz(x) || x.equals(u.telefon())) continue;
                if (u.pc() != null && !u.pc().equals(x)) continue;
                return x;
            }
        }
        return null;
    }

    /**
     * Serves the phone after the restart: waits for the address of the PC on the USB network of the phone, offers the
     * proxy there and reports the progress of the phone until it is done, fails or stays silent. Returns true when
     * the phone reported success. Never throws for a phone that does not come: the phone then keeps the image.
     */
    public static boolean bediene(Auftrag a, String serial, List<Deb> debs, Meldung log) {
        long warten = a.updateWarten * 1000;
        Usb u = usb(a.modell, serial);
        long t0 = System.currentTimeMillis();
        log.info("Update: waiting for the USB network of the phone" + (u.pc() != null ? " (PC address " + u.pc().getHostAddress() + ")" : ""));
        InetAddress adr = null;
        try {
            while ((adr = pcAdresse(u)) == null) {
                if (System.currentTimeMillis() - t0 > warten) {
                    log.warnung("Update: the USB network of the phone did not come up; the phone keeps the state of the image"
                            + " (later updates: apt or Discover)");
                    return false;
                }
                Thread.sleep(2000);
            }
        } catch (SocketException e) {
            log.warnung("Update: network interfaces not readable (" + e.getMessage() + "); the phone keeps the state of the image");
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return diene(adr, u, a.token, debs, PORT, Math.max(0, warten - (System.currentTimeMillis() - t0)), STILLE_MS, log);
    }

    /**
     * The proxy on adr:port for the network of u until the phone reports done or failed (true only for done), does
     * not ask within warten ms, or stays silent for stille ms.
     */
    public static boolean diene(InetAddress adr, Usb u, String token, List<Deb> debs, int port, long warten, long stille, Meldung log) {
        long t0 = System.currentTimeMillis();
        Map<String, Deb> dateien = new LinkedHashMap<>();
        for (Deb d : debs) dateien.put(d.name(), d);
        BlockingQueue<Status> q = new LinkedBlockingQueue<>();
        AtomicLong bytes = new AtomicLong();
        try (ServerSocket ss = new ServerSocket()) {
            ss.bind(new InetSocketAddress(adr, port), 50);
            log.info("Update: proxy on " + adr.getHostAddress() + ":" + port + " (USB network of the phone only)");
            Thread annahme = new Thread(() -> nimmAn(ss, u, token, dateien, q, bytes), "proxy");
            annahme.setDaemon(true);
            annahme.start();
            boolean da = false;
            long zuletzt = System.currentTimeMillis();
            while (true) {
                long rest = da ? stille - (System.currentTimeMillis() - zuletzt) : warten - (System.currentTimeMillis() - t0);
                Status s = rest > 0 ? q.poll(Math.min(rest, 5000), TimeUnit.MILLISECONDS) : null;
                if (s == null) {
                    if (rest > 5000) continue;
                    log.warnung(da ? "Update: no message from the phone for " + stille / 60000 + " min; it continues on its own if it can"
                            : "Update: the phone did not ask for the installer; it keeps the state of the image (later updates: apt or Discover)");
                    return false;
                }
                da = true;
                zuletzt = System.currentTimeMillis();
                switch (s.schritt()) {
                    case "done" -> {
                        log.prozent("Update", 100);
                        log.info("Update: " + s.text() + " (" + Hilfe.groesse(bytes.get()) + " through the proxy)");
                        return true;
                    }
                    case "failed" -> {
                        log.warnung("Update: " + s.text() + "; the phone keeps what it had installed so far (later: apt or Discover)");
                        return false;
                    }
                    default -> {
                        log.prozent("Update " + s.schritt(), s.prozent());
                        if (!s.text().isBlank()) log.info("  " + s.schritt() + " " + s.prozent() + " %: " + s.text());
                    }
                }
            }
        } catch (IOException e) {
            log.warnung("Update: proxy not started (" + e.getMessage() + "); the phone keeps the state of the image");
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // proxy
    // ---------------------------------------------------------------------------------------------------------------

    private static void nimmAn(ServerSocket ss, Usb u, String token, Map<String, Deb> debs, BlockingQueue<Status> q, AtomicLong bytes) {
        while (!ss.isClosed()) {
            Socket c;
            try {
                c = ss.accept();
            } catch (IOException e) {
                return;
            }
            if (!u.imNetz(c.getInetAddress())) {
                try { c.close(); } catch (IOException e) { /* nothing */ }
                continue;
            }
            Thread t = new Thread(() -> {
                try (Socket s = c) {
                    s.setSoTimeout(120_000);
                    anfrage(s, token, debs, q, bytes);
                } catch (IOException | RuntimeException e) {
                    // the phone sees the broken connection and apt tries again
                }
            }, "proxy-connection");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Request line and header lines up to the empty line (ISO-8859-1), null at the end of the stream. */
    static List<String> kopf(InputStream in) throws IOException {
        List<String> l = new ArrayList<>();
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        int gesamt = 0;
        while (true) {
            int b = in.read();
            if (b < 0) return l.isEmpty() && z.size() == 0 ? null : l;
            if (++gesamt > 65536) throw new IOException("header too long");
            if (b == '\n') {
                String s = z.toString(StandardCharsets.ISO_8859_1);
                if (s.endsWith("\r")) s = s.substring(0, s.length() - 1);
                z.reset();
                if (s.isEmpty()) return l;
                l.add(s);
            } else {
                z.write(b);
            }
        }
    }

    static void antwort(OutputStream out, int code, String grund, String typ, byte[] body) throws IOException {
        out.write(("HTTP/1.0 " + code + " " + grund + "\r\nContent-Type: " + typ + "\r\nContent-Length: " + body.length
                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    static Map<String, String> abfrage(String q) {
        Map<String, String> m = new LinkedHashMap<>();
        if (q == null) return m;
        for (String t : q.split("&")) {
            int i = t.indexOf('=');
            if (i > 0) m.put(t.substring(0, i), java.net.URLDecoder.decode(t.substring(i + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    private static void anfrage(Socket s, String token, Map<String, Deb> debs, BlockingQueue<Status> q, AtomicLong bytes) throws IOException {
        InputStream in = new BufferedInputStream(s.getInputStream());
        OutputStream out = s.getOutputStream();
        List<String> k = kopf(in);
        if (k == null || k.isEmpty()) return;
        String[] r = k.get(0).split(" ");
        if (r.length != 3 || !r[2].startsWith("HTTP/")) { antwort(out, 400, "Bad Request", "text/plain", new byte[0]); return; }
        String methode = r[0], ziel = r[1];
        if (methode.equals("CONNECT")) { tunnel(s, in, out, ziel, bytes); return; }
        if (ziel.startsWith("http://")) { weiter(in, out, methode, ziel, k, bytes); return; }
        if (!ziel.startsWith("/tuxling/")) { antwort(out, 403, "Forbidden", "text/plain", new byte[0]); return; }
        int f = ziel.indexOf('?');
        // apt escapes the path (a "+" of a version arrives as %2b)
        String pfad = java.net.URLDecoder.decode((f < 0 ? ziel : ziel.substring(0, f)).replace("+", "%2B"), StandardCharsets.UTF_8);
        Map<String, String> m = abfrage(f < 0 ? null : ziel.substring(f + 1));
        if (!token.equals(m.get("token"))) { antwort(out, 403, "Forbidden", "text/plain", new byte[0]); return; }
        if (methode.equals("GET") && pfad.equals("/tuxling/hello")) {
            antwort(out, 200, "OK", "text/plain", ("tuxling-installer " + System.currentTimeMillis() / 1000 + "\n").getBytes(StandardCharsets.US_ASCII));
        } else if (methode.equals("POST") && pfad.equals("/tuxling/status")) {
            int n = 0;
            for (String z : k) if (z.toLowerCase(Locale.ROOT).startsWith("content-length:")) n = Integer.parseInt(z.substring(15).trim());
            if (n < 0 || n > 4096) { antwort(out, 413, "Payload Too Large", "text/plain", new byte[0]); return; }
            byte[] b = in.readNBytes(n);
            int p;
            try {
                p = Math.max(0, Math.min(100, Integer.parseInt(m.getOrDefault("percent", "0"))));
            } catch (NumberFormatException e) {
                p = 0;
            }
            String schritt = m.getOrDefault("step", "").replaceAll("[^a-z]", "");
            q.add(new Status(schritt, p, new String(b, StandardCharsets.UTF_8).replaceAll("\\p{Cntrl}", " ").trim()));
            antwort(out, 200, "OK", "text/plain", new byte[0]);
        } else if (methode.equals("GET") && pfad.startsWith("/tuxling/debs/") && debs.containsKey(pfad.substring(14))) {
            Deb d = debs.get(pfad.substring(14));
            out.write(("HTTP/1.0 200 OK\r\nContent-Type: application/vnd.debian.binary-package\r\nContent-Length: " + d.bytes()
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            try (InputStream f2 = Files.newInputStream(d.datei())) {
                f2.transferTo(out);
            }
            out.flush();
        } else {
            antwort(out, 404, "Not Found", "text/plain", new byte[0]);
        }
    }

    /** CONNECT host:443: a TCP tunnel (apt speaks TLS through it with the server). */
    private static void tunnel(Socket s, InputStream in, OutputStream out, String ziel, AtomicLong bytes) throws IOException {
        int i = ziel.lastIndexOf(':');
        if (i <= 0 || !ziel.substring(i + 1).equals("443")) { antwort(out, 403, "Forbidden", "text/plain", new byte[0]); return; }
        s.setSoTimeout(0);
        try (Socket z = new Socket()) {
            z.setKeepAlive(true);
            try {
                z.connect(new InetSocketAddress(ziel.substring(0, i), 443), 15_000);
            } catch (IOException e) {
                antwort(out, 502, "Bad Gateway", "text/plain", new byte[0]);
                return;
            }
            out.write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            pumpe(in, out, z, bytes);
        }
    }

    /** GET/HEAD http://host[:80]/path: one request to the server, the answer back, then the connection ends. */
    private static void weiter(InputStream in, OutputStream out, String methode, String ziel, List<String> k, AtomicLong bytes) throws IOException {
        URI u;
        try {
            u = URI.create(ziel);
        } catch (IllegalArgumentException e) {
            antwort(out, 400, "Bad Request", "text/plain", new byte[0]);
            return;
        }
        int port = u.getPort() < 0 ? 80 : u.getPort();
        if (!(methode.equals("GET") || methode.equals("HEAD")) || u.getHost() == null || port != 80) {
            antwort(out, 403, "Forbidden", "text/plain", new byte[0]);
            return;
        }
        StringBuilder b = new StringBuilder(methode).append(' ').append(u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath());
        if (u.getRawQuery() != null) b.append('?').append(u.getRawQuery());
        b.append(" HTTP/1.1\r\n");
        boolean host = false;
        for (String z : k.subList(1, k.size())) {
            String n = z.toLowerCase(Locale.ROOT);
            if (n.startsWith("proxy-") || n.startsWith("connection:") || n.startsWith("keep-alive:")) continue;
            if (n.startsWith("host:")) host = true;
            b.append(z).append("\r\n");
        }
        if (!host) b.append("Host: ").append(u.getHost()).append("\r\n");
        b.append("Connection: close\r\n\r\n");
        try (Socket z = new Socket()) {
            try {
                z.connect(new InetSocketAddress(u.getHost(), port), 15_000);
            } catch (IOException e) {
                antwort(out, 502, "Bad Gateway", "text/plain", new byte[0]);
                return;
            }
            z.setSoTimeout(120_000);
            z.getOutputStream().write(b.toString().getBytes(StandardCharsets.ISO_8859_1));
            z.getOutputStream().flush();
            byte[] p = new byte[65536];
            InputStream zi = z.getInputStream();
            for (int n; (n = zi.read(p)) > 0; ) {
                out.write(p, 0, n);
                bytes.addAndGet(n);
            }
            out.flush();
        }
    }

    /** Both directions until one of them ends. */
    private static void pumpe(InputStream in, OutputStream out, Socket z, AtomicLong bytes) throws IOException {
        InputStream zi = z.getInputStream();
        OutputStream zo = z.getOutputStream();
        Thread hin = new Thread(() -> {
            byte[] p = new byte[65536];
            try {
                for (int n; (n = in.read(p)) > 0; ) { zo.write(p, 0, n); zo.flush(); }
                z.shutdownOutput();
            } catch (IOException e) {
                try { z.close(); } catch (IOException x) { /* nothing */ }
            }
        }, "proxy-forward");
        hin.setDaemon(true);
        hin.start();
        byte[] p = new byte[65536];
        try {
            for (int n; (n = zi.read(p)) > 0; ) {
                out.write(p, 0, n);
                out.flush();
                bytes.addAndGet(n);
            }
        } catch (IOException e) {
            // one side ended
        }
    }
}
