package tuxling.installer;

import java.util.Map;

/**
 * What the connected phone reports: the variables of getvar all (bootloader or installer image) and, in the
 * installer image, the lines of "oem inhalt".
 */
public record Geraet(String serial, boolean userspace, Map<String, String> vars, Map<String, String> inhalt) {
    public String var(String n) { return vars.getOrDefault(n, "").trim(); }

    /** Unlocked: Motorola "securestate" flashing_unlocked, otherwise AOSP "unlocked". */
    public boolean entsperrt() {
        if (vars.containsKey("securestate")) return var("securestate").equals("flashing_unlocked");
        return var("unlocked").equalsIgnoreCase("yes");
    }

    public String aktiverSlot() {
        String s = var("current-slot");
        return s.startsWith("_") ? s.substring(1) : s;
    }

    /** Last started Android (lk keeps the fingerprint), empty if unknown. */
    public String fingerprint() { return var("ro.build.fingerprint"); }

    /** Build of the fingerprint (brand/product/device:release/BUILD/incremental:type/keys), empty if unknown. */
    public String androidFassung() {
        String[] t = fingerprint().split("/");
        return t.length > 3 ? t[3] : "";
    }

    public String slotText(String s) {
        String ok = var("slot-successful:_" + s), boot = var("slot-bootable:_" + s);
        return (boot.equalsIgnoreCase("yes") ? "bootable" : boot.isEmpty() ? "?" : "not bootable")
                + (ok.equalsIgnoreCase("yes") ? ", successful" : "");
    }

    public String akku() {
        if (!var("battery-soc").isEmpty()) return var("battery-soc") + " %";
        if (!var("battery-voltage").isEmpty()) return var("battery-voltage") + " mV";
        return inhalt.containsKey("battery.percent") ? inhalt.get("battery.percent") + " %" : "";
    }
}
