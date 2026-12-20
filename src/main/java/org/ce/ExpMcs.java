package org.ce;

import org.ce.ui.web.ExpMcsWebServer;

/**
 * Visual entry point: starts the local web viewer (same as {@code runWeb}).
 * The Swing GUI was removed; see {@link ExpMcsWebServer}.
 */
public class ExpMcs {
    public static void main(String[] args) throws Exception {
        ExpMcsWebServer.main(args);
    }
}
