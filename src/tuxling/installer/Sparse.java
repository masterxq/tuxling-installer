package tuxling.installer;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Android sparse images (format of AOSP libsparse, sparse_format.h): file header 28 bytes, then chunks with a
 * 12 byte header (type, blocks, total bytes). RAW carries data, FILL a 4 byte pattern, DONT_CARE nothing,
 * CRC32 a checksum that is not checked here.
 */
public final class Sparse {
    public static final int MAGIC = 0xed26ff3a;
    static final int RAW = 0xCAC1, FILL = 0xCAC2, DONT_CARE = 0xCAC3, CRC32 = 0xCAC4;

    private Sparse() { }

    /** File header. */
    public record Kopf(int kopfBytes, int chunkKopfBytes, int blockBytes, long bloecke, long chunks) { }

    /** One RAW or FILL extent: block range in the output and where the data lies in the sparse file. */
    public record Eintrag(long block, long anzahl, boolean fuellung, long dateiPos, int muster, Blockquelle datei) { }

    public static boolean istSparse(byte[] kopf) {
        return kopf.length >= 4 && Hilfe.le(kopf).getInt(0) == MAGIC;
    }

    static Kopf kopf(byte[] h) throws IOException {
        if (!istSparse(h)) throw new IOException("not a sparse image");
        int maj = Hilfe.u16(h, 4);
        if (maj != 1) throw new IOException("sparse version " + maj + " unknown");
        Kopf k = new Kopf(Hilfe.u16(h, 8), Hilfe.u16(h, 10), (int) Hilfe.u32(h, 12), Hilfe.u32(h, 16), Hilfe.u32(h, 20));
        if (k.kopfBytes < 28 || k.chunkKopfBytes < 12 || k.blockBytes % 4 != 0 || k.blockBytes == 0)
            throw new IOException("invalid sparse header");
        return k;
    }

    /** Index of a sparse file with random access (chunk headers only are read). */
    public static List<Eintrag> index(Blockquelle f) throws IOException {
        Kopf k = kopf(f.lies(0, 28));
        List<Eintrag> l = new ArrayList<>();
        long pos = k.kopfBytes, block = 0;
        for (long c = 0; c < k.chunks; c++) {
            byte[] h = f.lies(pos, 12);
            int typ = Hilfe.u16(h, 0);
            long n = Hilfe.u32(h, 4), gesamt = Hilfe.u32(h, 8);
            long daten = pos + k.chunkKopfBytes;
            switch (typ) {
                case RAW:
                    if (gesamt - k.chunkKopfBytes != n * k.blockBytes) throw new IOException("RAW chunk with a wrong length");
                    l.add(new Eintrag(block, n, false, daten, 0, f));
                    break;
                case FILL:
                    l.add(new Eintrag(block, n, true, 0, Hilfe.le(f.lies(daten, 4)).getInt(0), f));
                    break;
                case DONT_CARE:
                case CRC32:
                    break;
                default:
                    throw new IOException("sparse chunk type " + Integer.toHexString(typ) + " unknown");
            }
            if (typ != CRC32) block += n;
            pos += gesamt;
        }
        if (block != k.bloecke) throw new IOException("sparse: block count " + block + " instead of " + k.bloecke);
        return l;
    }

    /** Callback for streaming: called for each RAW/FILL chunk in order. */
    public interface Besucher {
        /** RAW: data has exactly anzahl*blockBytes bytes and must be read completely or skipped. */
        void roh(long block, long anzahl, InputStream daten) throws IOException;

        void fuellung(long block, long anzahl, int muster) throws IOException;
    }

    /** Streams a sparse image. Returns the header. */
    public static Kopf strom(InputStream in, Besucher b) throws IOException {
        byte[] h = new byte[28];
        if (Hilfe.voll(in, h, 0, 28) != 28) throw new EOFException("sparse header too short");
        Kopf k = kopf(h);
        Hilfe.ueberspringe(in, k.kopfBytes - 28);
        long block = 0;
        byte[] ch = new byte[k.chunkKopfBytes];
        for (long c = 0; c < k.chunks; c++) {
            if (Hilfe.voll(in, ch, 0, ch.length) != ch.length) throw new EOFException("sparse chunk too short");
            int typ = Hilfe.u16(ch, 0);
            long n = Hilfe.u32(ch, 4), gesamt = Hilfe.u32(ch, 8), daten = gesamt - k.chunkKopfBytes;
            switch (typ) {
                case RAW: {
                    Begrenzt bg = new Begrenzt(in, daten);
                    b.roh(block, n, bg);
                    Hilfe.ueberspringe(in, bg.rest);
                    break;
                }
                case FILL: {
                    byte[] m = new byte[4];
                    if (Hilfe.voll(in, m, 0, 4) != 4) throw new EOFException();
                    b.fuellung(block, n, Hilfe.le(m).getInt(0));
                    Hilfe.ueberspringe(in, daten - 4);
                    break;
                }
                case DONT_CARE: case CRC32:
                    Hilfe.ueberspringe(in, daten);
                    break;
                default:
                    throw new IOException("sparse chunk type " + Integer.toHexString(typ) + " unknown");
            }
            if (typ != CRC32) block += n;
        }
        return k;
    }

