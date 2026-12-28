package tuxling.installer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Android boot image, header version 0 to 2 (AOSP bootimg.h): cmdline field and ramdisk (gzip cpio newc). */
public final class BootImage {
    static final int CMDLINE_POS = 64, CMDLINE_LEN = 512;
    private final byte[] d;
    public final int version, seite;
    public final long kernelBytes, ramdiskBytes;

    public BootImage(byte[] d) throws IOException {
        this.d = d;
        if (d.length < 1660 || !new String(d, 0, 8, StandardCharsets.US_ASCII).equals("ANDROID!"))
            throw new IOException("not an Android boot image (ANDROID! missing)");
        kernelBytes = Hilfe.u32(d, 8);
        ramdiskBytes = Hilfe.u32(d, 16);
        seite = (int) Hilfe.u32(d, 36);
        version = (int) Hilfe.u32(d, 40);
        if (version > 2) throw new IOException("boot image header v" + version + " not supported (only 0 to 2)");
        if (seite < 2048 || (seite & (seite - 1)) != 0) throw new IOException("page size " + seite + " implausible");
    }

    public String cmdline() { return Hilfe.cstr(d, CMDLINE_POS, CMDLINE_LEN); }

    /** Android version and patch level (YYYY-MM) of the header, "" if not set. */
    public String release() {
        long v = Hilfe.u32(d, 44) >> 11;
        return v == 0 ? "" : (v >> 14) + ((v >> 7 & 127) == 0 && (v & 127) == 0 ? "" : "." + (v >> 7 & 127) + "." + (v & 127));
    }

    public String patch() {
        long p = Hilfe.u32(d, 44) & 0x7ff;
        return p == 0 ? "" : String.format("%d-%02d", 2000 + (p >> 4), p & 15);
    }

    private static final int KENNUNG = 576;

    /** Lengths of the parts behind the header: kernel, ramdisk, second, from v1 recovery dtbo, from v2 device tree. */
    private long[] teile() {
        long[] t = new long[3 + version];
        t[0] = kernelBytes;
        t[1] = ramdiskBytes;
        t[2] = Hilfe.u32(d, 24);
        if (version > 0) t[3] = Hilfe.u32(d, 1632);
        if (version > 1) t[4] = Hilfe.u32(d, 1648);
        return t;
    }

    /** Bytes of the whole image (all parts with padding). */
    public long inhaltBytes() {
        long n = seite;
        for (long t : teile()) n += seiten(t);
        return n;
    }

    /** Whether the checksum in the header (mkbootimg: SHA-1 over the parts and their lengths) matches the image. */
    public boolean kennung(byte[] ganz) {
        java.security.MessageDigest md;
        try {
            md = java.security.MessageDigest.getInstance("SHA-1");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long o = seite;
        for (long t : teile()) {
            if (o + t > ganz.length) return false;
            md.update(ganz, (int) o, (int) t);
            for (int i = 0; i < 4; i++) md.update((byte) (t >> 8 * i));
            o += seiten(t);
        }
        return Arrays.equals(md.digest(), Arrays.copyOfRange(d, KENNUNG, KENNUNG + 20));
    }

    private long seiten(long n) { return (n + seite - 1) / seite * seite; }

    /** Bytes from the start up to the end of the ramdisk (enough for ramdiskDateien()). */
    public long laenge() { return seite + seiten(kernelBytes) + seiten(ramdiskBytes); }

    public byte[] ramdisk() throws IOException {
        long pos = seite + seiten(kernelBytes);
        if (pos + ramdiskBytes > d.length) throw new IOException("ramdisk outside the image");
        return Arrays.copyOfRange(d, (int) pos, (int) (pos + ramdiskBytes));
    }

    /** Regular files and symlinks of the ramdisk: path (without leading /) -> content or link target. */
    public record CpioEintrag(int modus, byte[] daten) {
        public boolean istLink() { return (modus & 0xF000) == 0xA000; }
        public boolean istDatei() { return (modus & 0xF000) == 0x8000; }
    }

    public Map<String, CpioEintrag> ramdiskDateien() throws IOException {
        byte[] r = ramdisk();
        InputStream in;
        if (r.length > 2 && (r[0] & 0xff) == 0x1f && (r[1] & 0xff) == 0x8b) in = new GZIPInputStream(new ByteArrayInputStream(r));
        else throw new IOException("ramdisk compression unknown (gzip only)");
        return cpio(in.readAllBytes());
    }

    static Map<String, CpioEintrag> cpio(byte[] c) throws IOException {
        Map<String, CpioEintrag> m = new LinkedHashMap<>();
        int o = 0;
        while (true) {
            if (o + 110 > c.length) throw new IOException("cpio: unexpected end");
            String magic = new String(c, o, 6, StandardCharsets.US_ASCII);
            if (!magic.equals("070701") && !magic.equals("070702")) throw new IOException("cpio: not the newc format");
            long[] f = new long[13];
            for (int i = 0; i < 13; i++) f[i] = Long.parseLong(new String(c, o + 6 + 8 * i, 8, StandardCharsets.US_ASCII), 16);
            int modus = (int) f[1], groesse = (int) f[6], nlen = (int) f[11];
            String name = new String(c, o + 110, nlen - 1, StandardCharsets.UTF_8);
            o = (o + 110 + nlen + 3) & ~3;
            if (o + groesse > c.length) throw new IOException("cpio: file outside");
            byte[] daten = Arrays.copyOfRange(c, o, o + groesse);
            o = (o + groesse + 3) & ~3;
            if (name.equals("TRAILER!!!")) return m;
            while (name.startsWith("./") || name.startsWith("/")) name = name.substring(name.indexOf('/') + 1);
            int typ = modus & 0xF000;
            if (typ == 0x8000 || typ == 0xA000) m.put(name, new CpioEintrag(modus, daten));
        }
    }
}
