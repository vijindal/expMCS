package org.ce.ui.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.ce.ExpMcsContext;
import org.ce.calculation.workflow.thermo.ThermodynamicIntegrator;
import org.ce.calculation.workflow.thermo.TimeSeriesAnalyzer;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.PhysicsConstants;
import org.ce.model.ThermodynamicResult;
import org.ce.model.cluster.ClusterPrimitives.Vector3D;
import org.ce.model.hamiltonian.CECEntry;
import org.ce.model.hamiltonian.CECEvaluator;
import org.ce.model.hamiltonian.CecDatabase;
import org.ce.model.mcs.ClusterAnalyzer;
import org.ce.model.mcs.DiffuseScatteringCalculator;
import org.ce.model.mcs.LatticeConfig;
import org.ce.model.mcs.MCSGeometry;
import org.ce.model.mcs.MCSRunner;
import org.ce.model.mcs.McSimulationEngine;
import org.ce.model.mcs.MetropolisMC.MCResult;
import org.ce.model.mcs.PairInteractionModel;
import org.ce.model.mcs.PairSroExtractor;
import org.ce.model.mcs.ReplicaExchangeEngine;
import org.ce.model.mcs.ReplicaExchangeEngine.SwapCriterion;
import org.ce.model.mcs.SemiGrandCanonicalEngine;
import org.ce.model.mcs.SupercellSnapshotExporter;
import org.ce.model.storage.Workspace.SystemId;

import java.awt.Desktop;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Lightweight local HTTP/JSON server powering the minimal visual companion UI
 * ({@code src/main/resources/web/}). Uses JDK built-in {@link HttpServer} and
 * Jackson — zero extra Java dependencies and zero Node.js build step.
 *
 * <p>Run via {@code ./gradlew runWeb} (pass {@code --args="--port 9000 --no-open"}
 * for headless/custom-port usage).</p>
 */
public final class ExpMcsWebServer {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Map<String, double[]> NEUTRON_B = Map.ofEntries(
            Map.entry("Al", new double[]{3.449}),
            Map.entry("Ti", new double[]{-3.438}),
            Map.entry("V", new double[]{-0.3824}),
            Map.entry("Nb", new double[]{7.054}),
            Map.entry("Zr", new double[]{7.16}),
            Map.entry("Mo", new double[]{6.715}),
            Map.entry("Ta", new double[]{6.91}),
            Map.entry("Cr", new double[]{3.635})
    );
    private static final Map<String, Double> XRAY_Z = Map.ofEntries(
            Map.entry("Al", 13.0), Map.entry("Ti", 22.0), Map.entry("V", 23.0),
            Map.entry("Cr", 24.0), Map.entry("Zr", 40.0), Map.entry("Nb", 41.0),
            Map.entry("Mo", 42.0), Map.entry("Ta", 73.0)
    );

    private final ExpMcsContext ctx;
    private final HttpServer server;

