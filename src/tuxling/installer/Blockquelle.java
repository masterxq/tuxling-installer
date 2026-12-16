package tuxling.installer;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Random read access to an image (file, sparse image, part of another image). */
public interface Blockquelle extends Closeable {
    long groesse();

    /** Reads exactly len bytes at pos; reading beyond the end is an error. */
    void lies(long pos, byte[] b, int off, int len) throws IOException;

    default byte[] lies(long pos, int len) throws IOException {
        byte[] b = new byte[len];
        lies(pos, b, 0, len);
        return b;
    }

    @Override
    default void close() throws IOException { }

    static Blockquelle datei(Path p) throws IOException {
        FileChannel ch = FileChannel.open(p, StandardOpenOption.READ);
        long g = ch.size();
        return new Blockquelle() {
            public long groesse() { return g; }

            public void lies(long pos, byte[] b, int off, int len) throws IOException {
                if (pos < 0 || pos + len > g) throw new EOFException(p + ": read outside (" + pos + "+" + len + ")");
                ByteBuffer bb = ByteBuffer.wrap(b, off, len);
                while (bb.hasRemaining()) {
                    int n = ch.read(bb, pos + bb.position() - off);
                    if (n < 0) throw new EOFException(p.toString());
                }
            }

            public void close() throws IOException { ch.close(); }
        };
    }

    static Blockquelle speicher(byte[] d) {
        return new Blockquelle() {
            public long groesse() { return d.length; }

            public void lies(long pos, byte[] b, int off, int len) throws IOException {
                if (pos < 0 || pos + len > d.length) throw new EOFException("read outside");
                System.arraycopy(d, (int) pos, b, off, len);
            }
        };
    }
}
