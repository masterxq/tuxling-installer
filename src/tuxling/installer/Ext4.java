package tuxling.installer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Read-only ext4 (ext2/3 compatible): superblock, group descriptors (32 or 64 byte), inodes, extent trees and
 * classic block maps, linear and hashed directories (read linearly), fast and slow symlinks. No journal replay,
 * no inline data.
 */
public final class Ext4 {
    public static final int S_IFMT = 0xF000, S_IFDIR = 0x4000, S_IFREG = 0x8000, S_IFLNK = 0xA000;
    private static final int INCOMPAT_FILETYPE = 0x2, INCOMPAT_RECOVER = 0x4, INCOMPAT_EXTENTS = 0x40,
            INCOMPAT_64BIT = 0x80, INCOMPAT_INLINE = 0x8000;
    private static final long EXTENTS_FL = 0x80000, INLINE_FL = 0x10000000;

    private final Blockquelle q;
    final int blockBytes;
    private final long inodesProGruppe, inodeBytes, ersterDatenblock;
    private final int descBytes;
    private final boolean dateityp;
    private final long gruppen;
    private final long[] inodeTabelle;

    public record Inode(long nr, int modus, long groesse, long flags, int uid, int gid, long mtime, long bloecke,
                        byte[] iblock) {
        public boolean istVerzeichnis() { return (modus & S_IFMT) == S_IFDIR; }
        public boolean istDatei() { return (modus & S_IFMT) == S_IFREG; }
        public boolean istLink() { return (modus & S_IFMT) == S_IFLNK; }
    }

    public record DirEintrag(String name, long inode, int typ) { }

    public Ext4(Blockquelle q) throws IOException {
        this.q = q;
        byte[] s = q.lies(1024, 1024);
        if (Hilfe.u16(s, 56) != 0xEF53) throw new IOException("not an ext2/3/4 file system (magic missing)");
        blockBytes = 1024 << Hilfe.u32(s, 24);
        long bloecke = Hilfe.u32(s, 4);
        long incompat = Hilfe.u32(s, 96);
        if ((incompat & INCOMPAT_64BIT) != 0) bloecke |= Hilfe.u32(s, 0x150) << 32;
        if ((incompat & INCOMPAT_INLINE) != 0) throw new IOException("ext4 with inline_data is not supported");
        if ((incompat & INCOMPAT_RECOVER) != 0) throw new IOException("ext4 needs journal recovery");
        // readable here: filetype, extents, 64bit, mmp, flex_bg, csum_seed, largedir (meta_bg, dirdata, encrypt not)
        long unbekannt = incompat & ~(0x2L | 0x40 | 0x80 | 0x100 | 0x200 | 0x2000 | 0x4000);
        if (unbekannt != 0) throw new IOException("ext4: unknown incompat features 0x" + Long.toHexString(unbekannt));
        long bpg = Hilfe.u32(s, 32);
        inodesProGruppe = Hilfe.u32(s, 40);
        inodeBytes = Hilfe.u32(s, 76) == 0 ? 128 : Hilfe.u16(s, 88);
        ersterDatenblock = Hilfe.u32(s, 20);
        dateityp = (incompat & INCOMPAT_FILETYPE) != 0;
        descBytes = (incompat & INCOMPAT_64BIT) != 0 ? Math.max(32, Hilfe.u16(s, 254)) : 32;
        gruppen = (bloecke - ersterDatenblock + bpg - 1) / bpg;
        if (gruppen <= 0 || gruppen > 1 << 24) throw new IOException("ext4: group count " + gruppen + " implausible");
        byte[] d = q.lies((ersterDatenblock + 1) * blockBytes, (int) (gruppen * descBytes));
        inodeTabelle = new long[(int) gruppen];
        for (int g = 0; g < gruppen; g++) {
            long t = Hilfe.u32(d, g * descBytes + 8);
            if (descBytes >= 64) t |= Hilfe.u32(d, g * descBytes + 0x28) << 32;
            inodeTabelle[g] = t;
        }
    }

