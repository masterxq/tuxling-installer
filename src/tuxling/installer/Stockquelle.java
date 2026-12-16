package tuxling.installer;

import java.io.Closeable;
import java.io.IOException;
import java.util.Collection;
import java.util.Map;

/**
 * Where the stock data comes from: the stock package (Paket) or the Android slot of the phone (TelefonQuelle).
 * Names are those of the component descriptions: logical partitions with the suffix _a of the package (vendor_a,
 * system_a), images by file name (boot.img, vbmeta.img).
 */
public interface Stockquelle extends Closeable {
    /** Version the source names itself (flashfile.xml), empty if unknown; the checksums decide. */
    String fassung();

    String beschreibung();

    /** Prefetch of logical partitions (one pass over a zip). */
    Map<String, Blockquelle> logisch(Collection<String> namen) throws IOException;

    Ext4 ext4(String partition) throws IOException;

    Map<String, BootImage.CpioEintrag> ramdisk(String abbild) throws IOException;

    /** A whole image file. */
    byte[] lies(String abbild) throws IOException;
}
