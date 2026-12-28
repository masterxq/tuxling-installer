package tuxling.installer.pruef;

import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JSpinner;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

/**
 * Drives the graphical assistant for tests: java ... Klicker FASTBOOT STEP... with the steps
 *   click:TEXT     press the enabled button, choice or check box whose text contains TEXT (waits for it)
 *   see:TEXT       wait for a visible text
 *   absent:TEXT    the text must not be visible now
 *   spin:N         set the first number field
 *   state:TEXT     state of the fake bootloader (file $FAKE_FB_ZUSTAND: off, lk, image)
 *   write:FILE=TEXT  write a file
 *   calm:TEXT      the text stays in the same component for 4 s: the page is not drawn again and again
 *   shot:FILE      picture of the front window
 * Needs a display (Xvfb). Exit code 1 with the visible texts when a step does not succeed within 60 s.
 */
public final class Klicker {
    private Klicker() { }

    private static Component suche(Component c, String art, String text) {
        if (!c.isShowing()) return null;
        String t = c instanceof AbstractButton b ? b.getText() : c instanceof JLabel l ? l.getText()
                : c instanceof JTextComponent x ? x.getText() : "";
        boolean passt = switch (art) {
            case "click" -> c instanceof AbstractButton && c.isEnabled();
            case "spin" -> c instanceof JSpinner && c.isEnabled();
            default -> true;
        };
        if (passt && (art.equals("spin") || t != null && t.contains(text))) return c;
        if (c instanceof Container k)
            for (Component x : k.getComponents()) {
                Component r = suche(x, art, text);
                if (r != null) return r;
            }
        return null;
    }

    private static void texte(Component c, StringBuilder b) {
        if (!c.isShowing()) return;
        String t = c instanceof AbstractButton x ? "[" + x.getText() + (x.isEnabled() ? "]" : "] (disabled)") : c instanceof JLabel l ? l.getText()
                : c instanceof JTextComponent x ? x.getText() : null;
        if (t != null && !t.isBlank()) b.append(t.replaceAll("<[^>]*>", " ")).append('\n');
        if (c instanceof Container k) for (Component x : k.getComponents()) texte(x, b);
    }

    /** The front window: a dialog before the frame. */
    private static Window vorn() {
        Window r = null;
        for (Window w : Window.getWindows()) if (w.isShowing() && (r == null || w instanceof java.awt.Dialog)) r = w;
        return r;
    }

    private static boolean tu(String art, String wert) throws Exception {
        AtomicReference<Component> z = new AtomicReference<>();
        AtomicReference<Exception> fehler = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            Window w = vorn();
            if (w == null) return;
            if (art.equals("shot")) {
                BufferedImage b = new BufferedImage(w.getWidth(), w.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = b.createGraphics();
                w.printAll(g);
                g.dispose();
                try {
                    ImageIO.write(b, "png", new File(wert));
                } catch (java.io.IOException e) {
                    fehler.set(e);
                }
                z.set(w);
                return;
            }
            z.set(suche(w, art.equals("absent") ? "see" : art, wert));
        });
        if (fehler.get() != null) throw fehler.get();
        Component c = z.get();
        if (art.equals("absent")) return c == null;
        if (c == null) return false;
        // a click may open a modal dialog: do not wait for its end
        if (art.equals("click")) SwingUtilities.invokeLater(((AbstractButton) c)::doClick);
        if (art.equals("spin")) SwingUtilities.invokeAndWait(() -> ((JSpinner) c).setValue(Integer.valueOf(wert)));
        return true;
    }

    private static Component finde(String text) throws Exception {
        AtomicReference<Component> z = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { Window w = vorn(); if (w != null) z.set(suche(w, "see", text)); });
        return z.get();
    }

    public static void main(String[] args) throws Exception {
        Class<?> k = Class.forName("tuxling.installer.Gui");
        SwingUtilities.invokeAndWait(() -> {
            try {
                Constructor<?> n = k.getDeclaredConstructor();
                n.setAccessible(true);
                Object gui = n.newInstance();
                Field a = k.getDeclaredField("a");
                a.setAccessible(true);
                a.get(gui).getClass().getField("fastboot").set(a.get(gui), args[0]);
                Method m = k.getDeclaredMethod("zeigeFenster");
                m.setAccessible(true);
                m.invoke(gui);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        for (int i = 1; i < args.length; i++) {
            String art = args[i].substring(0, args[i].indexOf(':')), wert = args[i].substring(art.length() + 1);
            if (art.equals("state")) {
                java.nio.file.Files.writeString(java.nio.file.Path.of(System.getenv("FAKE_FB_ZUSTAND")), wert + "\n");
                continue;
            }
            if (art.equals("write")) {
                String[] w = wert.split("=", 2);
                java.nio.file.Files.writeString(java.nio.file.Path.of(w[0]), w[1] + "\n");
                continue;
            }
            if (art.equals("calm")) {
                Component alt = finde(wert);
                for (int n = 0; n < 40; n++) {
                    Thread.sleep(100);
                    if (alt == null || finde(wert) != alt) {
                        System.out.println("STEP FAILED: " + args[i] + (alt == null ? ": not there" : ": drawn again"));
                        System.exit(1);
                    }
                }
                continue;
            }
            long ende = System.currentTimeMillis() + 60_000;
            while (!tu(art, wert)) {
                if (System.currentTimeMillis() > ende || art.equals("absent")) {
                    StringBuilder b = new StringBuilder();
                    SwingUtilities.invokeAndWait(() -> texte(vorn(), b));
                    System.out.println("STEP FAILED: " + args[i] + "\nvisible:\n" + b);
                    System.exit(1);
                }
                Thread.sleep(200);
            }
            Thread.sleep(150);
        }
        System.out.println("all steps done");
        System.exit(0);
    }
}