    public Inode inode(long nr) throws IOException {
        if (nr < 1 || nr > gruppen * inodesProGruppe) throw new IOException("inode " + nr + " out of range");
        long g = (nr - 1) / inodesProGruppe, i = (nr - 1) % inodesProGruppe;
        byte[] b = q.lies(inodeTabelle[(int) g] * blockBytes + i * inodeBytes, 128);
        int modus = Hilfe.u16(b, 0);
        long groesse = Hilfe.u32(b, 4) | (Hilfe.u32(b, 108) << 32);
        int uid = Hilfe.u16(b, 2) | (Hilfe.u16(b, 120) << 16);
        int gid = Hilfe.u16(b, 24) | (Hilfe.u16(b, 122) << 16);
        byte[] ib = java.util.Arrays.copyOfRange(b, 40, 100);
        return new Inode(nr, modus, groesse, Hilfe.u32(b, 32), uid, gid, Hilfe.u32(b, 16), Hilfe.u32(b, 28), ib);
    }

    public Inode wurzel() throws IOException { return inode(2); }

    /** Logical block -> physical block list as (logical, physical, count) for the whole file; 0 = hole. */
    private List<long[]> abbildung(Inode in) throws IOException {
        List<long[]> l = new ArrayList<>();
        if ((in.flags & INLINE_FL) != 0) throw new IOException("inode " + in.nr + ": inline_data not supported");
        if ((in.flags & EXTENTS_FL) != 0) {
            extents(in.iblock, l, 0);
        } else {
            long[] ib = new long[15];
            for (int i = 0; i < 15; i++) ib[i] = Hilfe.u32(in.iblock, i * 4);
            long anz = (in.groesse + blockBytes - 1) / blockBytes;
            long log = 0;
            for (int i = 0; i < 12 && log < anz; i++, log++) if (ib[i] != 0) l.add(new long[] {log, ib[i], 1});
            long[] pos = {log};
            for (int stufe = 1; stufe <= 3 && pos[0] < anz; stufe++) indirekt(ib[11 + stufe], stufe, l, pos, anz);
        }
        return l;
    }

    private void indirekt(long blk, int stufe, List<long[]> l, long[] pos, long anz) throws IOException {
        long proBlock = blockBytes / 4, umfang = 1;
        for (int i = 1; i < stufe; i++) umfang *= proBlock;
        if (blk == 0) { pos[0] += umfang * proBlock; return; }
        byte[] b = q.lies(blk * blockBytes, blockBytes);
        for (int i = 0; i < proBlock && pos[0] < anz; i++) {
            long p = Hilfe.u32(b, i * 4);
            if (stufe == 1) {
                if (p != 0) l.add(new long[] {pos[0], p, 1});
                pos[0]++;
            } else {
                indirekt(p, stufe - 1, l, pos, anz);
            }
        }
    }

    private void extents(byte[] knoten, List<long[]> l, int tiefe) throws IOException {
        if (Hilfe.u16(knoten, 0) != 0xF30A) throw new IOException("ext4: extent header missing");
        int n = Hilfe.u16(knoten, 2), d = Hilfe.u16(knoten, 6);
        if (tiefe > 8) throw new IOException("ext4: extent tree too deep");
        for (int i = 0; i < n; i++) {
            int o = 12 + i * 12;
            if (d == 0) {
                long log = Hilfe.u32(knoten, o);
                int len = Hilfe.u16(knoten, o + 4);
                boolean uninit = len > 32768;
                if (uninit) len -= 32768;
                long phys = (((long) Hilfe.u16(knoten, o + 6)) << 32) | Hilfe.u32(knoten, o + 8);
                l.add(new long[] {log, uninit ? 0 : phys, len});
            } else {
                long blk = (((long) Hilfe.u16(knoten, o + 8)) << 32) | Hilfe.u32(knoten, o + 4);
                extents(q.lies(blk * blockBytes, blockBytes), l, tiefe + 1);
            }
        }
    }

