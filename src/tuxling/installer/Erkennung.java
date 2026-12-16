package tuxling.installer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What lies on boot_a and boot_b, recognised by checksums only (nothing is read out or written): in the bootloader
 * through the Motorola command "oem partition sha256 <partition> <offset> <bytes>", in the installer image through
 * "oem pruefsumme". The sha256 of the first 4096 bytes narrows the known images (Abbilder), the sha256 over the
 * length of a candidate confirms it. For Android of a supported version the firmware of that slot is compared with
 * res/flash.json as well (stock data from the phone are possible only then). The fingerprint of the bootloader
 * (Android started last) is only a cross-check.
 */
public final class Erkennung {
    /** sha256 of a range of a partition; null if the phone refuses the range (e.g. longer than the partition). */
    public interface Pruefer {
        String sha256(String partition, long offset, long bytes) throws IOException;
    }

    /** Content of one slot. boot null: unknown; geprueft false: not checked. fwAbweichungen null: not compared. */
    public record SlotInhalt(String slot, boolean geprueft, Abbilder.Bekannt boot, List<String> fwAbweichungen) {
        public String art() { return !geprueft ? "unchecked" : boot == null ? "unknown" : boot.art(); }

        public boolean android() { return boot != null && boot.art().equals(Abbilder.ANDROID); }

        public String text() {
            if (!geprueft) return "not checked";
            if (boot == null) return "unknown boot image (not in the list of known images)";
            return boot.name();
        }
    }

    /** Proposal: target slot (null if there is none), sentences, warnings, whether stock data can come from the phone. */
    public record Empfehlung(String ziel, String androidSlot, String androidFassung, boolean stockVomTelefon,
                             List<String> saetze, List<String> warnungen) {
        /** A proposal that may be taken without an explicit --slot (no unknown content on the target). */
        public boolean eindeutig() { return ziel != null && warnungen.isEmpty(); }

        public String text() { return String.join(" ", saetze); }
    }

    public record Ergebnis(Map<String, SlotInhalt> slots, Empfehlung empfehlung) {
        public SlotInhalt slot(String s) { return slots.get(s); }

        /** Warnings for a target slot chosen by the user (empty for the proposal without warnings). */
        public List<String> warnungenFuer(String ziel) {
            List<String> w = new ArrayList<>();
            if (ziel == null) return w;
            if (empfehlung.ziel() != null && !ziel.equals(empfehlung.ziel()))
                w.add("Slot " + ziel + " is not the proposed target slot (proposed: " + empfehlung.ziel() + ").");
            SlotInhalt z = slots.get(ziel);
            if (z != null && z.geprueft()) {
                if (z.boot() == null)
                    w.add("Slot " + ziel + " holds an unknown boot image (not in the list of known images). It is overwritten and"
                            + " cannot be restored from a stock package.");
                else if (z.android())
                    w.add("Slot " + ziel + " holds " + z.boot().name() + ": this Android is overwritten (its boot image is part of"
                            + " the stock package " + z.boot().fassung() + ").");
            }
            return w;
        }

