package tuxling.installer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Small shared helpers: checksums, little-endian access, sizes. */
public final class Hilfe {
    private Hilfe() { }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hex(byte[] b) { return HexFormat.of().formatHex(b); }

    public static String sha256(byte[] d) { return hex(sha256().digest(d)); }

    public static String sha256(InputStream in) throws IOException {
        MessageDigest md = sha256();
        byte[] b = new byte[1 << 16];
        for (int n; (n = in.read(b)) > 0; ) md.update(b, 0, n);
        return hex(md.digest());
    }

    public static ByteBuffer le(byte[] b) { return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); }

    public static long u32(byte[] b, int o) { return le(b).getInt(o) & 0xffffffffL; }

    public static int u16(byte[] b, int o) { return le(b).getShort(o) & 0xffff; }

    public static long u64(byte[] b, int o) { return le(b).getLong(o); }

    public static String cstr(byte[] b, int o, int max) {
        int e = o;
        while (e < o + max && b[e] != 0) e++;
        return new String(b, o, e - o, java.nio.charset.StandardCharsets.US_ASCII);
    }

    public static String groesse(long n) {
        if (n < 10 * 1024) return n + " B";
        if (n < 10L * 1024 * 1024) return String.format("%.1f KiB", n / 1024.0);
        if (n < 10L * 1024 * 1024 * 1024) return String.format("%.1f MiB", n / 1048576.0);
        return String.format("%.2f GiB", n / 1073741824.0);
    }

    /** Reads exactly n bytes (or fewer at end of stream). */
    public static int voll(InputStream in, byte[] b, int off, int n) throws IOException {
        int g = 0;
        while (g < n) {
            int r = in.read(b, off + g, n - g);
            if (r < 0) break;
            g += r;
        }
        return g;
    }

    public static void ueberspringe(InputStream in, long n) throws IOException {
        byte[] b = new byte[1 << 16];
        while (n > 0) {
            int r = in.read(b, 0, (int) Math.min(b.length, n));
            if (r < 0) throw new java.io.EOFException("stream too short");
            n -= r;
        }
    }

    /** Number in decimal or with 0x in hex (fastboot variables). */
    public static long zahl(String s) {
        s = s.trim();
        if (s.startsWith("0x") || s.startsWith("0X")) return Long.parseUnsignedLong(s.substring(2), 16);
        return Long.parseLong(s);
    }
}
