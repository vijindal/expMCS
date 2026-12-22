package org.ce;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import netscape.javascript.JSObject;
import org.ce.ui.web.ExpMcsWebServer;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

/**
 * The expMCS desktop window: a JavaFX {@link WebView} showing the web UI that is served
 * by {@link ExpMcsWebServer} from the same JVM.
 *
 * <p>There is no external browser and no port for the user to manage. The server binds
 * a free loopback port internally and the window loads it. Closing the window stops the
 * server and exits the process.</p>
 *
 * <p>A WebView cannot handle {@code <a download>} links, so the page's export buttons
 * call {@link Host} (exposed to the page as {@code window.expmcsHost}) to open a native
 * Save dialog instead.</p>
 */
public class ExpMcsWindow extends Application {

    private ExpMcsWebServer server;
    private final Host host = new Host();   // strong reference, so the JS bridge is not collected

    @Override
    public void start(Stage stage) throws Exception {
        server = new ExpMcsWebServer(0);
        server.start();
        String url = "http://127.0.0.1:" + server.port() + "/";

        WebView view = new WebView();
        WebEngine engine = view.getEngine();
        // Persist localStorage (the UI keeps its inputs across runs).
        File data = new File(System.getProperty("user.home"), ".expMCS/webview");
        if (data.isDirectory() || data.mkdirs()) engine.setUserDataDirectory(data);
        engine.getLoadWorker().stateProperty().addListener((obs, old, state) -> {
            if (state == javafx.concurrent.Worker.State.SUCCEEDED) {
                ((JSObject) engine.executeScript("window")).setMember("expmcsHost", host);
            }
        });
        engine.setOnAlert(e -> System.err.println("[ui] " + e.getData()));
        engine.load(url);

        host.stage = stage;
        stage.setTitle("expMCS");
        stage.setScene(new Scene(view, 1280, 860));
        stage.setOnHiding(e -> shutdown());
        stage.show();
    }

    @Override
    public void stop() { shutdown(); }

    private void shutdown() {
        if (server != null) { server.stop(); server = null; }
        Platform.exit();
        System.exit(0);
    }

    /** Native file saving for the page's Export menu. */
    public static final class Host {
        Stage stage;

        public void saveText(String name, String text) {
            save(name, text.getBytes(StandardCharsets.UTF_8));
        }

        /** {@code dataUrl} is a {@code data:...;base64,...} URL, e.g. from canvas.toDataURL. */
        public void saveDataUrl(String name, String dataUrl) {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return;
            save(name, Base64.getDecoder().decode(dataUrl.substring(comma + 1)));
        }

        private void save(String name, byte[] bytes) {
            FileChooser fc = new FileChooser();
            fc.setInitialFileName(name);
            File f = fc.showSaveDialog(stage);
            if (f == null) return;
            try {
                Files.write(f.toPath(), bytes);
            } catch (Exception e) {
                System.err.println("Could not save " + f + ": " + e.getMessage());
            }
        }
    }
}
