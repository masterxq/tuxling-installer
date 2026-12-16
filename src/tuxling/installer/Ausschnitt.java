package tuxling.installer;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/** A range of a file: a whole file, or an entry stored uncompressed in a tuxling package. */
public record Ausschnitt(Path datei, long start, long bytes, String name) {
    public static Ausschnitt ganz(Path p) throws IOException {
        return new Ausschnitt(p, 0, Files.size(p), p.getFileName().toString());
    }

    /** sha256 of the range with progress. */
    public String sha256(Meldung log, String titel) throws IOException {
        MessageDigest md = Hilfe.sha256();
        ByteBuffer b = ByteBuffer.allocate(1 << 20);
        try (FileChannel ch = FileChannel.open(datei)) {
            long pos = 0;
            while (pos < bytes) {
                b.clear();
                b.limit((int) Math.min(b.capacity(), bytes - pos));
                int r = ch.read(b, start + pos);
                if (r < 0) throw new IOException(datei + " ends early");
                md.update(b.array(), 0, r);
                pos += r;
                log.fortschritt(titel, pos, bytes);
            }
        }
        return Hilfe.hex(md.digest());
    }

    /** Copies the range into a file. */
    public void kopiere(Path ziel) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(1 << 20);
        try (FileChannel ch = FileChannel.open(datei); OutputStream out = Files.newOutputStream(ziel)) {
            long pos = 0;
            while (pos < bytes) {
                b.clear();
                b.limit((int) Math.min(b.capacity(), bytes - pos));
                int r = ch.read(b, start + pos);
                if (r < 0) throw new IOException(datei + " ends early");
                out.write(b.array(), 0, r);
                pos += r;
            }
        }
    }

    /** The first bytes of the range. */
    public byte[] anfang(int n) throws IOException {
        ByteBuffer b = ByteBuffer.allocate((int) Math.min(n, bytes));
        try (FileChannel ch = FileChannel.open(datei)) {
            while (b.hasRemaining()) if (ch.read(b, start + b.position()) < 0) break;
        }
        return java.util.Arrays.copyOf(b.array(), b.position());
    }
}
