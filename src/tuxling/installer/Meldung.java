package tuxling.installer;

/** Output channel for messages and progress (console or GUI). */
public interface Meldung {
    void info(String text);

    void warnung(String text);

    /** Progress of a long step; gesamt <= 0 if unknown. */
    default void fortschritt(String was, long jetzt, long gesamt) { }

    /** Progress in percent (not bytes). */
    default void prozent(String was, int prozent) { fortschritt(was, prozent, 100); }

    /**
     * What happens now and what the user waits for (one line, replaces the previous one in the GUI); schritt and von
     * count the checks or steps of a longer action (von 0 if unknown).
     */
    default void status(String text, int schritt, int von) { info(text); }

    /** No output (checks whose result is used directly). */
    Meldung STILL = new Meldung() {
        public void info(String text) { }

        public void warnung(String text) { }
    };

    Meldung KONSOLE = new Meldung() {
        private long zuletzt;

        public synchronized void info(String text) { System.out.println(text); }

        public synchronized void warnung(String text) { System.out.println("WARNING: " + text); }

        /** The text lines carry the percent already. */
        public void prozent(String was, int prozent) { }

        public synchronized void fortschritt(String was, long jetzt, long gesamt) {
            long t = System.currentTimeMillis();
            if (t - zuletzt < 2000 && jetzt < gesamt) return;
            zuletzt = t;
            if (gesamt > 0) System.out.printf("  %s: %s of %s (%d %%)%n", was, Hilfe.groesse(jetzt), Hilfe.groesse(gesamt),
                    jetzt * 100 / gesamt);
            else System.out.printf("  %s: %s%n", was, Hilfe.groesse(jetzt));
        }
    };
}