    /** Reads chunk headers from the beginning of a stream until the first chunk with data; returns its block. */
    public static long ersterDatenblock(InputStream in) throws IOException {
        byte[] h = new byte[28];
        if (Hilfe.voll(in, h, 0, 28) != 28) throw new EOFException("sparse header too short");
        Kopf k = kopf(h);
        Hilfe.ueberspringe(in, k.kopfBytes - 28);
        long block = 0;
        byte[] ch = new byte[k.chunkKopfBytes];
        for (long c = 0; c < k.chunks; c++) {
            if (Hilfe.voll(in, ch, 0, ch.length) != ch.length) throw new EOFException();
            int typ = Hilfe.u16(ch, 0);
            if (typ == RAW || typ == FILL) return block;
            Hilfe.ueberspringe(in, Hilfe.u32(ch, 8) - k.chunkKopfBytes);
            if (typ != CRC32) block += Hilfe.u32(ch, 4);
        }
        return block;
    }

    static final class Begrenzt extends InputStream {
        private final InputStream in;
        long rest;

        Begrenzt(InputStream in, long n) { this.in = in; this.rest = n; }

        public int read() throws IOException {
            if (rest <= 0) return -1;
            int c = in.read();
            if (c >= 0) rest--;
            return c;
        }

        public int read(byte[] b, int o, int n) throws IOException {
            if (rest <= 0) return -1;
            int r = in.read(b, o, (int) Math.min(n, rest));
            if (r > 0) rest -= r;
            return r;
        }
    }

    /** Several sparse files (e.g. super.img_sparsechunk.*) as one image with random access. */
    public static Blockquelle bild(List<Blockquelle> teile) throws IOException {
        List<Eintrag> alle = new ArrayList<>();
        Kopf k0 = null;
        for (Blockquelle t : teile) {
            Kopf k = kopf(t.lies(0, 28));
            if (k0 == null) k0 = k;
            else if (k.blockBytes != k0.blockBytes || k.bloecke != k0.bloecke)
                throw new IOException("sparse parts do not fit together");
            alle.addAll(index(t));
        }
        if (k0 == null) throw new IOException("no sparse parts");
        alle.sort(Comparator.comparingLong(Eintrag::block));
        for (int i = 1; i < alle.size(); i++)
            if (alle.get(i).block < alle.get(i - 1).block + alle.get(i - 1).anzahl)
                throw new IOException("sparse parts overlap at block " + alle.get(i).block);
        final int bs = k0.blockBytes;
        final long groesse = k0.bloecke * bs;
        final Eintrag[] e = alle.toArray(new Eintrag[0]);
        return new Blockquelle() {
            public long groesse() { return groesse; }

            public void lies(long pos, byte[] b, int off, int len) throws IOException {
                if (pos < 0 || pos + len > groesse) throw new EOFException("read outside the image");
                while (len > 0) {
                    long blk = pos / bs;
                    int lo = 0, hi = e.length - 1, f = -1;
                    while (lo <= hi) {
                        int m = (lo + hi) >>> 1;
                        if (e[m].block <= blk) { f = m; lo = m + 1; } else hi = m - 1;
                    }
                    long ende;
                    int n;
                    if (f >= 0 && blk < e[f].block + e[f].anzahl) {
                        Eintrag x = e[f];
                        ende = (x.block + x.anzahl) * bs;
                        n = (int) Math.min(len, ende - pos);
                        long rel = pos - x.block * bs;
                        if (x.fuellung) {
                            for (int i = 0; i < n; i++) b[off + i] = (byte) (x.muster >>> (8 * ((rel + i) & 3)));
                        } else {
                            x.datei.lies(x.dateiPos + rel, b, off, n);
                        }
                    } else {
                        ende = (f + 1 < e.length) ? e[f + 1].block * bs : groesse;
                        n = (int) Math.min(len, ende - pos);
                        java.util.Arrays.fill(b, off, off + n, (byte) 0);
                    }
                    pos += n; off += n; len -= n;
                }
            }

            public void close() throws IOException {
                for (Blockquelle t : teile) t.close();
            }
        };
    }
}
