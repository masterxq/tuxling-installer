package tuxling.installer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * State of the phone during a run, kept across retries: which steps have written what. After a stop it gives the
 * report in plain words (what is written, what is not, what stayed untouched) and the recommendation; the GUI offers
 * Retry, Back to Android and Back to the bootloader, the command line the same as commands.
 */
public final class Lage {
    /** Step title -> state (running, ok, warning). */
    private final Map<String, String> schritte = new LinkedHashMap<>();
    public String slot, android, androidFassung;
    /** Where the phone is after the stop, as far as known: bootloader, installer image, tuxling. */
    public String modus = "bootloader";
    /** OnePlus 6: the installer image runs from memory, boot_<s> is written only at the end. */
    public boolean ausRam;
    /** OnePlus 6: the partition table is new, but userdata still holds the cut file system of the old size. */
    public boolean userdataAlt;
    /** OnePlus 6: slot that was active in the bootloader before the first change, null if not seen. */
    public String vorher;
    /** OnePlus 6: content of both slots, read before the first write; null if not read. */
    Map<String, SlotLeser.Inhalt> slots;
    /** OnePlus 6: slots the bootloader reported as not bootable when it started the installer image and that were not made active since. */
    final Set<String> unstartbar = new HashSet<>();

    public synchronized void schritt(String titel, String zustand) { schritte.put(titel, zustand); }

    public synchronized boolean fertig(String titel) { return "ok".equals(schritte.get(titel)) || "warning".equals(schritte.get(titel)); }

    synchronized boolean begonnen(String titel) { return schritte.containsKey(titel); }

    /** What a step writes (null: writes nothing). */
    static String schreibt(String titel, String s, boolean ausRam) {
        return switch (titel) {
            case "Start the installer image" -> ausRam ? null : "boot_" + s + " (installer image), slot " + s + " active";
            case "Write the firmware" -> "firmware of slot " + s + " (" + String.join(", ", ohneLk()) + ")";
            case Enchilada.S_FIRMWARE -> "firmware of slot " + s + " (copy of the other slot)";
            case Enchilada.S_DTBO -> "dtbo_" + s + " (emptied)";
            case "Partition table" -> "partition table (size of userdata)";
            case "Stock data to vendor_boot" -> "vendor_boot_" + s + " (stock data)";
            case "Transfer the root file system" -> "root file system";
            case "Settings" -> "settings in the root file system";
            case "Write the boot image" -> "boot_" + s + " (tuxling boot image)";
            case "Bootloader lk (last)" -> "lk_" + s + " (bootloader of slot " + s + ")";
            case "Restart" -> "restart" ;
            default -> null;
        };
    }

    private static List<String> ohneLk() {
        List<String> l = new ArrayList<>(Firmware.POSITIV);
        l.remove(Firmware.LK);
        return l;
    }

    /** The report: lines in plain words, then the recommendation (last line). */
    public synchronized List<String> bericht(List<String> alleSchritte, Throwable e) {
        String s = slot == null ? "<slot>" : slot, o = android != null ? android : slot == null ? "<other>" : Ablauf.anderer(slot);
        List<String> geschrieben = new ArrayList<>(), nicht = new ArrayList<>();
        String abgebrochen = null;
        for (String t : alleSchritte) {
            String w = schreibt(t, s, ausRam);
            if (w == null || w.equals("restart")) continue;
            if (fertig(t)) geschrieben.add(w);
            else if ("running".equals(schritte.get(t))) abgebrochen = w;
            else nicht.add(w);
        }
        List<String> l = new ArrayList<>();
        boolean nichts = geschrieben.isEmpty() && abgebrochen == null;
        l.add("Stopped: " + (e == null ? "" : e.getMessage()));
        if (nichts) l.add("Written: nothing. The phone is unchanged.");
        else {
            l.add("Written: " + String.join("; ", geschrieben) + ".");
            if (abgebrochen != null) l.add("Interrupted (partly written): " + abgebrochen + ".");
            if (!nicht.isEmpty()) l.add("Not written: " + String.join("; ", nicht) + ".");
        }
        boolean gpt = fertig("Partition table") || userdataAlt, gptGeloescht = ausRam ? !userdataAlt : fertig("Restart");
        if (slot != null)
            l.add("Untouched: slot " + o + (androidFassung != null ? " (Android " + androidFassung + ")" : "")
                    + (gpt ? "" : " and the Android data (userdata)") + "; nothing of slot " + o + " is ever written.");
        if (slot != null && ausRam && !slotGeaendert() && s.equals(vorher))
            l.add("boot_" + s + " still holds what was there before (Android if it was on slot " + s + ").");
        if (gpt && !gptGeloescht)
            l.add("The size of userdata was changed: Android starts only after userdata and metadata are erased (Back to Android"
                    + " does that, all Android data is lost anyway).");
        l.add("Recommendation: " + empfehlung(e, nichts, s, o));
        return l;
    }

    /** OnePlus 6: something of the own slot was written (from then on an Android there is gone). */
    synchronized boolean slotGeaendert() {
        return begonnen(Enchilada.S_FIRMWARE) || begonnen(Enchilada.S_DTBO) || begonnen("Write the boot image");
    }

    /** Android starts only after userdata and metadata were erased. */
    public synchronized boolean loeschenNoetig() {
        return ausRam ? userdataAlt : fertig("Partition table") && !fertig("Restart");
    }

    private String empfehlung(Throwable e, boolean nichts, String s, String o) {
        if (e instanceof Erkennung.Versatz)
            return "restart the bootloader (Back to the bootloader, or Volume down + Power), then Retry.";
        String m = e == null || e.getMessage() == null ? "" : e.getMessage();
        if (m.contains("lk_" + s) && begonnen("Bootloader lk (last)") && !fertig("Bootloader lk (last)"))
            return "do not restart the phone and do not unplug it. Retry writes lk_" + s + " again; Back to Android is safe as well"
                    + " (slot " + o + " has its own bootloader).";
        if (e instanceof Ablauf.Abbruch a && (a.code == Ablauf.AUFRUF || a.code == Ablauf.PRUEFUNG))
            return nichts ? "nothing was written. Fix the cause named above (file, choice, battery), then Retry."
                    : "fix the cause named above, then Retry; it continues where it stopped. Or Back to Android: slot " + o
                    + " becomes active and Android starts.";
        if (nichts) return "nothing was written. Retry, or Back to Android if the phone shall start Android now.";
        return "Retry continues where it stopped (written parts are checked or written again, the root file system resumes at the"
                + " last chunk). Back to Android makes slot " + o + " active and starts Android; slot " + s
                + " stays incomplete until a repair or a new installation.";
    }

    public synchronized Map<String, Object> json(List<String> alleSchritte, Throwable e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "stopped");
        m.put("error", e == null ? "" : e.getMessage());
        Map<String, Object> st = new LinkedHashMap<>();
        for (String t : alleSchritte) st.put(t, schritte.getOrDefault(t, "not started"));
        m.put("steps", st);
        m.put("report", new ArrayList<Object>(bericht(alleSchritte, e)));
        return m;
    }
}
