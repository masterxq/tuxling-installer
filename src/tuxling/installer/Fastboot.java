package tuxling.installer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Calls the fastboot program. Every command for a device carries -s <serial>. The same calls reach the bootloader
 * (lk, "is-userspace: no") and the installer image ("is-userspace: yes"); both use the USB ID 22b8:2e80 and the
 * serial number of the phone.
 */
public final class Fastboot {
    public final String programm, serial;
    private final Meldung log;

    public record Lauf(int code, List<String> zeilen) {
        /** INFO lines of the device ("(bootloader) " removed). */
        public List<String> info() {
            List<String> r = new ArrayList<>();
            for (String z : zeilen) if (z.startsWith("(bootloader) ")) r.add(z.substring(13));
            return r;
        }

        boolean fehlgeschlagen() {
            if (code != 0) return true;
            for (String z : zeilen) if (z.contains("FAILED")) return true;
            return false;
        }

        /** The device answered FAIL; otherwise the transfer failed ("Status read failed", "Write to device failed" ...). */
        boolean abgelehnt() {
            for (String z : zeilen) if (z.contains("FAILED (remote")) return true;
            return false;
        }

        /** Text of FAIL from the device, or all lines. */
        String fehlertext() {
            Pattern p = Pattern.compile("FAILED \\(remote: '(.*)'\\)");
            for (String z : zeilen) {
                Matcher m = p.matcher(z);
                if (m.find()) return m.group(1);
            }
            return String.join(" | ", zeilen);
        }
    }

    /** FAIL of a command: the text of the device is the message. */
    public static final class Abgelehnt extends IOException {
        private static final long serialVersionUID = 1L;

        Abgelehnt(String text) { super(text); }
    }

    public Fastboot(String programm, String serial, Meldung log) {
        if (serial == null || serial.isBlank()) throw new IllegalArgumentException("fastboot without a serial number");
        this.programm = programm;
        this.serial = serial;
        this.log = log;
    }

    /**
     * Is a Qualcomm phone in its emergency download mode (EDL, USB 05c6:9008) or crash dump mode (05c6:900e) connected? The
     * display stays black in both. Read from sysfs, without it (not Linux) false.
     */
    static boolean notmodus() {
        java.io.File[] l = new java.io.File(System.getProperty("tuxling.usb", "/sys/bus/usb/devices")).listFiles();
        if (l == null) return false;
        for (java.io.File d : l)
            if (usbWert(d, "idVendor").equals("05c6") && List.of("9008", "900e").contains(usbWert(d, "idProduct"))) return true;
        return false;
    }

