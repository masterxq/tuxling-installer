package tuxling.installer;

import java.io.EOFException;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stock data from the Android slot of the phone, read through the installer image (only whole files; the checksums
 * of the component descriptions decide whether the version fits). Logical partitions come from super with the
 * metadata slot of the Android slot, boot.img from boot_<android>, vbmeta images from vbmeta*_<android> (length
 * from the AVB header, rounded up to 4 KiB like the image files of the package).
 */
public final class TelefonQuelle implements Stockquelle {
    private final Telefon t;
    private final String slot;
    private final Meldung log;
    private Blockquelle sup;
    private Map<String, Lp.Partition> lp;
    private final Map<String, Ext4> ext4 = new HashMap<>();
    private final Map<String, Map<String, BootImage.CpioEintrag>> ramdisks = new HashMap<>();
    private long gelesen;

    /** slot: the Android slot (a or b). */
    public TelefonQuelle(Telefon t, String slot, Meldung log) {
        this.t = t;
        this.slot = slot;
        this.log = log;
    }

    @Override
    public String fassung() { return ""; }

    @Override
    public String beschreibung() { return "phone, Android on slot " + slot; }

    /** Name on the phone: vendor_a -> vendor_<slot>, vbmeta.img -> vbmeta_<slot>. */
    String name(String n) {
        if (n.endsWith(".img")) n = n.substring(0, n.length() - 4);
        if (n.matches(".*_[ab]")) n = n.substring(0, n.length() - 2);
        return n + "_" + slot;
    }

    /** Partition of the phone with a cache of 1 MiB windows. */
    Blockquelle partition(String p) throws IOException {
        final long g = t.groesse(p);
        final int fenster = 1 << 20;
        final Map<Long, byte[]> cache = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, byte[]> e) { return size() > 96; }
        };
        return new Blockquelle() {
            public long groesse() { return g; }

            public void lies(long pos, byte[] b, int off, int len) throws IOException {
                if (pos < 0 || pos + len > g) throw new EOFException(p + ": read outside (" + pos + "+" + len + ")");
                while (len > 0) {
                    long w = pos / fenster;
                    byte[] d = cache.get(w);
                    if (d == null) {
                        int n = (int) Math.min(fenster, g - w * fenster);
                        d = t.lies(p, w * fenster, n);
                        cache.put(w, d);
                        gelesen += n;
                        log.fortschritt("read from the phone", gelesen, -1);
                    }
                    int i = (int) (pos - w * fenster), n = Math.min(len, d.length - i);
                    System.arraycopy(d, i, b, off, n);
                    pos += n; off += n; len -= n;
                }
            }
        };
    }

    private synchronized Map<String, Lp.Partition> lp() throws IOException {
        if (lp == null) {
            sup = partition("super");
            lp = Lp.lies(sup, slot.equals("a") ? 0 : 1);
        }
        return lp;
    }

    @Override
    public synchronized Map<String, Blockquelle> logisch(Collection<String> namen) throws IOException {
        Map<String, Blockquelle> r = new LinkedHashMap<>();
        for (String n : namen) {
            Lp.Partition p = lp().get(name(n));
            if (p == null || p.ausdehnungen().isEmpty()) throw new IOException("super: " + name(n) + " empty or missing");
            r.put(n, Lp.partition(sup, p));
        }
        return r;
    }

    @Override
    public synchronized Ext4 ext4(String partition) throws IOException {
        Ext4 e = ext4.get(partition);
        if (e == null) {
            Blockquelle q = logisch(java.util.List.of(partition)).get(partition);
            if (Hilfe.u16(q.lies(1024 + 56, 2), 0) != 0xEF53) throw new IOException(name(partition) + ": not ext4");
            e = new Ext4(q);
            ext4.put(partition, e);
        }
        return e;
    }

    @Override
    public synchronized Map<String, BootImage.CpioEintrag> ramdisk(String abbild) throws IOException {
        Map<String, BootImage.CpioEintrag> m = ramdisks.get(abbild);
        if (m == null) {
            String p = name(abbild);
            byte[] kopf = t.lies(p, 0, 4096);
            BootImage k = new BootImage(kopf);
            long n = k.laenge();
            if (n > t.groesse(p)) throw new IOException(p + ": boot image longer than the partition");
            m = new BootImage(lies(p, n)).ramdiskDateien();
            ramdisks.put(abbild, m);
        }
        return m;
    }

    private byte[] lies(String p, long n) throws IOException {
        byte[] r = new byte[(int) n];
        int chunk = (int) Math.min(t.maxDownload(), 32L << 20);
        for (long pos = 0; pos < n; pos += chunk) {
            int l = (int) Math.min(chunk, n - pos);
            System.arraycopy(t.lies(p, pos, l), 0, r, (int) pos, l);
        }
        return r;
    }

    @Override
    public byte[] lies(String abbild) throws IOException {
        String p = name(abbild);
        byte[] k = t.lies(p, 0, 4096);
        if (k[0] != 'A' || k[1] != 'V' || k[2] != 'B' || k[3] != '0') throw new IOException(p + ": not an AVB image");
        long n = 256 + java.nio.ByteBuffer.wrap(k, 12, 8).getLong() + java.nio.ByteBuffer.wrap(k, 20, 8).getLong();
        n = (n + 4095) / 4096 * 4096;
        return n <= 4096 ? java.util.Arrays.copyOf(k, (int) n) : lies(p, n);
    }

    @Override
    public void close() { }
}
