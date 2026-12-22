package org.ce;

import org.ce.ui.web.ExpMcsWebServer;

import java.awt.Desktop;
import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Desktop entry point: one launch = one process = one window.
 *
 * <p>By default the UI opens in a JavaFX window ({@link ExpMcsWindow}) that embeds a
 * WebView, so no external browser or user-visible port is involved. Closing the window
 * exits the process.</p>
 *
 * <p>Options: {@code --browser} (old behaviour: chromeless Edge/Chrome {@code --app}
 * window, or the default browser as a fallback), {@code --no-open} (headless server
 * only), {@code --port N} (with {@code --browser} or {@code --no-open}; default: any
 * free port). Use {@code runWeb} for a headless server instead.</p>
 */
public class ExpMcs {

    public static void main(String[] args) throws Exception {
        int port = 0;
        boolean open = true;
        boolean browser = false;
        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) port = Integer.parseInt(args[++i]);
            else if ("--no-open".equals(args[i])) open = false;
            else if ("--browser".equals(args[i])) browser = true;
        }
        if (open && !browser) {
            javafx.application.Application.launch(ExpMcsWindow.class, args);
            return;
        }
        ExpMcsWebServer app = new ExpMcsWebServer(port);
        app.start();
        String url = "http://127.0.0.1:" + app.port() + "/";
        System.out.println("expMCS running at " + url);
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop));
        if (!open) { Thread.currentThread().join(); return; }

        Process window = openAppWindow(url);
        if (window != null) {
            window.waitFor();            // window closed -> quit
            System.out.println("Window closed; exiting.");
            System.exit(0);
        }
        // Fallback: default browser tab; quit when heartbeats stop.
        if (Desktop.isDesktopSupported()) {
            try { Desktop.getDesktop().browse(URI.create(url)); } catch (Exception ignored) { }
        }
        final long graceMs = 120_000L;     // background tabs throttle timers, so be generous
        long started = System.currentTimeMillis();
        while (true) {
            Thread.sleep(2000);
            long last = app.lastPing();
            long ref = last > 0 ? last : started + 60_000L;
            if (System.currentTimeMillis() - ref > graceMs) {
                System.out.println("No UI heartbeat; exiting.");
                System.exit(0);
            }
        }
    }

    /** Launch Edge/Chrome in app mode with a private profile so the process lives as long as the window. */
    private static Process openAppWindow(String url) {
        try {
            String exe = findChromium();
            if (exe == null) return null;
            Path profile = Files.createTempDirectory("expmcs-ui-");
            profile.toFile().deleteOnExit();
            List<String> cmd = new ArrayList<>(List.of(exe, "--app=" + url,
                    "--user-data-dir=" + profile, "--window-size=1280,860",
                    "--no-first-run", "--no-default-browser-check"));
            return new ProcessBuilder(cmd).inheritIO().start();
        } catch (Exception e) {
            return null;
        }
    }

    private static String findChromium() {
        String os = System.getProperty("os.name", "").toLowerCase();
        List<String> candidates = new ArrayList<>();
        if (os.contains("win")) {
            for (String env : new String[]{"ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA"}) {
                String base = System.getenv(env);
                if (base == null) continue;
                candidates.add(base + "\\Microsoft\\Edge\\Application\\msedge.exe");
                candidates.add(base + "\\Google\\Chrome\\Application\\chrome.exe");
            }
        } else if (os.contains("mac")) {
            candidates.add("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
            candidates.add("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge");
        } else {
            for (String n : new String[]{"google-chrome", "chromium", "chromium-browser", "microsoft-edge"}) {
                for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
                    candidates.add(dir + File.separator + n);
                }
            }
        }
        for (String c : candidates) if (new File(c).canExecute()) return c;
        return null;
    }
}
