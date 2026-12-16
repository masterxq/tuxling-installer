package tuxling.installer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Metadata of dynamic partitions in super (format of AOSP liblp, metadata_format.h): geometry at 4096, primary
 * metadata of slot 0 at 4096 + 2 * 4096. Only linear and zero extents.
 */
public final class Lp {
    private Lp() { }

    /** Extent: length and position in super (bytes); position -1 for a zero extent. */
    public record Ausdehnung(long laenge, long superPos) { }

    public record Partition(String name, long attribute, int gruppe, List<Ausdehnung> ausdehnungen) {
        public long groesse() {
            long s = 0;
            for (Ausdehnung a : ausdehnungen) s += a.laenge;
            return s;
        }
    }

    public static Map<String, Partition> lies(Blockquelle sup) throws IOException {
        return lies(sup, 0);
    }

    /** Metadata slot n (liblp: slot a = 0, slot b = 1); primary copies follow each other with metadata_max_size. */
    public static Map<String, Partition> lies(Blockquelle sup, int metaSlot) throws IOException {
        byte[] g = sup.lies(4096, 4096);
        if (Hilfe.u32(g, 0) != 0x616c4467L) throw new IOException("super: no LP geometry");
        int gs = (int) Hilfe.u32(g, 4);
        byte[] gk = Arrays.copyOf(g, gs);
        byte[] soll = Arrays.copyOfRange(g, 8, 40);
        Arrays.fill(gk, 8, 40, (byte) 0);
        if (!Arrays.equals(Hilfe.sha256().digest(gk), soll)) throw new IOException("super: wrong checksum of the LP geometry");
        long maxMeta = Hilfe.u32(g, 40);
        long mo = 4096 + 2 * 4096 + maxMeta * metaSlot;
        byte[] h = sup.lies(mo, 256);
        if (Hilfe.u32(h, 0) != 0x414c5030L) throw new IOException("super: no LP header");
        int hs = (int) Hilfe.u32(h, 8);
        if (hs > 256 || hs < 128) throw new IOException("super: LP header size " + hs);
        byte[] hk = Arrays.copyOf(h, hs);
        byte[] hsoll = Arrays.copyOfRange(h, 12, 44);
        Arrays.fill(hk, 12, 44, (byte) 0);
        if (!Arrays.equals(Hilfe.sha256().digest(hk), hsoll)) throw new IOException("super: wrong checksum of the LP header");
        long ts = Hilfe.u32(h, 44);
        if (ts > maxMeta) throw new IOException("super: LP tables too large");
        byte[] t = sup.lies(mo + hs, (int) ts);
        if (!Arrays.equals(Hilfe.sha256().digest(t), Arrays.copyOfRange(h, 48, 80)))
            throw new IOException("super: wrong checksum of the LP tables");
        long po = Hilfe.u32(h, 80), pn = Hilfe.u32(h, 84), ps = Hilfe.u32(h, 88);
        long eo = Hilfe.u32(h, 92), en = Hilfe.u32(h, 96), es = Hilfe.u32(h, 100);
        Map<String, Partition> m = new LinkedHashMap<>();
        for (int i = 0; i < pn; i++) {
            int a = (int) (po + i * ps);
            String name = Hilfe.cstr(t, a, 36);
            long attr = Hilfe.u32(t, a + 36);
            long fe = Hilfe.u32(t, a + 40), ne = Hilfe.u32(t, a + 44);
            int gi = (int) Hilfe.u32(t, a + 48);
            List<Ausdehnung> l = new ArrayList<>();
            for (long j = fe; j < fe + ne; j++) {
                if (j >= en) throw new IOException("super: extent outside the table");
                int x = (int) (eo + j * es);
                long sek = Hilfe.u64(t, x);
                long typ = Hilfe.u32(t, x + 8);
                long ziel = Hilfe.u64(t, x + 12);
                if (typ == 0) l.add(new Ausdehnung(sek * 512, ziel * 512));
                else if (typ == 1) l.add(new Ausdehnung(sek * 512, -1));
                else throw new IOException("super: extent type " + typ + " unknown");
            }
            m.put(name, new Partition(name, attr, gi, l));
        }
        return m;
    }

    /** A logical partition as its own image. */
    public static Blockquelle partition(Blockquelle sup, Partition p) {
        final List<Ausdehnung> a = p.ausdehnungen;
        final long g = p.groesse();
        return new Blockquelle() {
            public long groesse() { return g; }

            public void lies(long pos, byte[] b, int off, int len) throws IOException {
                if (pos < 0 || pos + len > g) throw new java.io.EOFException(p.name + ": read outside");
                long basis = 0;
                for (Ausdehnung x : a) {
                    if (len == 0) break;
                    if (pos < basis + x.laenge) {
                        int n = (int) Math.min(len, basis + x.laenge - pos);
                        if (x.superPos < 0) Arrays.fill(b, off, off + n, (byte) 0);
                        else sup.lies(x.superPos + pos - basis, b, off, n);
                        pos += n; off += n; len -= n;
                    }
                    basis += x.laenge;
                }
            }
        };
    }
}