    /** Writes the content of a file (or directory/symlink data) to out. */
    public void lies(Inode in, OutputStream out) throws IOException {
        long rest = in.groesse;
        long log = 0;
        byte[] puffer = new byte[blockBytes * 64];
        byte[] null0 = new byte[blockBytes];
        List<long[]> abb = abbildung(in);
        abb.sort((a, b) -> Long.compare(a[0], b[0]));
        for (long[] e : abb) {
            if (rest <= 0) break;
            while (log < e[0] && rest > 0) {             // hole
                int n = (int) Math.min(blockBytes, rest);
                out.write(null0, 0, n);
                rest -= n; log++;
            }
            long blk = 0;
            while (blk < e[2] && rest > 0) {
                int anzahl = (int) Math.min(64, e[2] - blk);
                int n = (int) Math.min((long) anzahl * blockBytes, rest);
                if (e[1] == 0) java.util.Arrays.fill(puffer, 0, n, (byte) 0);
                else q.lies((e[1] + blk) * blockBytes, puffer, 0, n);
                out.write(puffer, 0, n);
                rest -= n; blk += anzahl; log += anzahl;
            }
        }
        while (rest > 0) {
            int n = (int) Math.min(blockBytes, rest);
            out.write(null0, 0, n);
            rest -= n;
        }
    }

    public byte[] lies(Inode in) throws IOException {
        if (in.groesse > Integer.MAX_VALUE - 16) throw new IOException("file too large for the memory");
        ByteArrayOutputStream b = new ByteArrayOutputStream((int) in.groesse);
        lies(in, b);
        return b.toByteArray();
    }

    public String link(Inode in) throws IOException {
        if (!in.istLink()) throw new IOException("inode " + in.nr + " is not a symlink");
        if (in.groesse < 60 && (in.flags & EXTENTS_FL) == 0 && in.bloecke == 0)
            return new String(in.iblock, 0, (int) in.groesse, StandardCharsets.UTF_8);
        return new String(lies(in), StandardCharsets.UTF_8);
    }

    public List<DirEintrag> liste(Inode dir) throws IOException {
        if (!dir.istVerzeichnis()) throw new IOException("inode " + dir.nr + " is not a folder");
        byte[] d = lies(dir);
        List<DirEintrag> l = new ArrayList<>();
        for (int blk = 0; blk < d.length; blk += blockBytes) {
            int o = blk;
            while (o + 8 <= blk + blockBytes && o + 8 <= d.length) {
                long ino = Hilfe.u32(d, o);
                int rl = Hilfe.u16(d, o + 4);
                int nl = dateityp ? d[o + 6] & 0xff : Hilfe.u16(d, o + 6);
                int typ = dateityp ? d[o + 7] & 0xff : 0;
                if (rl < 8 || o + rl > blk + blockBytes) break;
                if (ino != 0 && nl > 0 && o + 8 + nl <= d.length) {
                    String name = new String(d, o + 8, nl, StandardCharsets.UTF_8);
                    if (!name.equals(".") && !name.equals("..")) l.add(new DirEintrag(name, ino, typ));
                }
                o += rl;
            }
        }
        return l;
    }

    /** Resolves an absolute path without following symlinks in the last component; null if missing. */
    public Inode suche(String pfad) throws IOException {
        List<String> teile = normal(List.of(pfad.split("/")));
        int links = 0;
        neu:
        while (true) {
            Inode cur = wurzel();
            for (int i = 0; i < teile.size(); i++) {
                if (!cur.istVerzeichnis()) return null;
                DirEintrag f = null;
                for (DirEintrag e : liste(cur)) if (e.name.equals(teile.get(i))) { f = e; break; }
                if (f == null) return null;
                Inode n = inode(f.inode);
                if (n.istLink() && i < teile.size() - 1) {
                    if (++links > 16) throw new IOException(pfad + ": too many symlinks");
                    String ziel = link(n);
                    if (ziel.startsWith("/")) return null;      // absolute links leave this partition
                    List<String> l = new ArrayList<>(teile.subList(0, i));
                    l.addAll(List.of(ziel.split("/")));
                    l.addAll(teile.subList(i + 1, teile.size()));
                    teile = normal(l);
                    continue neu;
                }
                cur = n;
            }
            return cur;
        }
    }

    private static List<String> normal(List<String> l) {
        List<String> r = new ArrayList<>();
        for (String t : l) {
            if (t.isEmpty() || t.equals(".")) continue;
            if (t.equals("..")) { if (!r.isEmpty()) r.remove(r.size() - 1); continue; }
            r.add(t);
        }
        return r;
    }
}