        public Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> s = new LinkedHashMap<>();
            for (SlotInhalt x : slots.values()) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("content", x.art());
                if (x.boot() != null) {
                    e.put("version", x.boot().fassung());
                    e.put("bytes", x.boot().bytes());
                    e.put("sha256", x.boot().sha256());
                }
                if (x.fwAbweichungen() != null) e.put("firmware_differs", new ArrayList<Object>(x.fwAbweichungen()));
                e.put("text", x.text());
                s.put(x.slot(), e);
            }
            m.put("slots", s);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("target", empfehlung.ziel());
            r.put("android_slot", empfehlung.androidSlot());
            r.put("android_version", empfehlung.androidFassung());
            r.put("stock", empfehlung.stockVomTelefon() ? "phone" : "package");
            r.put("text", empfehlung.text());
            r.put("warnings", new ArrayList<Object>(empfehlung.warnungen()));
            m.put("proposal", r);
            return m;
        }
    }

    private Erkennung() { }

    // ------------------------------------------------------------------------------------------------------------
    // checks in the bootloader

    private static final Pattern BEREICH = Pattern.compile("^(\\S+): offset=0x([0-9a-fA-F]+), size=0x([0-9a-fA-F]+)\\s*$");

    /** The bootloader answers to an earlier command (responses shifted after an interrupted fastboot call). */
    public static final class Versatz extends Ablauf.Abbruch {
        private static final long serialVersionUID = 1L;

        Versatz(String serial) {
            super(Ablauf.TELEFON, "The bootloader answers out of order (an earlier fastboot command was interrupted), its"
                    + " answers cannot be trusted. Restart the bootloader: hold Volume down + Power until it appears again, or"
                    + " fastboot -s " + serial + " reboot-bootloader. Nothing was written.");
        }
    }

    /**
     * sha256 in the Motorola bootloader. The answer names partition, offset and length; an answer to another range
     * means the answers are shifted (Versatz). FAIL: null, after a check that the answers are in order.
     */
    public static Pruefer lk(Fastboot fb) {
        return new Pruefer() {
            public String sha256(String partition, long offset, long bytes) throws IOException {
                List<String> z;
                try {
                    z = fb.pruefe(120, false, "oem", "partition", "sha256", partition, Long.toString(offset), Long.toString(bytes));
                } catch (Fastboot.Abgelehnt e) {
                    synchron(fb);
                    return null;
                }
                return lkAntwort(z, partition, offset, bytes, fb.serial);
            }
        };
    }

    public static String lkAntwort(List<String> zeilen, String partition, long offset, long bytes, String serial) throws IOException {
        int i = 0;
        Matcher m = null;
        for (; i < zeilen.size(); i++) {
            m = BEREICH.matcher(zeilen.get(i).trim());
            if (m.matches()) break;
        }
        if (i == zeilen.size() || !m.group(1).equals(partition) || Long.parseLong(m.group(2), 16) != offset
                || Long.parseLong(m.group(3), 16) != bytes)
            throw new Versatz(serial);
        StringBuilder h = new StringBuilder();
        boolean an = false;
        for (i++; i < zeilen.size() && h.length() < 64; i++) {
            String t = zeilen.get(i).trim();
            if (t.startsWith("sha256sum:")) { an = true; t = t.substring(10).trim(); }
            if (an) h.append(t.replaceAll("\\s", ""));
        }
        String s = h.toString().toLowerCase(java.util.Locale.ROOT);
        if (!s.matches("[0-9a-f]{64}")) throw new Versatz(serial);
        return s;
    }

    /**
     * Checks that the bootloader answers the command just sent: a checksum of a range of boot_a with a length that
     * occurs nowhere else. Returns false if the bootloader does not know the command (no recognition possible).
     */
    public static boolean synchron(Fastboot fb) throws IOException {
        java.util.Random r = new java.util.Random();
        for (int v = 0; ; v++) {
            long n = 512L * (9 + r.nextInt(4000));
            List<String> z;
            try {
                z = fb.pruefe(60, false, "oem", "partition", "sha256", "boot_a", "0", Long.toString(n));
            } catch (Fastboot.Abgelehnt e) {
                // a FAIL may be the late answer of an earlier failed command: ask once more
                if (v == 0) continue;
                return false;
            }
            lkAntwort(z, "boot_a", 0, n, fb.serial);
            return true;
        }
    }

    /** In the installer image: oem pruefsumme; refused ranges give null. */
    public static Pruefer image(Telefon t) {
        return (partition, offset, bytes) -> {
            try {
                return t.pruefsumme(partition, offset, bytes);
            } catch (Fastboot.Abgelehnt e) {
                return null;
            }
        };
    }

    // ------------------------------------------------------------------------------------------------------------
    // recognition

    /**
     * Recognises the given slots. aktiv: active slot (bootloader) or the running slot (installer image, its boot
     * holds the installer image and is not checked: slots then only the other one). eigeneFw: partitions replaced by
     * own images (not compared). fpFassung: Android version of the fingerprint, "" if unknown.
     */
    public static Ergebnis erkenne(Pruefer p, List<Abbilder.Bekannt> liste, List<String> slots, String aktiv, String fpFassung,
                                   Set<String> eigeneFw, Meldung log) throws IOException {
        List<Firmware.Abbild> fw = Firmware.liste();
        Set<String> unterstuetzt = new TreeSet<>();
        for (Firmware.Abbild x : fw) unterstuetzt.addAll(x.sha256().keySet());
        Map<String, SlotInhalt> r = new LinkedHashMap<>();
        int nr = 0, von = slots.size() * 2;
        for (String s : List.of("a", "b")) {
            if (!slots.contains(s)) {
                r.put(s, new SlotInhalt(s, false, null, null));
                continue;
            }
            String part = "boot_" + s;
            log.status("Checking " + part + ": first 4 KiB", ++nr, von);
            String kopf = p.sha256(part, 0, Abbilder.KOPF);
            Abbilder.Bekannt treffer = null;
            if (kopf != null) {
                Map<Long, List<Abbilder.Bekannt>> nachLaenge = new java.util.TreeMap<>();
                for (Abbilder.Bekannt b : liste)
                    if (b.partition().equals("boot") && b.kopf().equals(kopf)) nachLaenge.computeIfAbsent(b.bytes(), k -> new ArrayList<>()).add(b);
                for (var e : nachLaenge.entrySet()) {
                    List<String> namen = new ArrayList<>();
                    for (Abbilder.Bekannt b : e.getValue()) namen.add(b.name());
                    log.status("Checking " + part + ": " + Hilfe.groesse(e.getKey()) + " (" + String.join(", ", namen) + "?)", nr, von);
                    String ganz = e.getKey() == Abbilder.KOPF ? kopf : p.sha256(part, 0, e.getKey());
                    for (Abbilder.Bekannt b : e.getValue()) if (b.sha256().equals(ganz)) treffer = b;
                    if (treffer != null) break;
                }
            }
            nr++;
            List<String> abw = null;
            if (treffer != null && treffer.art().equals(Abbilder.ANDROID) && unterstuetzt.contains(treffer.fassung())) {
                abw = new ArrayList<>();
                int n = 0, m = 0;
                for (Firmware.Abbild x : fw) if (!eigeneFw.contains(x.partition())) m++;
                von += m;
                for (Firmware.Abbild x : fw) {
                    if (eigeneFw.contains(x.partition())) continue;
                    String fp = x.partition() + "_" + s;
                    long bytes = Firmware.bytes(x, treffer.fassung());
                    log.status("Checking the firmware of slot " + s + ": " + fp + " (" + Hilfe.groesse(bytes) + ", " + (++n) + " of " + m + ")", ++nr, von);
                    String ist = p.sha256(fp, 0, bytes);
                    if (!x.sha256().get(treffer.fassung()).equals(ist)) abw.add(fp);
                }
            }
            r.put(s, new SlotInhalt(s, true, treffer, abw));
            log.info("Slot " + s + ": " + r.get(s).text() + (abw == null ? "" : abw.isEmpty()
                    ? ", firmware " + treffer.fassung() : ", firmware differs from " + treffer.fassung() + ": " + String.join(", ", abw)));
        }
        return new Ergebnis(r, empfehle(r, aktiv, fpFassung, unterstuetzt));
    }

    /** The proposal from the contents (see the class comment and docs/usage.md). */
    public static Empfehlung empfehle(Map<String, SlotInhalt> r, String aktiv, String fpFassung, Set<String> unterstuetzt) {
        List<String> saetze = new ArrayList<>(), warn = new ArrayList<>();
        String unterst = String.join(", ", unterstuetzt);
        SlotInhalt behalten = null;
        for (SlotInhalt x : r.values()) {
            if (!x.android()) continue;
            if (behalten == null || rang(x, aktiv, unterstuetzt) > rang(behalten, aktiv, unterstuetzt)) behalten = x;
        }
        String ziel = null;
        boolean telefon = false;
        if (behalten != null) {
            ziel = Ablauf.anderer(behalten.slot());
            String fa = behalten.boot().fassung();
            saetze.add("Android " + fa + " is on slot " + behalten.slot() + " and stays; tuxling goes to slot " + ziel + ".");
            SlotInhalt z = r.get(ziel);
            if (!z.geprueft()) { /* running installer image: its slot is the target */ }
            else if (z.boot() == null)
                warn.add("Slot " + ziel + " holds an unknown boot image (not in the list of known images). It is overwritten and cannot"
                        + " be restored from a stock package.");
            else if (z.android())
                saetze.add("Slot " + ziel + " holds " + z.boot().name() + " as well; it is overwritten (its boot image is part of the"
                        + " stock package " + z.boot().fassung() + ").");
            else saetze.add("Slot " + ziel + " holds " + z.boot().name() + "; it is replaced.");
            if (!unterstuetzt.contains(fa))
                saetze.add("Stock data: the stock package " + unterst + " is needed, because Android on slot " + behalten.slot()
                        + " has the version " + fa + ".");
            else if (behalten.fwAbweichungen() != null && !behalten.fwAbweichungen().isEmpty())
                saetze.add("Stock data: the stock package " + fa + " is needed, because the firmware of slot " + behalten.slot()
                        + " differs from " + fa + " (" + String.join(", ", behalten.fwAbweichungen()) + ").");
            else {
                telefon = true;
                saetze.add("Stock data can come from the phone (Android " + fa + " on slot " + behalten.slot() + ").");
            }
        } else {
            List<String> was = new ArrayList<>();
            for (SlotInhalt x : r.values()) if (x.geprueft()) was.add("slot " + x.slot() + ": " + x.text());
            saetze.add("No Android found" + (was.isEmpty() ? "" : " (" + String.join("; ", was) + ")")
                    + ". The stock package " + unterst + " is needed for the stock data.");
            SlotInhalt t = null;
            for (SlotInhalt x : r.values()) {
                if (!x.geprueft() || x.boot() == null) continue;
                if (t == null || x.slot().equals(aktiv)) t = x;
            }
            if (t != null) {
                ziel = t.slot();
                saetze.add("tuxling goes to slot " + ziel + " (" + t.boot().name() + ").");
                SlotInhalt o = r.get(Ablauf.anderer(ziel));
                if (o.geprueft() && o.boot() == null)
                    saetze.add("Slot " + o.slot() + " holds an unknown boot image and stays untouched.");
            } else if (r.values().stream().noneMatch(SlotInhalt::geprueft)) {
                ziel = aktiv;
            } else {
                warn.add("Both slots hold unknown boot images, possibly Android of a version not in the list. Choose the target"
                        + " slot yourself; its content is lost.");
            }
        }
        if (!fpFassung.isEmpty()) {
            boolean da = false;
            for (SlotInhalt x : r.values()) da |= x.android() && x.boot().fassung().equals(fpFassung);
            if (da) saetze.add("The bootloader names " + fpFassung + " as the Android started last.");
            else if (r.values().stream().anyMatch(SlotInhalt::geprueft))
                saetze.add("The bootloader names Android " + fpFassung + " as started last, but no slot holds its boot image.");
        }
        return new Empfehlung(ziel, behalten == null ? null : behalten.slot(), behalten == null ? null : behalten.boot().fassung(),
                telefon, saetze, warn);
    }

    /** Which Android stays: supported with matching firmware, then supported, then the active slot. */
    private static int rang(SlotInhalt x, String aktiv, Set<String> unterstuetzt) {
        int r = 0;
        if (unterstuetzt.contains(x.boot().fassung())) r += 4;
        if (x.fwAbweichungen() != null && x.fwAbweichungen().isEmpty()) r += 2;
        if (x.slot().equals(aktiv)) r += 1;
        return r;
    }
}
