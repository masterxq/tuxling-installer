package tuxling.installer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Writer for POSIX ustar archives (pax header for long paths), regular files only, owner root, fixed time. */
public final class Tar {
    private final ByteArrayOutputStream speicher;
    private final java.io.OutputStream out;
    private final long zeit;

    /** Archive in memory (fertig()). */
    public Tar(long zeit) {
        this.zeit = zeit;
        speicher = new ByteArrayOutputStream();
        out = speicher;
    }

    /** Archive written to a stream (ende()). */
    public Tar(long zeit, java.io.OutputStream ziel) {
        this.zeit = zeit;
        speicher = null;
        out = ziel;
    }

    /** A regular file copied from disk (path of at most 100 bytes). */
    public void datei(String pfad, int modus, java.nio.file.Path quelle) throws IOException {
        if (pfad.startsWith("/") || pfad.contains("..") || pfad.isEmpty() || pfad.getBytes(StandardCharsets.UTF_8).length > 100)
            throw new IOException("invalid path " + pfad);
        long n = java.nio.file.Files.size(quelle);
        kopf(pfad, "", modus, n, '0');
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(quelle)) {
            if (in.transferTo(out) != n) throw new IOException(quelle + " changed while being read");
        }
        int rest = (int) ((512 - n % 512) % 512);
        out.write(new byte[rest], 0, rest);
    }

    /** Ends an archive written to a stream (two zero blocks). */
    public void ende() throws IOException {
        out.write(new byte[1024], 0, 1024);
    }

    public void datei(String pfad, int modus, byte[] daten) throws IOException {
        if (pfad.startsWith("/") || pfad.contains("..") || pfad.isEmpty()) throw new IOException("invalid path " + pfad);
        byte[] p = pfad.getBytes(StandardCharsets.UTF_8);
        String name = pfad, prefix = "";
        if (p.length > 100) {
            int s = -1;
            for (int i = pfad.length() - 1; i > 0; i--) {
                if (pfad.charAt(i) != '/') continue;
                if (pfad.substring(i + 1).getBytes(StandardCharsets.UTF_8).length <= 100
                        && pfad.substring(0, i).getBytes(StandardCharsets.UTF_8).length <= 155) { s = i; break; }
            }
            if (s > 0) {
                prefix = pfad.substring(0, s);
                name = pfad.substring(s + 1);
            } else {
                String rec = " path=" + pfad + "\n";
                int len = rec.getBytes(StandardCharsets.UTF_8).length;
                int n = len + String.valueOf(len).length();
                if (String.valueOf(n).length() != String.valueOf(len).length()) n++;
                byte[] pax = (n + rec).getBytes(StandardCharsets.UTF_8);
                kopf("PaxHeader/" + name.substring(Math.max(0, name.length() - 80)), "", 0644, pax.length, 'x');
                schreibe(pax);
                name = "langer-pfad";
            }
        }
        kopf(name, prefix, modus, daten.length, '0');
        schreibe(daten);
    }

    private void schreibe(byte[] d) throws IOException {
        out.write(d, 0, d.length);
        int rest = (512 - d.length % 512) % 512;
        out.write(new byte[rest], 0, rest);
    }

    private void kopf(String name, String prefix, int modus, long groesse, char typ) throws IOException {
        byte[] h = new byte[512];
        feld(h, 0, 100, name);
        oktal(h, 100, 8, modus);
        oktal(h, 108, 8, 0);
        oktal(h, 116, 8, 0);
        oktal(h, 124, 12, groesse);
        oktal(h, 136, 12, zeit);
        h[156] = (byte) typ;
        feld(h, 257, 6, "ustar");
        h[263] = '0'; h[264] = '0';
        feld(h, 265, 32, "root");
        feld(h, 297, 32, "root");
        feld(h, 345, 155, prefix);
        for (int i = 148; i < 156; i++) h[i] = ' ';
        long s = 0;
        for (byte b : h) s += b & 0xff;
        String c = String.format("%06o", s);
        feld(h, 148, 6, c);
        h[154] = 0; h[155] = ' ';
        out.write(h, 0, 512);
    }

    private static void feld(byte[] h, int o, int n, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(b, 0, h, o, Math.min(n, b.length));
    }

    private static void oktal(byte[] h, int o, int n, long v) {
        String s = Long.toOctalString(v);
        if (s.length() > n - 1) throw new IllegalArgumentException("value too large for a tar field");
        feld(h, o, n - 1, "0".repeat(n - 1 - s.length()) + s);
    }

    /** Ends the archive (two zero blocks) and returns it. */
    public byte[] fertig() {
        speicher.write(new byte[1024], 0, 1024);
        return speicher.toByteArray();
    }

    /** Reads the regular files of a tar archive (ustar, pax and GNU long names): path -> content. */
    public static java.util.Map<String, byte[]> lies(java.io.InputStream in) throws IOException {
        java.util.Map<String, byte[]> m = new java.util.LinkedHashMap<>();
        byte[] h = new byte[512];
        String langerName = null;
        while (true) {
            if (Hilfe.voll(in, h, 0, 512) != 512) throw new java.io.EOFException("tar too short");
            boolean leer = true;
            for (byte b : h) if (b != 0) { leer = false; break; }
            if (leer) return m;
            String name = Hilfe.cstr(h, 0, 100);
            String prefix = Hilfe.cstr(h, 345, 155);
            if (!prefix.isEmpty() && new String(h, 257, 5, StandardCharsets.US_ASCII).equals("ustar")) name = prefix + "/" + name;
            long groesse = Long.parseLong(Hilfe.cstr(h, 124, 12).trim().isEmpty() ? "0" : Hilfe.cstr(h, 124, 12).trim(), 8);
            char typ = (char) h[156];
            byte[] d = in.readNBytes((int) groesse);
            if (d.length != groesse) throw new java.io.EOFException("tar entry too short");
            Hilfe.ueberspringe(in, (512 - groesse % 512) % 512);
            if (typ == 'x') {
                for (String z : new String(d, StandardCharsets.UTF_8).split("\n")) {
                    int sp = z.indexOf(' ');
                    if (sp > 0 && z.startsWith("path=", sp + 1)) langerName = z.substring(sp + 6);
                }
                continue;
            }
            if (typ == 'L') { langerName = Hilfe.cstr(d, 0, d.length); continue; }
            if (langerName != null) { name = langerName; langerName = null; }
            if (typ == '0' || typ == 0) {
                while (name.startsWith("./")) name = name.substring(2);
                m.put(name, d);
            }
        }
    }
}