    private static String usbWert(java.io.File d, String n) {
        try {
            return java.nio.file.Files.readString(d.toPath().resolve(n)).trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** Serial numbers of all devices in fastboot mode ("fastboot devices" only lists, it talks to no device). */
    public static List<String> geraete(String programm) throws IOException {
        Lauf l = lauf(List.of(programm, "devices"), 30, null);
        List<String> r = new ArrayList<>();
        // "<serial>\tfastboot" (AOSP) or "<serial>\t Motorola Fastboot Interface" (Motorola lk)
        for (String z : l.zeilen) {
            String[] t = z.trim().split("\\s+", 2);
            if (t.length == 2 && !t[0].isEmpty() && t[1].toLowerCase(Locale.ROOT).contains("fastboot")) r.add(t[0]);
        }
        return r;
    }

    private static Lauf lauf(List<String> befehl, long sekunden, Meldung zeigen) throws IOException {
        Process p = new ProcessBuilder(befehl).redirectErrorStream(true).start();
        p.getOutputStream().close();
        List<String> zeilen = new ArrayList<>();
        Thread leser = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String z; (z = r.readLine()) != null; ) {
                    synchronized (zeilen) { zeilen.add(z); }
                    if (zeigen != null && !z.isBlank()) zeigen.info("  fastboot: " + z.trim());
                }
            } catch (IOException e) {
                // process ended
            }
        });
        leser.start();
        try {
            if (!p.waitFor(sekunden, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException(String.join(" ", befehl) + ": no answer after " + sekunden + " s");
            }
            leser.join(5000);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("cancelled");
        }
        synchronized (zeilen) { return new Lauf(p.exitValue(), new ArrayList<>(zeilen)); }
    }

    public Lauf befehl(long sekunden, boolean zeigen, String... args) throws IOException {
        List<String> b = new ArrayList<>(List.of(programm, "-s", serial));
        b.addAll(List.of(args));
        return lauf(b, sekunden, zeigen ? log : null);
    }

    /** Runs a command; FAIL becomes Abgelehnt with the text of the device, a broken transfer an IOException. Returns the INFO lines. */
    public List<String> pruefe(long sekunden, boolean zeigen, String... args) throws IOException {
        Lauf l = befehl(sekunden, zeigen, args);
        if (l.fehlgeschlagen()) {
            if (l.abgelehnt()) throw new Abgelehnt(l.fehlertext());
            throw new IOException("USB transfer to the phone failed: " + l.fehlertext());
        }
        return l.info();
    }

    /** Value of a variable, empty if the device does not know it. */
    public Optional<String> getvar(String var) throws IOException {
        Lauf l = befehl(30, false, "getvar", var);
        Pattern p = Pattern.compile("^(?:\\(bootloader\\)\\s*)?" + Pattern.quote(var) + ":\\s*(.*?)\\s*$");
        for (String z : l.zeilen) {
            Matcher m = p.matcher(z);
            if (m.matches()) return Optional.of(m.group(1));
        }
        return Optional.empty();
    }

    /**
     * All variables (getvar all). Values that lk splits into numbered parts (ro.build.fingerprint[0] ...) are joined
     * under the name without index.
     */
    public Map<String, String> alle() throws IOException {
        Lauf l = befehl(60, false, "getvar", "all");
        Map<String, String> r = new LinkedHashMap<>();
        // the name may contain ":" (slot-successful:_a: yes); name and value are split at the first ": "
        Pattern p = Pattern.compile("^\\(bootloader\\)\\s*(\\S+?)(\\[\\d+])?:(?:\\s(.*))?$");
        for (String z : l.zeilen) {
            Matcher m = p.matcher(z);
            if (!m.matches()) continue;
            String k = m.group(1), w = m.group(3) == null ? "" : m.group(3);
            if (m.group(2) != null) r.merge(k, w, String::concat);
            else r.put(k, w.trim());
        }
        return r;
    }

    public boolean istUserspace() throws IOException {
        return getvar("is-userspace").map("yes"::equalsIgnoreCase).orElse(false);
    }

    public void flash(String partition, Path datei) throws IOException {
        pruefe(900, true, "flash", partition, datei.toString());
    }

    public void stage(Path datei) throws IOException {
        pruefe(900, false, "stage", datei.toString());
    }

    public void getStaged(Path datei) throws IOException {
        pruefe(900, false, "get_staged", datei.toString());
    }

    /** oem command; returns the INFO lines. */
    public List<String> oem(long sekunden, String... args) throws IOException {
        String[] a = new String[args.length + 1];
        a[0] = "oem";
        System.arraycopy(args, 0, a, 1, args.length);
        return pruefe(sekunden, false, a);
    }

    public void setActive(String slot) throws IOException {
        pruefe(60, true, "--set-active=" + slot);
    }

    public void erase(String partition) throws IOException {
        pruefe(300, true, "erase", partition);
    }

    public void reboot() throws IOException {
        pruefe(60, false, "reboot");
    }

    public void rebootBootloader() throws IOException {
        pruefe(60, false, "reboot-bootloader");
    }

    /**
     * Waits until the device is in fastboot mode again: userspace true = installer image, false = bootloader.
     * The device may disappear first (reboot); a device of the other kind is waited for, not used.
     */
    public void warte(boolean userspace, long sekunden) throws IOException {
        warte(userspace, sekunden, null, null);
    }

    /** As above; text: status line for the user, with the seconds waited so far and the limit. */
    public void warte(boolean userspace, long sekunden, String text, Meldung zeigen) throws IOException {
        long start = System.currentTimeMillis(), ende = start + sekunden * 1000;
        while (true) {
            if (zeigen != null && text != null) {
                long s = (System.currentTimeMillis() - start) / 1000;
                zeigen.status(text + ": " + s + " s (at most " + sekunden + " s)", (int) s, (int) sekunden);
            }
            if (serial.startsWith("tcp:") || geraete(programm).contains(serial)) {
                try {
                    if (istUserspace() == userspace) return;
                } catch (IOException e) {
                    // device went away between the two calls
                }
            }
            if (System.currentTimeMillis() > ende)
                throw new IOException("phone " + serial + " after " + sekunden + " s not in the "
                        + (userspace ? "installer image" : "Bootloader"));
            try {
                Thread.sleep(2 * Ablauf.SEKUNDE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("cancelled");
            }
        }
    }
}