    public ExpMcsWebServer(int port) throws IOException {
        this.ctx = new ExpMcsContext();
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/", ex -> {
            if (!"/".equals(ex.getRequestURI().getPath())) { sendText(ex, 404, "text/plain", "Not found"); return; }
            handleStatic(ex, "/web/index.html", "text/html; charset=utf-8");
        });
        server.createContext("/index.html", ex -> handleStatic(ex, "/web/index.html", "text/html; charset=utf-8"));
        server.createContext("/style.css", ex -> handleStatic(ex, "/web/style.css", "text/css; charset=utf-8"));
        server.createContext("/app.js", ex -> handleStatic(ex, "/web/app.js", "application/javascript; charset=utf-8"));

        server.createContext("/api/systems", this::handleSystems);
        server.createContext("/api/cec", this::handleCec);
        server.createContext("/api/run/cvcf", this::handleRunCvcf);
        server.createContext("/api/run/vij", this::handleRunVij);

        // Async jobs: live progress (SSE) + cancel
        server.createContext("/api/result/block", this::handleResultBlock);
        server.createContext("/api/job/start", this::handleJobStart);
        server.createContext("/api/job/events", this::handleJobEvents);
        server.createContext("/api/job/cancel", this::handleJobCancel);
        server.createContext("/api/ping", ex -> { lastPing = System.currentTimeMillis(); sendJson(ex, 200, Map.of("ok", true)); });
    }

    /** Millis of the last browser heartbeat ({@code /api/ping}); 0 if none yet. */
    private volatile long lastPing = 0L;
    public long lastPing() { return lastPing; }

    public int port() { return server.getAddress().getPort(); }
    public void start() { server.start(); }
    public void stop() { server.stop(0); }

    public static void main(String[] args) throws Exception {
        int port = 8765;
        boolean openBrowser = true;
        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) port = Integer.parseInt(args[++i]);
            else if ("--no-open".equals(args[i])) openBrowser = false;
        }
        ExpMcsWebServer app = new ExpMcsWebServer(port);
        app.start();
        String url = "http://localhost:" + app.port();
        System.out.println("expMCS Visual Viewer running at " + url + "  (Ctrl+C to stop)");
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop));
        if (openBrowser && Desktop.isDesktopSupported()) {
            try { Desktop.getDesktop().browse(URI.create(url)); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------------
    // Static assets
    // ------------------------------------------------------------------

    private void handleStatic(HttpExchange ex, String resource, String contentType) throws IOException {
        try (InputStream in = ExpMcsWebServer.class.getResourceAsStream(resource)) {
            if (in == null) {
                sendText(ex, 404, "text/plain", "Not found: " + resource);
                return;
            }
            byte[] bytes = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", contentType);
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        }
    }

    // ------------------------------------------------------------------
    // GET /api/systems
    // ------------------------------------------------------------------

    private void handleSystems(HttpExchange ex) throws IOException {
        try {
            var store = ctx.getHamiltonianStore();
            // The MCS lattice is BCC only, so only BCC_A2 systems are runnable here.
            List<Map<String, Object>> dbs = new ArrayList<>();
            for (CecDatabase.Database db : CecDatabase.list(store)) {
                if (!"BCC_A2".equalsIgnoreCase(db.structure())) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", db.id());
                item.put("elements", db.elements());
                item.put("structure", db.structure());
                item.put("model", db.model());
                item.put("reference", db.entry().reference);
                item.put("termCount", db.entry().cecTerms == null ? 0 : db.entry().cecTerms.length);
                dbs.add(item);
            }
            List<Map<String, Object>> list = new ArrayList<>();
            for (CecDatabase.SystemEntry s : CecDatabase.listSystems(store)) {
                if (!"BCC_A2".equalsIgnoreCase(s.structure())) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", s.id());
                item.put("elements", String.join("-", s.elements()));
                item.put("structure", s.structure());
                item.put("model", s.model());
                item.put("numComp", s.elements().size());
                item.put("hasTempTerms", s.hasTempTerms());
                item.put("databaseId", s.databaseId());
                list.add(item);
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("databases", dbs);
            resp.put("cvcfSystems", list);
            resp.put("defaultPort", port());
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    // ------------------------------------------------------------------
    // GET /api/cec?elements=Nb-Ti[&structure=BCC_A2&model=T]
    // Read-only view of the CECs a run of this system would use. Only reads small
    // JSON files and renames terms, so it is fast enough for the handler thread.
    // ------------------------------------------------------------------

    private void handleCec(HttpExchange ex) throws IOException {
        try {
            String elements = query(ex, "elements");
            if (elements == null || elements.isBlank()) throw new IllegalArgumentException("elements is required, e.g. Nb-Ti");
            String structure = query(ex, "structure") != null ? query(ex, "structure") : "BCC_A2";
            String model = query(ex, "model") != null ? query(ex, "model") : "T";
            CecDatabase.Resolved r = CecDatabase.lookup(ctx.getHamiltonianStore(), new SystemId(elements, structure, model));
            CECEntry e = r.entry();
            List<Map<String, Object>> terms = new ArrayList<>();
            for (CECEntry.CECTerm t : e.cecTerms) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", t.name);
                m.put("label", termLabel(t));
                m.put("numSites", t.numSites);
                m.put("a", t.a);
                m.put("b", t.b);
                terms.add(m);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("elements", elements);
            out.put("source", r.sourceId());
            out.put("databaseId", r.databaseId());
            out.put("extracted", r.extracted());
            out.put("units", e.cecUnits);
            out.put("hasTempTerms", e.hasTemperatureDependentTerms());
            out.put("terms", terms);
            sendJson(ex, 200, out);
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    /**
     * Display text for a term, from its stored description, never from its name (names
     * are matched only by CECEvaluator). Database descriptions read "v21AD (Nb-Zr I-pair)";
     * the letters there are the database's, so only the bracketed element text is kept.
     */
    private static String termLabel(CECEntry.CECTerm t) {
        String d = t.description;
        if (d == null || d.isBlank()) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\S+\\s+\\((.+)\\)$").matcher(d.trim());
        return m.matches() ? m.group(1) : d.trim();
    }

    // ------------------------------------------------------------------
    // POST /api/run/cvcf
    // ------------------------------------------------------------------

    private void handleRunCvcf(HttpExchange ex) throws IOException {
        try {
            sendJson(ex, 200, computeCvcf(MAPPER.readTree(ex.getRequestBody()), new Job("sync")));
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    private Map<String, Object> computeCvcf(JsonNode req, Job job) throws Exception {
        {
            String mode = text(req, "mode", "remc_exact").toLowerCase(Locale.ROOT);
            int L = intVal(req, "L", 4);
            int nEquil = intVal(req, "nEquil", 60);
            int nAvg = intVal(req, "nAvg", 120);
            long seed = readSeed(req, 42L);
            double T = dblVal(req, "T", 1273.0);
            double kappa = dblVal(req, "kappa", 0.0);
            validateRun(L, T, nEquil, nAvg);
            String policyStr = text(req, "tempPolicy", "ALLOW_LINEAR").toUpperCase(Locale.ROOT);
            CECEvaluator.TempTermPolicy policy = CECEvaluator.TempTermPolicy.valueOf(policyStr);

            List<String> warnings = new ArrayList<>();
            ModelSession session = buildCvcfSession(req, warnings);
            List<String> elements = session.elements();
            int K = elements.size();
            double[] comp = readDoubleArray(req, "composition", equiatomic(K));
            double[] deltaMu = readDoubleArray(req, "deltaMu", new double[K]);
            validateComposition(comp, K);

            job.progress("Building lattice geometry…", -1);
            MCSGeometry geo = MCSGeometry.build(session, L, null);
            job.check();
            String prevProp = System.getProperty("expmcs.tempEciPolicy");
            System.setProperty("expmcs.tempEciPolicy", policy.name());
            try {
                Map<String, Object> payload;
                if (mode.startsWith("remc")) {
                    SwapCriterion crit = mode.equals("remc_naive")
                            ? SwapCriterion.NAIVE_STATIC : SwapCriterion.EXACT_T_DEPENDENT;
                    double[] temps = readDoubleArray(req, "temperatures", new double[]{Math.max(500.0, T * 0.7), T, T * 1.4, T * 2.2});
                    validateTemperatures(temps);
                    int spe = Math.max(1, intVal(req, "sweepsPerExchange", 2));
                    int eqR = Math.max(5, nEquil / spe);
                    int avR = Math.max(10, nAvg / spe);
                    addExtrapolationWarning(warnings, session.cecEntry, temps);
                    if (job.lite) job.traceInit(java.util.Arrays.stream(temps).sorted().toArray(), eqR, eqR + avR, "round", geo.nSites());
                    var remc = new ReplicaExchangeEngine(geo, PhysicsConstants.R_GAS, crit)
                            .run(session, temps, comp, eqR, avR, spe, seed, job::isCancelled, job.sink(0.0, 1.0, "REMC"));
                    job.check();
                    job.progress("Integrating thermodynamics…", 1.0);

                    List<ThermodynamicResult> pts = new ArrayList<>();
                    List<Map<String, Object>> series = new ArrayList<>();
                    List<TimeSeriesAnalyzer.StatsSummary> statsList = new ArrayList<>();
                    for (var out : remc.replicas()) {
                        var r = out.result();
                        var stats = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(r, PhysicsConstants.R_GAS);
                        statsList.add(stats);
                        pts.add(new ThermodynamicResult(r.getTemperature(), comp, Double.NaN, r.getHmixPerSite(),
                                Double.NaN, stats.stdHmixPerSite(), stats.heatCapacity(), r.getAvgCFs(), stats.stdCFs()));
                    }
                    List<ThermodynamicResult> ti = ThermodynamicIntegrator.integrateTemperatureScan(pts);
                    {
                        List<MCResult> rr = new ArrayList<>();
                        for (var o : remc.replicas()) rr.add(o.result());
                        addConvergenceWarnings(warnings, rr, statsList);
                    }
                    int pick = 0;
                    double bestDist = Double.POSITIVE_INFINITY;
                    for (int i = 0; i < ti.size(); i++) {
                        ThermodynamicResult tr = ti.get(i);
                        var out = remc.replicas().get(i);
                        double d = Math.abs(tr.temperature - T);
                        if (d < bestDist) { bestDist = d; pick = i; }
                        Map<String, Object> pt = new LinkedHashMap<>();
                        pt.put("T", tr.temperature);
                        pt.put("H", tr.enthalpy);
                        pt.put("S", tr.entropy);
                        pt.put("G", tr.gibbsEnergy);
                        pt.put("Cv", tr.heatCapacity);
                        pt.put("acceptRate", out.result().getAcceptRate());
                        if (job.lite) {
                            pt.put("stdH", statsList.get(i).stdHmixPerSite());
                            pt.put("tauInt", statsList.get(i).tauInt());
                            pt.put("nEff", statsList.get(i).nEff());
                        } else {
                            pt.put("b2Lro", ClusterAnalyzer.b2OrderParameters(geo, out.finalConfig()));
                            pt.put("x", out.result().getComposition());
                        }
                        series.add(pt);
                    }
                    if (job.lite) {
                        List<MCResult> rs = new ArrayList<>();
                        List<LatticeConfig> cs = new ArrayList<>();
                        for (var o : remc.replicas()) { rs.add(o.result()); cs.add(o.finalConfig()); }
                        return litePayload(mode.equals("remc_naive") ? "NAIVE_STATIC" : "EXACT_T_DEPENDENT", elements, L, geo,
                                rs, cs, series, warnings, pick, remc.swapAcceptanceRate());
                    }
                    var chosenOut = remc.replicas().get(pick);
                    var chosenTi = ti.get(pick);
                    var stats = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(chosenOut.result(), PhysicsConstants.R_GAS);
                    payload = assemblePayload(
                            geo.getPositions(), elements, L, chosenOut.finalConfig(), chosenOut.result(),
                            geo, chosenTi.enthalpy, chosenTi.entropy, chosenTi.gibbsEnergy,
                            stats, remc.swapAcceptanceRate(), null, series, warnings,
                            mode.equals("remc_naive") ? "NAIVE_STATIC" : "EXACT_T_DEPENDENT");
                } else if (mode.equals("sgmc") || mode.equals("vcsgc")) {
                    addExtrapolationWarning(warnings, session.cecEntry, new double[]{T});
                    job.progress("Preparing Hamiltonian at " + Math.round(T) + " K…", -1);
                    MCSRunner runner = MCSRunner.forTemperature(geo, session, T, null);
                    double effKappa = mode.equals("vcsgc") ? Math.max(0.0, kappa) : 0.0;
                    var engine = new SemiGrandCanonicalEngine(geo, deltaMu, effKappa, comp);
                    var spec = new McSimulationEngine.SimulationSpec(
                            comp, nEquil, nAvg, seed, true, null, null, job.mcListener(nEquil, nAvg), job::isCancelled);
                    var out = engine.run(runner, spec);
                    var r = out.result();
                    var stats = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(r, PhysicsConstants.R_GAS);
                    double[] effMu = effKappa > 0.0 ? engine.effectiveDeltaMu(r.getComposition()) : deltaMu;
                    payload = assemblePayload(
                            geo.getPositions(), elements, L, out.finalConfig(), r,
                            geo, r.getHmixPerSite(), Double.NaN, Double.NaN,
                            stats, Double.NaN, effMu, List.of(), warnings,
                            mode.toUpperCase(Locale.ROOT));
                } else {
                    addExtrapolationWarning(warnings, session.cecEntry, new double[]{T});
                    job.progress("Preparing Hamiltonian at " + Math.round(T) + " K…", -1);
                    MCSRunner runner = MCSRunner.forTemperature(geo, session, T, null);
                    if (job.lite) { job.traceInit(new double[]{T}, nEquil, nEquil + nAvg, "sweep", geo.nSites()); runner.setUpdateStride(1); }
                    var run = runner.run(comp, nEquil, nAvg, seed, null, job.mcListener(nEquil, nAvg), job::isCancelled);
                    var stats = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(run.result, PhysicsConstants.R_GAS);
                    addConvergenceWarnings(warnings, List.of(run.result), List.of(stats));
                    if (job.lite) {
                        Map<String, Object> pt = new LinkedHashMap<>();
                        pt.put("T", T);
                        pt.put("H", run.result.getHmixPerSite());
                        pt.put("S", Double.NaN);
                        pt.put("G", Double.NaN);
                        pt.put("Cv", stats.heatCapacity());
                        pt.put("acceptRate", run.result.getAcceptRate());
                        pt.put("stdH", stats.stdHmixPerSite());
                        pt.put("tauInt", stats.tauInt());
                        pt.put("nEff", stats.nEff());
                        return litePayload("CMC", elements, L, geo, List.of(run.result), List.of(run.finalConfig),
                                List.of(pt), warnings, 0, Double.NaN);
                    }
                    payload = assemblePayload(
                            geo.getPositions(), elements, L, run.finalConfig, run.result,
                            geo, run.result.getHmixPerSite(), Double.NaN, Double.NaN,
                            stats, Double.NaN, null, List.of(), warnings, "CMC");
                }
                return payload;
            } finally {
                if (prevProp == null) System.clearProperty("expmcs.tempEciPolicy");
                else System.setProperty("expmcs.tempEciPolicy", prevProp);
            }
        }
    }

    // ------------------------------------------------------------------
    // POST /api/run/vij  (static b=0 multi-shell BCC pairwise V_ij)
    // ------------------------------------------------------------------

    private void handleRunVij(HttpExchange ex) throws IOException {
        try {
            sendJson(ex, 200, computeVij(MAPPER.readTree(ex.getRequestBody()), new Job("sync")));
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    private Map<String, Object> computeVij(JsonNode req, Job job) throws Exception {
        {
            String vijText = text(req, "vijText", null);
            if (vijText == null || vijText.isBlank()) {
                throw new IllegalArgumentException("vijText is required (BraWl *_V_ijs.txt content)");
            }
            int K = intVal(req, "numComp", 4);
            int nShells = intVal(req, "nShells", 6);
            int L = Math.max(5, intVal(req, "L", 6));
            double T = dblVal(req, "T", 800.0);
            int nEquil = intVal(req, "nEquil", 600);
            int nAvg = intVal(req, "nAvg", 400);
            long seed = readSeed(req, 2025L);
            double scale = dblVal(req, "unitScale", PairInteractionModel.RYDBERG_TO_J_PER_MOL);
            List<String> elements = readStringList(req, "elements", List.of("Al", "Ti", "V", "Nb"));
            double[] comp = readDoubleArray(req, "composition", equiatomic(K));
            validateRun(L, T, nEquil, nAvg);

            Path tmp = Files.createTempFile("expmcs_vij_", ".txt");
            double[][][] v;
            try {
                Files.writeString(tmp, vijText, StandardCharsets.UTF_8);
                v = PairInteractionModel.loadBrawlVij(tmp, K, nShells, scale);
            } finally {
                Files.deleteIfExists(tmp);
            }

            PairInteractionModel model = new PairInteractionModel(L, K, v);
            List<Vector3D> positions = buildBccPositions(L);
            int N = model.nSites();
            LatticeConfig cfg = new LatticeConfig(N, K);
            Random rng = new Random(seed);
            cfg.randomise(comp, rng);
            double curE = model.totalEnergy(cfg);
            double invRT = 1.0 / (PhysicsConstants.R_GAS * T);

            int totalSweeps = Math.max(1, nEquil + nAvg);
            for (int s = 0; s < nEquil; s++) {
                job.check();
                job.progress("Equilibrating — sweep " + (s + 1) + " / " + nEquil, (double) s / totalSweeps);
                curE = vijSweep(model, cfg, curE, invRT, rng);
            }
            double sumE = 0.0;
            double[] seriesE = new double[nAvg];
            for (int s = 0; s < nAvg; s++) {
                job.check();
                job.progress("Averaging — sweep " + (s + 1) + " / " + nAvg, (double) (nEquil + s) / totalSweeps);
                curE = vijSweep(model, cfg, curE, invRT, rng);
                seriesE[s] = curE;
                sumE += curE;
            }
            double ePerAtom = sumE / ((double) nAvg * N);
            double[] eta = b2EtaFromPositions(positions, cfg);
            Map<String, Object> sroMap = Map.of("1NN", compute1nnPairSro(positions, cfg, L));
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("mode", "VIJ_STATIC");
            payload.put("elements", elements);
            payload.put("T", T);
            payload.put("L", L);
            payload.put("warnings", List.of());
            payload.put("kpi", Map.of(
                    "enthalpy", ePerAtom, "entropy", Double.NaN, "gibbsEnergy", Double.NaN,
                    "heatCapacity", Double.NaN, "stdEnthalpy", Double.NaN, "tauInt", Double.NaN,
                    "swapRate", Double.NaN));
            payload.put("b2Lro", eta);
            payload.put("sro", sroMap);
            payload.put("multipointSro", List.of());
            payload.put("clusters", Map.of());
            payload.put("series", List.of());
            payload.put("supercell", exportSupercell(positions, cfg, L, elements));
            payload.put("diffraction", computeDiffractionBundle(positions, cfg, elements, L));
            payload.put("xyz", exportXyzDirect(positions, cfg, elements, 3.11));
            return payload;
        }
    }

    // ------------------------------------------------------------------
    // Assembly helpers
    // ------------------------------------------------------------------

    /** Order-related observables for one replica/configuration: pair SRO, multipoint SRO, B2 eta, clusters. */
    private Map<String, Object> orderBlock(List<String> elements, MCSGeometry geo, MCResult r, LatticeConfig cfg) {
        var obs = PairSroExtractor.INSTANCE.extract(geo, r, cfg);
        List<Map<String, Object>> mpList = new ArrayList<>();
        if (obs.tetrahedronSro() != null) {
            int limit = 24;
            for (var t : obs.tetrahedronSro().values()) {
                mpList.add(Map.of("cfName", t.cfName, "probability", t.probability,
                        "reference", t.reference, "alpha", t.alpha));
                if (mpList.size() >= limit) break;
            }
        }
        Map<String, Object> clustersOut = new LinkedHashMap<>();
        if (obs.clusterDistributions() != null) {
            for (var entry : obs.clusterDistributions().entrySet()) {
                var d = entry.getValue();
                clustersOut.put(elements.get(entry.getKey()), Map.of(
                        "sizeCounts", d.sizeCounts(),
                        "totalSoluteAtoms", d.totalSoluteAtoms(),
                        "clusterCount", d.clusterCount(),
                        "largestClusterSize", d.largestClusterSize(),
                        "weightAvgClusterSize", d.weightAvgClusterSize(),
                        "percolates", d.percolates()));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("b2Lro", obs.b2Lro());
        out.put("sro", obs.pairSro() != null ? obs.pairSro() : Map.of());
        out.put("multipointSro", mpList);
        out.put("clusters", clustersOut);
        return out;
    }

    // ------------------------------------------------------------------
    // Result store + on-demand blocks (GET /api/result/block)
    // ------------------------------------------------------------------

    private record StoredResult(List<String> elements, int L, MCSGeometry geo,
                                List<MCResult> results, List<LatticeConfig> configs) { }

    private final Map<String, StoredResult> results = Collections.synchronizedMap(new LinkedHashMap<>());

    private Map<String, Object> litePayload(String mode, List<String> elements, int L, MCSGeometry geo,
            List<MCResult> rs, List<LatticeConfig> cs, List<Map<String, Object>> series, List<String> warnings,
            int pick, double swapRate) {
        String rid = java.util.UUID.randomUUID().toString();
        synchronized (results) {
            while (results.size() >= 4) results.remove(results.keySet().iterator().next());
            results.put(rid, new StoredResult(elements, L, geo, rs, cs));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("elements", elements);
        out.put("L", L);
        out.put("nSites", geo.nSites());
        out.put("warnings", warnings);
        out.put("series", series);
        out.put("pick", pick);
        out.put("swapRate", swapRate);
        out.put("resultId", rid);
        return out;
    }

    private void handleResultBlock(HttpExchange ex) throws IOException {
        try {
            StoredResult sr = results.get(query(ex, "id"));
            if (sr == null) throw new IllegalArgumentException("Result no longer available on the server; run again.");
            String rep = query(ex, "rep");
            int k = rep == null ? 0 : Integer.parseInt(rep);
            if (k < 0 || k >= sr.results().size()) throw new IllegalArgumentException("Bad replica index " + k);
            String block = query(ex, "block");
            MCResult r = sr.results().get(k);
            LatticeConfig cfg = sr.configs().get(k);
            List<Vector3D> positions = sr.geo().getPositions();
            Map<String, Object> out;
            switch (block == null ? "" : block) {
                case "order" -> out = orderBlock(sr.elements(), sr.geo(), r, cfg);
                case "structure" -> {
                    out = new LinkedHashMap<>();
                    out.put("supercell", exportSupercell(positions, cfg, sr.L(), sr.elements()));
                    out.put("xyz", SupercellSnapshotExporter.toXyz(sr.geo(), cfg, sr.elements(), 3.25));
                }
                case "diffraction" -> out = Map.of("diffraction", computeDiffractionBundle(positions, cfg, sr.elements(), sr.L()));
                default -> throw new IllegalArgumentException("Unknown block: " + block);
            }
            sendJson(ex, 200, out);
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    static void validateComposition(double[] x, int K) {
        if (x.length != K) throw new IllegalArgumentException("Composition needs " + K + " values (got " + x.length + ").");
        double sum = 0;
        for (double v : x) {
            if (!(v >= 0 && v <= 1)) throw new IllegalArgumentException("Mole fractions must be between 0 and 1.");
            sum += v;
        }
        if (Math.abs(sum - 1.0) > 1e-6) throw new IllegalArgumentException("Mole fractions must sum to 1 (got " + sum + ").");
    }

    /** Seed must be a whole, non-negative number (a fractional or negative seed would be silently altered). */
    static long readSeed(JsonNode req, long dflt) {
        if (!req.has("seed") || req.get("seed").isNull()) return dflt;
        JsonNode n = req.get("seed");
        if (!n.isIntegralNumber() || n.asLong() < 0)
            throw new IllegalArgumentException("Seed must be a whole number of at least 0 (got " + n.asText() + ").");
        return n.asLong();
    }

    static void validateTemperatures(double[] t) {
        if (t.length < 2) throw new IllegalArgumentException("REMC needs at least 2 temperatures.");
        for (double v : t) if (!(v >= 50 && v <= 10000)) throw new IllegalArgumentException("Temperatures must be between 50 and 10000 K (got " + v + ").");
        double[] sorted = t.clone();
        java.util.Arrays.sort(sorted);
        for (int i = 1; i < sorted.length; i++)
            if (sorted[i] == sorted[i - 1]) throw new IllegalArgumentException("Temperatures must be distinct (" + sorted[i] + " K appears twice).");
    }

    // ------------------------------------------------------------------
    // Convergence checks (data-driven; added to the result's warnings)
    // ------------------------------------------------------------------

    static final double DRIFT_Z_LIMIT = 4.0;
    static final int    MIN_N_EFF = 20;

    /**
     * Drift statistic for the averaging series: |mean(first half) - mean(second half)| in units of
     * the standard error of that difference, with the error inflated by the integrated
     * autocorrelation time. Large values mean the energy was still relaxing while being averaged.
     */
    static double driftZ(double[] x, double tauInt) {
        int n = x.length, h = n / 2;
        if (h < 4) return 0.0;
        double m1 = 0, m2 = 0;
        for (int i = 0; i < h; i++) { m1 += x[i]; m2 += x[n - h + i]; }
        m1 /= h; m2 /= h;
        double mean = 0; for (double v : x) mean += v; mean /= n;
        double s2 = 0; for (double v : x) s2 += (v - mean) * (v - mean); s2 /= (n - 1);
        if (!(s2 > 0)) return 0.0;
        double g = 2.0 * Math.max(0.5, Double.isFinite(tauInt) ? tauInt : 0.5);
        return Math.abs(m1 - m2) / Math.sqrt(2.0 * s2 * g / h);
    }

    /** Plain-language note when the ECIs' linear a + b·T form is being extrapolated at some of the temperatures. */
    static void addExtrapolationWarning(List<String> warnings, org.ce.model.hamiltonian.CECEntry cec, double[] temps) {
        List<Double> hot = new ArrayList<>();
        for (double t : temps) if (CECEvaluator.linearExtrapolationLikely(cec, t)) hot.add(t);
        if (!hot.isEmpty())
            warnings.add("Temperature-dependent ECIs (a + b·T) are extrapolated linearly at " + tList(hot)
                    + " — high-T energies and S, G may be distorted.");
    }

    private static String tList(List<Double> ts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ts.size(); i++) sb.append(i > 0 ? ", " : "").append(Math.round(ts.get(i)));
        return sb + " K";
    }

    static void addConvergenceWarnings(List<String> warnings, List<MCResult> results,
                                       List<TimeSeriesAnalyzer.StatsSummary> stats) {
        List<Double> drifting = new ArrayList<>(), fewSamples = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            var r = results.get(i); var st = stats.get(i);
            double[] h = r.getSeriesHmix();
            if (h != null && driftZ(h, st.tauInt()) > DRIFT_Z_LIMIT) drifting.add(r.getTemperature());
            if (st.nEff() < MIN_N_EFF) fewSamples.add(r.getTemperature());
        }
        if (!drifting.isEmpty())
            warnings.add("Energy still drifting during averaging at " + tList(drifting) + " — probably not equilibrated. Increase equilibration sweeps.");
        if (!fewSamples.isEmpty())
            warnings.add("Few independent samples (N_eff < " + MIN_N_EFF + ") at " + tList(fewSamples) + " — error bars are unreliable. Increase averaging sweeps.");
    }

    private Map<String, Object> assemblePayload(
            List<Vector3D> positions, List<String> elements, int L, LatticeConfig finalCfg,
            MCResult r, MCSGeometry geo, double H, double S, double G,
            TimeSeriesAnalyzer.StatsSummary stats, double swapRate, double[] effMu,
            List<Map<String, Object>> series, List<String> warnings, String mode) {

        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("enthalpy", H);
        kpi.put("entropy", S);
        kpi.put("gibbsEnergy", G);
        kpi.put("heatCapacity", stats.heatCapacity());
        kpi.put("stdEnthalpy", stats.stdHmixPerSite());
        kpi.put("tauInt", stats.tauInt());
        kpi.put("nEff", stats.nEff());
        kpi.put("acceptRate", r.getAcceptRate());
        kpi.put("swapRate", swapRate);
        if (effMu != null) kpi.put("effectiveDeltaMu", effMu);

        Map<String, Object> order = orderBlock(elements, geo, r, finalCfg);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", mode);
        payload.put("elements", elements);
        payload.put("T", r.getTemperature());
        payload.put("L", L);
        payload.put("warnings", warnings);
        payload.put("kpi", kpi);
        payload.putAll(order);
        payload.put("series", series);
        payload.put("supercell", exportSupercell(positions, finalCfg, L, elements));
        payload.put("diffraction", computeDiffractionBundle(positions, finalCfg, elements, L));
        payload.put("xyz", SupercellSnapshotExporter.toXyz(geo, finalCfg, elements, 3.25));
        return payload;
    }

    private Map<String, Object> computeDiffractionBundle(
            List<Vector3D> positions, LatticeConfig cfg, List<String> elements, int L) {
        int K = elements.size();
        double[] fX = new double[K];
        double[] bN = new double[K];
        for (int i = 0; i < K; i++) {
            String sym = elements.get(i);
            fX[i] = XRAY_Z.getOrDefault(sym, 20.0 + i * 5.0);
            bN[i] = NEUTRON_B.containsKey(sym) ? NEUTRON_B.get(sym)[0] : 5.0;
        }
        int gridN = 25;
        double[][] sliceX = DiffuseScatteringCalculator.slice2D(
                positions, cfg, fX, new double[]{0, 0, 0}, new double[]{1.5, 0, 0}, new double[]{0, 0, 1.5}, gridN, gridN);
        double[][] sliceN = DiffuseScatteringCalculator.slice2D(
                positions, cfg, bN, new double[]{0, 0, 0}, new double[]{1.5, 0, 0}, new double[]{0, 0, 1.5}, gridN, gridN);
        double iXrayH = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0, 0, 1, fX);
        double iNeutH = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0, 0, 1, bN);
        double iNeutOff = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0, 0, 0.5, bN);
        double[][] sH = DiffuseScatteringCalculator.partialStructureFactor(positions, cfg, 0, 0, 1);

        // Powder Debye curve (1NN)
        double[] x = cfg.composition();
        double[][][] alpha1 = new double[1][K][K];
        for (var p : compute1nnPairSro(positions, cfg, L)) {
            int i = (int) p.get("i"), j = (int) p.get("j");
            double a = (double) p.get("alpha");
            alpha1[0][i][j] = a;
            alpha1[0][j][i] = a;
        }
        double[] q = new double[60];
        for (int i = 0; i < q.length; i++) q[i] = 0.2 + 7.8 * i / (q.length - 1);
        double[] pNeut = DiffuseScatteringCalculator.powderIntensity(q, x, bN, new double[]{2.75}, new int[]{8}, alpha1);
        double[] pXray = DiffuseScatteringCalculator.powderIntensity(q, x, fX, new double[]{2.75}, new int[]{8}, alpha1);
        double[] laueN = DiffuseScatteringCalculator.powderIntensity(q, x, bN, new double[]{2.75}, new int[]{8}, new double[1][K][K]);
        double[] laueX = DiffuseScatteringCalculator.powderIntensity(q, x, fX, new double[]{2.75}, new int[]{8}, new double[1][K][K]);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("gridN", gridN);
        out.put("hRange", new double[]{-1.5, 1.5});
        out.put("h0lXray", sliceX);
        out.put("h0lNeutron", sliceN);
        out.put("iXrayH", iXrayH);
        out.put("iNeutH", iNeutH);
        out.put("iNeutOff", iNeutOff);
        out.put("sH", sH);
        out.put("q", q);
        out.put("powderNeutron", pNeut);
        out.put("powderXray", pXray);
        out.put("laueNeutron", laueN[0]);
        out.put("laueXray", laueX[0]);
        return out;
    }

    private ModelSession buildCvcfSession(JsonNode req, List<String> warnings) throws Exception {
        var builder = new ModelSession.Builder(ctx.getHamiltonianStore());
        if (req.has("inlineCec") && !req.get("inlineCec").isNull()) {
            CECEntry cec = MAPPER.treeToValue(req.get("inlineCec"), CECEntry.class);
            String st = cec.structurePhase != null ? cec.structurePhase : "BCC_A2";
            String mod = cec.model != null ? cec.model : "T";
            if (mod.endsWith("_CVCF")) mod = mod.substring(0, mod.length() - 5);
            if (cec.hasTemperatureDependentTerms()) {
                warnings.add("Uploaded CEC contains temperature-dependent (b != 0) terms.");
            }
            return builder.build(new SystemId(cec.elements, st, mod), EngineConfig.MCS, cec, null);
        }
        // Preferred: name the elements; CECs come from the database that covers them.
        String elementsReq = text(req, "elements", null);
        if (elementsReq != null && !elementsReq.isBlank()) {
            return builder.build(new SystemId(elementsReq.trim(), text(req, "structure", "BCC_A2"), text(req, "model", "T")),
                    EngineConfig.MCS, null);
        }
        String sysId = text(req, "systemId", "Nb-Ti-V-Zr_BCC_A2_T_CVCF");
        if (sysId.endsWith("_CVCF")) sysId = sysId.substring(0, sysId.length() - 5);
        String[] parts = sysId.split("_");
        String elems = parts[0];
        String struct = parts.length >= 3 ? parts[1] + "_" + parts[2] : "BCC_A2";
        String mod = parts.length >= 4 ? parts[3] : "T";
        return builder.build(new SystemId(elems, struct, mod), EngineConfig.MCS, null);
    }


    private static Map<String, Object> exportSupercell(
            List<Vector3D> positions, LatticeConfig cfg, int L, List<String> elements) {
        int N = cfg.getN();
        List<double[]> atoms = new ArrayList<>(N);
        for (int i = 0; i < N; i++) {
            Vector3D p = positions.get(i);
            atoms.add(new double[]{p.getX(), p.getY(), p.getZ(), cfg.getOccupation(i)});
        }
        return Map.of("L", L, "elements", elements, "atoms", atoms);
    }

    private static String exportXyzDirect(List<Vector3D> pos, LatticeConfig cfg, List<String> elems, double a0) {
        StringBuilder sb = new StringBuilder();
        sb.append(cfg.getN()).append('\n');
        sb.append("Lattice=\"").append(a0).append(" 0 0 0 ").append(a0).append(" 0 0 0 ").append(a0).append("\"\n");
        for (int i = 0; i < cfg.getN(); i++) {
            Vector3D p = pos.get(i);
            sb.append(elems.get(cfg.getOccupation(i))).append(' ')
              .append(String.format(Locale.ROOT, "%.6f %.6f %.6f%n", p.getX() * a0, p.getY() * a0, p.getZ() * a0));
        }
        return sb.toString();
    }

    private static double vijSweep(PairInteractionModel model, LatticeConfig cfg, double curE, double invRT, Random rng) {
        int N = cfg.getN();
        for (int m = 0; m < N; m++) {
            int i = rng.nextInt(N), j = rng.nextInt(N);
            int si = cfg.getOccupation(i), sj = cfg.getOccupation(j);
            if (si == sj) continue;
            double dE = model.deltaEExchange(cfg, i, j);
            if (dE <= 0.0 || rng.nextDouble() < Math.exp(-dE * invRT)) {
                cfg.setOccupation(i, sj);
                cfg.setOccupation(j, si);
                curE += dE;
            }
        }
        return curE;
    }

    private static List<Vector3D> buildBccPositions(int L) {
        List<Vector3D> pos = new ArrayList<>(2 * L * L * L);
        for (int x = 0; x < L; x++)
            for (int y = 0; y < L; y++)
                for (int z = 0; z < L; z++) {
                    pos.add(new Vector3D(x, y, z));
                    pos.add(new Vector3D(x + 0.5, y + 0.5, z + 0.5));
                }
        return pos;
    }

    private static double[] b2EtaFromPositions(List<Vector3D> pos, LatticeConfig cfg) {
        int K = cfg.getNumComp();
        int[][] c = new int[2][K];
        int[] n = new int[2];
        for (int i = 0; i < cfg.getN(); i++) {
            int sub = Math.abs(pos.get(i).getX() - Math.rint(pos.get(i).getX())) > 0.25 ? 1 : 0;
            c[sub][cfg.getOccupation(i)]++;
            n[sub]++;
        }
        double[] eta = new double[K];
        for (int k = 0; k < K; k++) eta[k] = Math.abs((double) c[0][k] / n[0] - (double) c[1][k] / n[1]);
        return eta;
    }

    private static List<Map<String, Object>> compute1nnPairSro(List<Vector3D> pos, LatticeConfig cfg, int L) {
        int K = cfg.getNumComp(), N = cfg.getN(), M = 2 * L;
        Map<Long, Integer> idx = new LinkedHashMap<>(N * 2);
        int[] ux = new int[N], uy = new int[N], uz = new int[N];
        for (int i = 0; i < N; i++) {
            ux[i] = Math.floorMod((int) Math.rint(2 * pos.get(i).getX()), M);
            uy[i] = Math.floorMod((int) Math.rint(2 * pos.get(i).getY()), M);
            uz[i] = Math.floorMod((int) Math.rint(2 * pos.get(i).getZ()), M);
            idx.put(((long) ux[i] * M + uy[i]) * M + uz[i], i);
        }
        long[][] counts = new long[K][K];
        int[] occ = cfg.getRawOcc();
        for (int i = 0; i < N; i++) {
            for (int dx : new int[]{-1, 1})
                for (int dy : new int[]{-1, 1})
                    for (int dz : new int[]{-1, 1}) {
                        long key = ((long) Math.floorMod(ux[i] + dx, M) * M + Math.floorMod(uy[i] + dy, M)) * M
                                + Math.floorMod(uz[i] + dz, M);
                        counts[occ[i]][occ[idx.get(key)]]++;
                    }
        }
        double total = 8.0 * N;
        double[] x = cfg.composition();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < K; i++) {
            for (int j = i + 1; j < K; j++) {
                double p = (counts[i][j] + counts[j][i]) / (2.0 * total);
                double ref = x[i] * x[j];
                double alpha = ref > 0.0 ? 1.0 - p / ref : Double.NaN;
                out.add(Map.of("i", i, "j", j, "probability", p, "reference", ref, "alpha", alpha));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Async jobs: POST /api/job/start?kind=..  GET /api/job/events?id=..  POST /api/job/cancel?id=..
    // ------------------------------------------------------------------

    /** One running computation. Events are kept so a late/reconnecting SSE client replays them. */
    static final class Job {
        final String id;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final List<String> events = new ArrayList<>();
        private boolean done = false;
        private long lastEmit = 0L;

        /** True for UI jobs: return only light data plus a result id; heavy blocks are fetched on demand. */
        volatile boolean lite = false;
        private int traceN = 0;
        private final List<String> traceBuf = new ArrayList<>();
        private long lastTraceFlush = 0L;

        Job(String id) { this.id = id; }

        /** Announce the live energy trace: replica temperatures, equilibration length, total steps, x label. */
        void traceInit(double[] temps, int nEq, int total, String xLabel, int nSites) {
            traceN = nSites;
            try {
                push(MAPPER.writeValueAsString(Map.of("type", "trace_init", "temps", temps,
                        "nEq", nEq, "total", total, "xLabel", xLabel)));
            } catch (Exception ignored) { }
        }

        /** One trace point: energy per site (J/mol) of every replica at this step. Batched to ~10 events/s. */
        void tracePoint(int step, boolean eq, double[] e) {
            StringBuilder sb = new StringBuilder().append('[').append(step).append(',').append(eq ? 1 : 0).append(",[");
            for (int i = 0; i < e.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(Double.isFinite(e[i]) ? Double.toString(e[i]) : "null");
            }
            sb.append("]]");
            long now = System.currentTimeMillis();
            boolean flush;
            synchronized (this) {
                traceBuf.add(sb.toString());
                flush = now - lastTraceFlush >= 100 || traceBuf.size() >= 200;
            }
            if (flush) flushTrace();
        }

        void flushTrace() {
            String json;
            synchronized (this) {
                if (traceBuf.isEmpty()) return;
                json = "{\"type\":\"trace\",\"pts\":[" + String.join(",", traceBuf) + "]}";
                traceBuf.clear();
                lastTraceFlush = System.currentTimeMillis();
            }
            push(json);
        }

        boolean isCancelled() { return cancelled.get(); }
        void check() { if (cancelled.get()) throw new CancellationException("Cancelled"); }

        synchronized void push(String json) { events.add(json); notifyAll(); }
        void finish(String json) { flushTrace(); finishNow(json); }
        private synchronized void finishNow(String json) { events.add(json); done = true; notifyAll(); }

        /** frac in [0,1], or -1 for indeterminate. Throttled to ~12 events/s. */
        void progress(String msg, double frac) {
            long now = System.currentTimeMillis();
            synchronized (this) {
                if (frac < 1.0 && now - lastEmit < 80) return;
                lastEmit = now;
            }
            try {
                push(MAPPER.writeValueAsString(Map.of("type", "progress", "msg", msg, "frac", frac)));
            } catch (Exception ignored) { }
        }

        /** Map core ProgressEvents (REMC sweeps, scan points) onto [lo,hi] of overall progress. */
        Consumer<org.ce.model.ProgressEvent> sink(double lo, double hi, String label) {
            return ev -> {
                check();
                if (ev instanceof org.ce.model.ProgressEvent.ReplicaEnergies re) {
                    tracePoint(re.round, re.equilibration, re.energyPerSite);
                    progress(label + " — round " + re.round + " / " + re.totalRounds
                            + (re.equilibration ? " (equilibrating)" : " (averaging)"),
                            lo + (hi - lo) * 0.95 * re.round / re.totalRounds);
                } else if (ev instanceof org.ce.model.ProgressEvent.McSweep m && m.totalSteps > 0) {
                    progress(label + " — round " + m.step + " / " + m.totalSteps
                            + (m.equilibration ? " (equilibrating)" : " (averaging)"),
                            lo + (hi - lo) * 0.9 * m.step / m.totalSteps);
                } else if (ev instanceof org.ce.model.ProgressEvent.ScanPoint sp && sp.total > 0) {
                    progress(label + " — point " + (sp.index + 1) + " / " + sp.total,
                            lo + (hi - lo) * (sp.index + 1.0) / sp.total);
                }
            };
        }

        /** Listener for single-temperature MC runs (step is cumulative over both phases). */
        Consumer<org.ce.model.mcs.MetropolisMC.MCSUpdate> mcListener(int nEquil, int nAvg) {
            int total = Math.max(1, nEquil + nAvg);
            return u -> {
                check();
                boolean eq = u.getPhase() == org.ce.model.mcs.MetropolisMC.MCSUpdate.Phase.EQUILIBRATION;
                if (traceN > 0) tracePoint(u.getStep(), eq, new double[]{u.getE_total() / traceN});
                progress((eq ? "Equilibrating" : "Averaging") + " — sweep " + u.getStep() + " / " + total
                        + String.format(Locale.ROOT, "  (accept %.1f%%)", 100 * u.getAcceptanceRate()),
                        Math.min(0.99, (double) u.getStep() / total));
            };
        }
    }

    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    private void handleJobStart(HttpExchange ex) throws IOException {
        try {
            String kind = query(ex, "kind");
            JsonNode req = MAPPER.readTree(ex.getRequestBody());
            Job job = new Job(java.util.UUID.randomUUID().toString());
            job.lite = true;
            if (jobs.size() > 40) jobs.values().removeIf(j -> j.done);
            jobs.put(job.id, job);
            Thread.ofVirtual().start(() -> {
                try {
                    Map<String, Object> out = switch (kind == null ? "" : kind) {
                        case "cvcf" -> computeCvcf(req, job);
                        case "vij" -> computeVij(req, job);
                        default -> throw new IllegalArgumentException("Unknown job kind: " + kind);
                    };
                    job.finish("{\"type\":\"result\",\"data\":" + MAPPER.writeValueAsString(out) + "}");
                } catch (CancellationException ce) {
                    job.finish("{\"type\":\"cancelled\"}");
                } catch (Throwable t) {
                    Throwable r = t;
                    while (r instanceof java.lang.reflect.InvocationTargetException && r.getCause() != null) r = r.getCause();
                    if (r instanceof CancellationException || job.isCancelled()) { job.finish("{\"type\":\"cancelled\"}"); return; }
                    String msg = r.getMessage() != null ? r.getMessage() : r.getClass().getSimpleName();
                    try { job.finish(MAPPER.writeValueAsString(Map.of("type", "error", "message", msg))); }
                    catch (Exception ignored) { job.finish("{\"type\":\"error\",\"message\":\"failed\"}"); }
                }
            });
            sendJson(ex, 200, Map.of("id", job.id));
        } catch (Exception e) {
            sendError(ex, e);
        }
    }

    private void handleJobCancel(HttpExchange ex) throws IOException {
        Job job = jobs.get(query(ex, "id"));
        if (job != null) job.cancelled.set(true);
        sendJson(ex, 200, Map.of("ok", job != null));
    }

    private void handleJobEvents(HttpExchange ex) throws IOException {
        Job job = jobs.get(query(ex, "id"));
        if (job == null) { sendText(ex, 404, "text/plain", "unknown job"); return; }
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, 0);
        int idx = 0;
        try (var out = ex.getResponseBody()) {
            while (true) {
                String next = null;
                boolean finished = false;
                synchronized (job) {
                    while (idx >= job.events.size() && !job.done) {
                        try { job.wait(2000); } catch (InterruptedException ie) { return; }
                        if (idx >= job.events.size() && !job.done) { next = ""; break; } // keep-alive
                    }
                    if (next == null && idx < job.events.size()) next = job.events.get(idx++);
                    finished = job.done && idx >= job.events.size();
                }
                if (next != null) out.write((next.isEmpty() ? ": keep-alive\n\n" : "data: " + next + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (finished && next != null && !next.isEmpty()) { jobs.remove(job.id); return; }
                if (finished && next == null) { jobs.remove(job.id); return; }
            }
        } catch (IOException clientGone) {
            // Browser closed/reloaded: nobody can receive the result, so stop the job (no orphans).
            job.cancelled.set(true);
        }
    }

    /** Server-side limits (mirror the UI's input ranges) so bad values never reach the engines. */
    static void validateRun(int L, double T, int nEquil, int nAvg) {
        if (L < 2 || L > 12) throw new IllegalArgumentException("L must be between 2 and 12 (got " + L + ").");
        if (!(T >= 50 && T <= 10000)) throw new IllegalArgumentException("T must be between 50 and 10000 K (got " + T + ").");
        if (nEquil < 10 || nEquil > 5000) throw new IllegalArgumentException("Equilibration sweeps must be between 10 and 5000 (got " + nEquil + ").");
        if (nAvg < 10 || nAvg > 5000) throw new IllegalArgumentException("Averaging sweeps must be between 10 and 5000 (got " + nAvg + ").");
    }

    private static String query(HttpExchange ex, String key) {
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) return null;
        for (String kv : q.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(key)) return java.net.URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // JSON utilities
    // ------------------------------------------------------------------

    private static void sendJson(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(body);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void sendText(HttpExchange ex, int status, String type, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void sendError(HttpExchange ex, Exception e) throws IOException {
        String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        sendJson(ex, 400, Map.of("error", msg));
    }

    private static String text(JsonNode n, String k, String def) {
        return n != null && n.has(k) && !n.get(k).isNull() ? n.get(k).asText() : def;
    }
    private static int intVal(JsonNode n, String k, int def) {
        return n != null && n.has(k) && !n.get(k).isNull() ? n.get(k).asInt() : def;
    }
    private static double dblVal(JsonNode n, String k, double def) {
        return n != null && n.has(k) && !n.get(k).isNull() ? n.get(k).asDouble() : def;
    }
    private static double[] equiatomic(int K) {
        double[] x = new double[K];
        Arrays.fill(x, 1.0 / K);
        return x;
    }
    private static double[] readDoubleArray(JsonNode n, String k, double[] def) {
        if (n == null || !n.has(k) || !n.get(k).isArray() || n.get(k).isEmpty()) return def;
        double[] arr = new double[n.get(k).size()];
        for (int i = 0; i < arr.length; i++) arr[i] = n.get(k).get(i).asDouble();
        return arr;
    }
    private static List<String> readStringList(JsonNode n, String k, List<String> def) {
        if (n == null || !n.has(k) || !n.get(k).isArray() || n.get(k).isEmpty()) return def;
        List<String> out = new ArrayList<>();
        n.get(k).forEach(node -> out.add(node.asText()));
        return out;
    }
}
