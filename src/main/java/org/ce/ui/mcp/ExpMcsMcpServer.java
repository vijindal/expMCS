package org.ce.ui.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.ce.ExpMcsContext;
import org.ce.calculation.CalculationDescriptor.Property;
import org.ce.calculation.workflow.CalculationService;
import org.ce.calculation.workflow.QuaternarySquareScan;
import org.ce.calculation.workflow.TernaryGridScan;
import org.ce.calculation.workflow.thermo.ThermodynamicIntegrator;
import org.ce.calculation.workflow.thermo.TimeSeriesAnalyzer;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.PhysicsConstants;
import org.ce.model.ThermodynamicResult;
import org.ce.model.cluster.ClusterPrimitives.Vector3D;
import org.ce.model.hamiltonian.CECEntry;
import org.ce.model.hamiltonian.CECEvaluator;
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
import org.ce.model.storage.Workspace.SystemId;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Zero-dependency Model Context Protocol (MCP) server over stdio (JSON-RPC 2.0)
 * exposing {@code expMCS} enhanced Monte Carlo simulations, SRO/percolation analysis,
 * composition scans, and synthetic diffuse scattering to AI agents.
 *
 * <p>All non-protocol output ({@code System.out} and JUL logs) is redirected to
 * {@code System.err} so the JSON-RPC stdio transport stays strictly clean.</p>
 *
 * <p>Run via {@code ./gradlew runMcp -q --console=plain}.</p>
 */
public final class ExpMcsMcpServer {

    private static final String PROTOCOL_VERSION = "2024-11-05";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Map<String, Double> NEUTRON_B = Map.of(
            "Al", 3.449, "Ti", -3.438, "V", -0.3824, "Nb", 7.054,
            "Zr", 7.16, "Mo", 6.715, "Ta", 6.91, "Cr", 3.635);
    private static final Map<String, Double> XRAY_Z = Map.of(
            "Al", 13.0, "Ti", 22.0, "V", 23.0, "Cr", 24.0,
            "Zr", 40.0, "Nb", 41.0, "Mo", 42.0, "Ta", 73.0);

    private final ExpMcsContext ctx;

    public ExpMcsMcpServer() {
        this.ctx = new ExpMcsContext();
        this.ctx.setLogSink(msg -> System.err.println(msg));
    }

    public static void main(String[] args) throws IOException {
        // Reserve real stdout exclusively for JSON-RPC frames.
        PrintStream rpcOut = System.out;
        System.setOut(System.err);
        new ExpMcsMcpServer().serve(System.in, rpcOut);
    }

    /** Runs the newline-delimited JSON-RPC 2.0 loop until EOF. */
    public void serve(InputStream in, OutputStream out) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            JsonNode msg;
            try {
                msg = MAPPER.readTree(line);
            } catch (Exception e) {
                writeJson(writer, rpcError(null, -32700, "Parse error: " + e.getMessage()));
                continue;
            }
            // Notifications have no "id" and expect no reply.
            if (!msg.has("id") || msg.get("id").isNull()) continue;
            JsonNode id = msg.get("id");
            String method = msg.has("method") ? msg.get("method").asText() : "";
            JsonNode params = msg.has("params") ? msg.get("params") : MAPPER.createObjectNode();

            try {
                Object result = dispatch(method, params);
                writeJson(writer, rpcResult(id, result));
            } catch (IllegalArgumentException e) {
                writeJson(writer, rpcError(id, -32602, e.getMessage()));
            } catch (UnsupportedOperationException e) {
                writeJson(writer, rpcError(id, -32601, e.getMessage()));
            } catch (Exception e) {
                writeJson(writer, rpcError(id, -32603, e.getMessage() != null ? e.getMessage() : e.toString()));
            }
        }
    }

    private Object dispatch(String method, JsonNode params) throws Exception {
        return switch (method) {
            case "initialize" -> Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "capabilities", Map.of("tools", Map.of()),
                    "serverInfo", Map.of("name", "expmcs", "version", "1.0.0"),
                    "instructions",
                            "expMCS runs local, deterministic BCC lattice Monte Carlo simulations (CVCF Cluster Expansion and static 6-shell pairwise V_ij). "
                            + "Recommended workflow: (1) call list_systems first to discover available IDs and check hasTempTerms; "
                            + "(2) for unbiased thermodynamic integration when hasTempTerms=true, pass tempPolicy=\"STATIC_A_ONLY\" or avoid b!=0 terms (STRICT_STATIC); "
                            + "(3) use run_cvcf_mc for thermodynamics, Sokal/jackknife stats, 1NN/2NN SRO, C-matrix multipoint SRO, percolation, and H=(0,0,1) diffraction contrast; "
                            + "(4) use run_pair_vij_mc for static BraWl *_V_ijs.txt Hamiltonians (default Rydberg/atom, L>=5 for 6 shells). "
                            + "Keep L=4..6 and modest sweep counts for interactive calls; quaternary REMC is significantly slower than binary runs.");
            case "ping" -> Map.of();
            case "tools/list" -> Map.of("tools", toolDefinitions());
            case "tools/call" -> callTool(params);
            default -> throw new UnsupportedOperationException("Unknown method: " + method);
        };
    }

    private Map<String, Object> callTool(JsonNode params) {
        String name = text(params, "name", "");
        JsonNode args = params.has("arguments") ? params.get("arguments") : MAPPER.createObjectNode();
        try {
            Object data = switch (name) {
                case "list_systems" -> toolListSystems();
                case "view_hamiltonian" -> toolViewHamiltonian(args);
                case "identify_clusters" -> toolIdentifyClusters(args);
                case "run_cvcf_mc" -> toolRunCvcf(args);
                case "run_pair_vij_mc" -> toolRunVij(args);
                case "analyze_cluster_percolation" -> toolClusterPercolation(args);
                case "scan_ternary" -> toolScanTernary(args);
                case "scan_quaternary_square" -> toolScanSquare(args);
                default -> throw new IllegalArgumentException("Unknown tool: " + name);
            };
            String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(data);
            return Map.of("content", List.of(Map.of("type", "text", "text", json)), "isError", false);
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return Map.of("content", List.of(Map.of("type", "text", "text", "Error: " + msg)), "isError", true);
        }
    }

    // ------------------------------------------------------------------
    // Tool implementations
    // ------------------------------------------------------------------

    private Map<String, Object> toolListSystems() throws IOException {
        List<Map<String, Object>> list = new ArrayList<>();
        Path hamDir = ctx.getWorkspace().hamiltonianDir("_").getParent();
        if (Files.isDirectory(hamDir)) {
            try (Stream<Path> dirs = Files.list(hamDir)) {
                for (Path d : dirs.filter(Files::isDirectory).sorted().toList()) {
                    String id = d.getFileName().toString();
                    if (!id.endsWith("_CVCF")) continue;
                    Path file = d.resolve("hamiltonian.json");
                    if (!Files.exists(file)) continue;
                    CECEntry entry = MAPPER.readValue(file.toFile(), CECEntry.class);
                    if (!"BCC_A2".equalsIgnoreCase(entry.structurePhase)) continue;
                    list.add(Map.of(
                            "id", id,
                            "elements", entry.elements,
                            "numComp", entry.elements.split("-").length,
                            "hasTempTerms", entry.hasTemperatureDependentTerms()));
                }
            }
        }
        return Map.of("cvcfSystems", list);
    }

    private Map<String, Object> toolRunCvcf(JsonNode req) throws Exception {
        String mode = text(req, "mode", "remc_exact").toLowerCase(Locale.ROOT);
        int L = intVal(req, "L", 4);
        int nEquil = intVal(req, "nEquil", 60);
        int nAvg = intVal(req, "nAvg", 120);
        long seed = req.has("seed") ? req.get("seed").asLong() : 42L;
        double T = dblVal(req, "T", 1273.0);
        double kappa = dblVal(req, "kappa", 0.0);
        String policy = text(req, "tempPolicy", "ALLOW_LINEAR").toUpperCase(Locale.ROOT);
        CECEvaluator.TempTermPolicy.valueOf(policy); // validate

        List<String> warnings = new ArrayList<>();
        ModelSession session = buildCvcfSession(req, warnings);
        List<String> elements = session.elements();
        int K = elements.size();
        double[] comp = readDoubleArray(req, "composition", equiatomic(K));
        double[] deltaMu = readDoubleArray(req, "deltaMu", new double[K]);
        MCSGeometry geo = MCSGeometry.build(session, L, null);

        String prevProp = System.getProperty("expmcs.tempEciPolicy");
        System.setProperty("expmcs.tempEciPolicy", policy);
        try {
            if (mode.startsWith("remc")) {
                SwapCriterion crit = mode.equals("remc_naive")
                        ? SwapCriterion.NAIVE_STATIC : SwapCriterion.EXACT_T_DEPENDENT;
                double[] temps = readDoubleArray(req, "temperatures",
                        new double[]{Math.max(500.0, T * 0.7), T, T * 1.4, T * 2.2});
                int spe = Math.max(1, intVal(req, "sweepsPerExchange", 2));
                int eqR = Math.max(5, nEquil / spe);
                int avR = Math.max(10, nAvg / spe);
                if (session.cecEntry.hasTemperatureDependentTerms()) {
                    warnings.add("CEC has b != 0: TI uses E(T)=a+b*T unless tempPolicy=STATIC_A_ONLY.");
                }
                var remc = new ReplicaExchangeEngine(geo, PhysicsConstants.R_GAS, crit)
                        .run(session, temps, comp, eqR, avR, spe, seed, () -> false);

                List<ThermodynamicResult> pts = new ArrayList<>();
                for (var out : remc.replicas()) {
                    var r = out.result();
                    var st = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(r, PhysicsConstants.R_GAS);
                    pts.add(new ThermodynamicResult(r.getTemperature(), comp, Double.NaN, r.getHmixPerSite(),
                            Double.NaN, st.stdHmixPerSite(), st.heatCapacity(), null, r.getAvgCFs(), st.stdCFs()));
                }
                List<ThermodynamicResult> ti = ThermodynamicIntegrator.integrateTemperatureScan(pts);
                int pick = 0;
                double bestD = Double.POSITIVE_INFINITY;
                List<Map<String, Object>> series = new ArrayList<>();
                for (int i = 0; i < ti.size(); i++) {
                    var tr = ti.get(i);
                    double d = Math.abs(tr.temperature - T);
                    if (d < bestD) { bestD = d; pick = i; }
                    series.add(Map.of(
                            "T", tr.temperature, "H", tr.enthalpy, "S", tr.entropy,
                            "G", tr.gibbsEnergy, "Cv", tr.heatCapacity,
                            "acceptRate", remc.replicas().get(i).result().getAcceptRate()));
                }
                var chosenOut = remc.replicas().get(pick);
                var chosenTi = ti.get(pick);
                var stats = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(chosenOut.result(), PhysicsConstants.R_GAS);
                return summarizeCvcf(geo, elements, chosenOut.finalConfig(), chosenOut.result(),
                        chosenTi.enthalpy, chosenTi.entropy, chosenTi.gibbsEnergy,
                        stats, remc.swapAcceptanceRate(), null, series, warnings, crit.name());
            } else if (mode.equals("sgmc") || mode.equals("vcsgc")) {
                MCSRunner runner = MCSRunner.forTemperature(geo, session, T, null);
                double effKappa = mode.equals("vcsgc") ? Math.max(0.0, kappa) : 0.0;
                var eng = new SemiGrandCanonicalEngine(geo, deltaMu, effKappa, comp);
                var spec = new McSimulationEngine.SimulationSpec(
                        comp, nEquil, nAvg, seed, true, null, null, null, () -> false);
                var out = eng.run(runner, spec);
                var r = out.result();
                var stats = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(r, PhysicsConstants.R_GAS);
                double[] effMu = effKappa > 0.0 ? eng.effectiveDeltaMu(r.getComposition()) : deltaMu;
                return summarizeCvcf(geo, elements, out.finalConfig(), r,
                        r.getHmixPerSite(), Double.NaN, Double.NaN,
                        stats, Double.NaN, effMu, List.of(), warnings, mode.toUpperCase(Locale.ROOT));
            } else {
                MCSRunner runner = MCSRunner.forTemperature(geo, session, T, null);
                var run = runner.run(comp, nEquil, nAvg, seed, null, null, () -> false);
                var stats = TimeSeriesAnalyzer.SOKAL_JACKKNIFE.analyze(run.result, PhysicsConstants.R_GAS);
                return summarizeCvcf(geo, elements, run.finalConfig, run.result,
                        run.result.getHmixPerSite(), Double.NaN, Double.NaN,
                        stats, Double.NaN, null, List.of(), warnings, "CMC");
            }
        } finally {
            if (prevProp == null) System.clearProperty("expmcs.tempEciPolicy");
            else System.setProperty("expmcs.tempEciPolicy", prevProp);
        }
    }

    private Map<String, Object> toolRunVij(JsonNode req) throws Exception {
        String vijText = text(req, "vijText", null);
        String vijPath = text(req, "vijPath", null);
        if ((vijText == null || vijText.isBlank()) && (vijPath == null || vijPath.isBlank())) {
            throw new IllegalArgumentException("Provide either vijPath or vijText");
        }
        List<String> elements = readStringList(req, "elements", List.of("Al", "Ti", "V", "Nb"));
        int K = elements.size();
        int nShells = intVal(req, "nShells", 6);
        int L = Math.max(5, intVal(req, "L", 6));
        double T = dblVal(req, "T", 800.0);
        int nEquil = intVal(req, "nEquil", 600);
        int nAvg = intVal(req, "nAvg", 400);
        long seed = req.has("seed") ? req.get("seed").asLong() : 2025L;
        double scale = dblVal(req, "unitScale", PairInteractionModel.RYDBERG_TO_J_PER_MOL);
        double[] comp = readDoubleArray(req, "composition", equiatomic(K));

        double[][][] v;
        if (vijPath != null && !vijPath.isBlank()) {
            v = PairInteractionModel.loadBrawlVij(Path.of(vijPath), K, nShells, scale);
        } else {
            Path tmp = Files.createTempFile("expmcs_mcp_vij_", ".txt");
            try {
                Files.writeString(tmp, vijText, StandardCharsets.UTF_8);
                v = PairInteractionModel.loadBrawlVij(tmp, K, nShells, scale);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }

        PairInteractionModel model = new PairInteractionModel(L, K, v);
        List<Vector3D> positions = buildBccPositions(L);
        int N = model.nSites();
        LatticeConfig cfg = new LatticeConfig(N, K);
        Random rng = new Random(seed);
        cfg.randomise(comp, rng);
        double curE = model.totalEnergy(cfg);
        double invRT = 1.0 / (PhysicsConstants.R_GAS * T);
        for (int s = 0; s < nEquil; s++) curE = vijSweep(model, cfg, curE, invRT, rng);
        double sumE = 0.0;
        for (int s = 0; s < nAvg; s++) {
            curE = vijSweep(model, cfg, curE, invRT, rng);
            sumE += curE;
        }
        double ePerAtom = sumE / ((double) nAvg * N);
        double[] eta = b2Eta(positions, cfg);
        double[] fX = scatteringArray(elements, XRAY_Z, 20.0);
        double[] bN = scatteringArray(elements, NEUTRON_B, 5.0);
        double iXrayH = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0, 0, 1, fX);
        double iNeutH = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0, 0, 1, bN);
        double iNeutOff = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0, 0, 0.5, bN);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", "VIJ_STATIC");
        out.put("elements", elements);
        out.put("T", T);
        out.put("L", L);
        out.put("energyJPerMol", ePerAtom);
        out.put("b2Lro", eta);
        out.put("sro1NN", compute1nnPairSro(positions, cfg, L));
        out.put("diffractionH001", Map.of("iXrayH", iXrayH, "iNeutronH", iNeutH, "iNeutronOff", iNeutOff));
        return out;
    }

    private Map<String, Object> toolClusterPercolation(JsonNode req) throws Exception {
        ModelSession session = buildCvcfSession(req, new ArrayList<>());
        List<String> elements = session.elements();
        int K = elements.size();
        int L = intVal(req, "L", 4);
        double T = dblVal(req, "T", 1273.0);
        int nEquil = intVal(req, "nEquil", 60);
        int nAvg = intVal(req, "nAvg", 60);
        long seed = req.has("seed") ? req.get("seed").asLong() : 42L;
        double[] comp = readDoubleArray(req, "composition", equiatomic(K));
        List<String> group = readStringList(req, "speciesGroup", List.of(elements.get(0)));

        boolean[] mask = new boolean[K];
        for (String g : group) {
            int idx = elements.indexOf(g);
            if (idx < 0) throw new IllegalArgumentException("Unknown species '" + g + "' in " + elements);
            mask[idx] = true;
        }

        MCSGeometry geo = MCSGeometry.build(session, L, null);
        var run = MCSRunner.forTemperature(geo, session, T, null).run(comp, nEquil, nAvg, seed, null, null, () -> false);
        var dist = ClusterAnalyzer.analyze1nnClusters(geo, run.finalConfig, mask);
        return Map.of(
                "elements", elements,
                "speciesGroup", group,
                "T", T,
                "totalSoluteAtoms", dist.totalSoluteAtoms(),
                "clusterCount", dist.clusterCount(),
                "largestClusterSize", dist.largestClusterSize(),
                "largestClusterFraction", dist.largestClusterFraction(),
                "weightAvgClusterSize", dist.weightAvgClusterSize(),
                "percolates", dist.percolates(),
                "sizeCounts", dist.sizeCounts());
    }

    private Map<String, Object> toolViewHamiltonian(JsonNode req) throws IOException {
        String sysId = text(req, "systemId", "");
        if (sysId.isBlank()) throw new IllegalArgumentException("systemId is required");
        if (!sysId.endsWith("_CVCF") && !ctx.getHamiltonianStore().exists(sysId)) {
            sysId = sysId + "_CVCF";
        }
        CECEntry entry = ctx.getHamiltonianStore().load(sysId);
        List<Map<String, Object>> terms = new ArrayList<>();
        if (entry.cecTerms != null) {
            for (CECEntry.CECTerm t : entry.cecTerms) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", t.name);
                m.put("a", t.a);
                m.put("b", t.b);
                if (t.numSites != null) m.put("numSites", t.numSites);
                if (t.multiplicity != null) m.put("multiplicity", t.multiplicity);
                if (t.description != null) m.put("description", t.description);
                terms.add(m);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("systemId", sysId);
        out.put("elements", entry.elements);
        out.put("structurePhase", entry.structurePhase);
        out.put("model", entry.model);
        out.put("hasTempTerms", entry.hasTemperatureDependentTerms());
        out.put("termCount", terms.size());
        out.put("cecTerms", terms);
        return out;
    }

    private Map<String, Object> toolIdentifyClusters(JsonNode req) throws Exception {
        int numComp = intVal(req, "numComp", 2);
        String structure = text(req, "structure", "BCC_A2");
        String model = text(req, "model", "T");
        var idReq = org.ce.model.cluster.ClusterIdentificationRequest.builder()
                .numComponents(numComp)
                .structurePhase(structure)
                .model(model)
                .build();
        var res = org.ce.model.cluster.ClusterCFIdentificationPipeline.runFullWorkflow(idReq, null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("structure", structure);
        out.put("model", model);
        out.put("numComp", numComp);
        out.put("tcdis", res.getTcdis());
        out.put("lc", res.getLc());
        out.put("ncf", res.getNcf());
        out.put("tcf", res.getTcf());
        out.put("cvcfSupported", org.ce.model.cluster.CvCfBasis.isSupported(structure, model, numComp));
        return out;
    }

    private Map<String, Object> toolScanTernary(JsonNode req) throws Exception {
        ModelSession session = buildCvcfSession(req, new ArrayList<>());
        double T = dblVal(req, "T", 1000.0);
        int n = Math.min(12, Math.max(3, intVal(req, "n", 5)));
        String sroPair = text(req, "sroPair", null);
        TernaryGridScan.Quantity quantity;
        if (sroPair != null && !sroPair.isBlank()) {
            String[] ab = sroPair.split("-");
            if (ab.length != 2) throw new IllegalArgumentException("sroPair must be formatted like \"Nb-Ti\"");
            quantity = new TernaryGridScan.PairSroQuantity(ab[0].trim(), ab[1].trim());
        } else {
            Property prop = Property.valueOf(text(req, "property", "ENTHALPY").toUpperCase(Locale.ROOT));
            quantity = new TernaryGridScan.PropertyQuantity(prop);
        }
        var params = new CalculationService.McsParams(
                intVal(req, "L", 4), intVal(req, "nEquil", 25), intVal(req, "nAvg", 50), 42L);
        var res = TernaryGridScan.run(ctx.getCalculationService(), session, session.elements(),
                T, quantity, n, params, null);
        List<Map<String, Object>> pts = new ArrayList<>();
        for (var p : res.points()) {
            pts.add(Map.of("fa", p.fa(), "fb", p.fb(), "fc", p.fc(),
                    "value", p.value(), "region", p.region().name()));
        }
        return Map.of("elements", res.elements(), "T", T, "quantity", quantity.label(),
                "skipped", res.skipped(), "points", pts);
    }

    private Map<String, Object> toolScanSquare(JsonNode req) throws Exception {
        ModelSession session = buildCvcfSession(req, new ArrayList<>());
        double T = dblVal(req, "T", 1273.0);
        int n = Math.min(8, Math.max(3, intVal(req, "n", 4)));
        String sroPair = text(req, "sroPair", null);
        QuaternarySquareScan.Quantity quantity;
        if (sroPair != null && !sroPair.isBlank()) {
            String[] ab = sroPair.split("-");
            if (ab.length != 2) throw new IllegalArgumentException("sroPair must be formatted like \"V-Zr\"");
            quantity = new QuaternarySquareScan.PairSroQuantity(ab[0].trim(), ab[1].trim());
        } else {
            Property prop = Property.valueOf(text(req, "property", "ENTHALPY").toUpperCase(Locale.ROOT));
            quantity = new QuaternarySquareScan.PropertyQuantity(prop);
        }
        var params = new CalculationService.McsParams(
                intVal(req, "L", 4), intVal(req, "nEquil", 20), intVal(req, "nAvg", 40), 42L);
        List<String> el = session.elements();
        List<String> sw = List.of(el.get(0), el.get(1), el.get(3), el.get(2));
        var r1 = QuaternarySquareScan.run(ctx.getCalculationService(), session, el,
                QuaternarySquareScan.Variant.STANDARD, T, quantity, n, params, null);
        var r2 = QuaternarySquareScan.run(ctx.getCalculationService(), session, sw,
                QuaternarySquareScan.Variant.STANDARD, T, quantity, n, params, null);
        return Map.of("quantity", quantity.label(), "T", T,
                "standard", squareToMap(r1), "swapped", squareToMap(r2));
    }

    // ------------------------------------------------------------------
    // Tool schemas
    // ------------------------------------------------------------------

    private static final Map<String, Object> READ_ONLY_ANNOTATIONS = Map.of(
            "readOnlyHint", true,
            "idempotentHint", true,
            "destructiveHint", false,
            "openWorldHint", false);

    private List<Map<String, Object>> toolDefinitions() {
        return List.of(
                toolDef("list_systems",
                        "List stored BCC_A2 CVCF Hamiltonians in the expMCS workspace. Call this first before run_cvcf_mc, view_hamiltonian, analyze_cluster_percolation, or scans to obtain valid systemId values and check hasTempTerms (true means b != 0 terms exist and TI requires care).",
                        Map.of(), List.of()),
                toolDef("view_hamiltonian",
                        "Inspect all ECI/CEC terms (name, a, b, numSites, multiplicity, description) and hasTempTerms flag of a stored Hamiltonian (parity with CLI 'view'). Read-only.",
                        Map.of("systemId", prop("string", "Stored Hamiltonian ID from list_systems, e.g. Nb-Ti-V-Zr_BCC_A2_T_CVCF.")),
                        List.of("systemId")),
                toolDef("identify_clusters",
                        "Run Type-1a cluster and symmetry-orbit identification for a crystal structure/model/component count (parity with CLI 'type1a'). Returns tcdis, lc, ncf, tcf, and whether a CVCF basis registration exists.",
                        Map.of(
                                "structure", prop("string", "Crystal structure identifier (e.g. BCC_A2, BCC_B2, FCC_A1, HCP_A3)."),
                                "model", prop("string", "Cluster approximation model (e.g. T, TO)."),
                                "numComp", numProp("integer", "Number of alloy components (default: 2).", 2, 6, 2)),
                        List.of("structure", "model")),
                toolDef("run_cvcf_mc",
                        "Run canonical Metropolis (cmc), replica-exchange parallel tempering (remc_exact using the exact T-dependent swap criterion, or remc_naive for static-criterion bias ablation), semi-grand canonical (sgmc), or variance-constrained SGMC (vcsgc, Sadigh et al. 2012) on a stored or inline BCC_A2 CVCF Hamiltonian. Returns H, S, G, Cv (J/mol, J/(mol·K)), stdEnthalpy, tauInt, nEff, acceptRate, swapRate, effectiveDeltaMu (for vcsgc), b2Lro, 1NN/2NN Warren-Cowley pair SRO, C-matrix multipoint occupation-probability SRO, 1NN cluster/percolation metrics, and X-ray vs. neutron H=(0,0,1) diffuse intensity. Cost: binary L=4 is <1 s; quaternary REMC with large sweeps can take tens of seconds.",
                        Map.ofEntries(
                                Map.entry("systemId", prop("string", "Stored Hamiltonian ID from list_systems, e.g. Nb-Ti-V-Zr_BCC_A2_T_CVCF (default: Nb-Ti-V-Zr_BCC_A2_T_CVCF).")),
                                Map.entry("inlineCec", prop("object", "Optional inline CECEntry JSON overriding systemId (must contain elements, structurePhase, model, cecTerms).")),
                                Map.entry("mode", enumProp("string", "Simulation ensemble mode (default: remc_exact).", List.of("cmc", "remc_exact", "remc_naive", "sgmc", "vcsgc"))),
                                Map.entry("tempPolicy", enumProp("string", "Handling of b != 0 temperature-dependent CEC terms (default: ALLOW_LINEAR). Use STRICT_STATIC to forbid b != 0 or STATIC_A_ONLY for pure enthalpic TI.", List.of("ALLOW_LINEAR", "STRICT_STATIC", "STATIC_A_ONLY"))),
                                Map.entry("T", numProp("number", "Target temperature in Kelvin (default: 1273.0).", 10.0, 20000.0, 1273.0)),
                                Map.entry("temperatures", Map.of("type", "array", "items", Map.of("type", "number", "minimum", 10.0), "minItems", 2, "description", "Optional REMC temperature ladder in Kelvin (at least 2 values; defaults to [0.7T, T, 1.4T, 2.2T]).")),
                                Map.entry("composition", Map.of("type", "array", "items", Map.of("type", "number", "minimum", 0.0, "maximum", 1.0), "description", "Mole fractions summing to 1 in element order (defaults to equiatomic).")),
                                Map.entry("L", numProp("integer", "Supercell side length in BCC unit cells; N = 2*L^3 atoms (default: 4).", 2, 16, 4)),
                                Map.entry("nEquil", numProp("integer", "Equilibration MC sweeps per replica (default: 60).", 0, 100000, 60)),
                                Map.entry("nAvg", numProp("integer", "Averaging/production MC sweeps per replica (default: 120).", 10, 100000, 120)),
                                Map.entry("sweepsPerExchange", numProp("integer", "REMC sweeps between adjacent replica swap attempts (default: 2).", 1, 100, 2)),
                                Map.entry("seed", numProp("integer", "Deterministic PRNG seed (default: 42).", Long.MIN_VALUE, Long.MAX_VALUE, 42)),
                                Map.entry("kappa", numProp("number", "VC-SGC variance-constraint stiffness in J/mol (default: 0.0; typical miscibility-gap pin: 50000..150000).", 0.0, 1e8, 0.0)),
                                Map.entry("deltaMu", Map.of("type", "array", "items", Map.of("type", "number"), "description", "Chemical potential differences in J/mol per species for sgmc/vcsgc (defaults to zeros)."))),
                        List.of()),
                toolDef("run_pair_vij_mc",
                        "Run static (b = 0) canonical BCC Monte Carlo on a BraWl-format *_V_ijs.txt multi-shell pairwise interaction Hamiltonian (e.g. Woodgate 2025 AlTiVNb / AlTiCrMo). Requires 2*L > max shell offset (L >= 5 for 6 shells). Default unitScale converts Rydberg/atom to J/mol. Returns energy (J/mol), B2 Bragg-Williams order parameters, 1NN pair SRO, and X-ray vs. neutron H=(0,0,1) diffuse intensity.",
                        Map.of(
                                "vijPath", prop("string", "Local filesystem path to a BraWl *_V_ijs.txt file (provide either vijPath or vijText)."),
                                "vijText", prop("string", "Inline BraWl *_V_ijs.txt content (provide either vijPath or vijText)."),
                                "elements", Map.of("type", "array", "items", Map.of("type", "string"), "minItems", 2, "description", "Element symbols in interaction-matrix order (default: [\"Al\",\"Ti\",\"V\",\"Nb\"])."),
                                "nShells", numProp("integer", "Number of BCC neighbor shells in the matrix file (default: 6).", 1, 6, 6),
                                "L", numProp("integer", "Supercell side length in BCC unit cells; must be >= 5 for 6 shells (default: 6, N=432 atoms).", 5, 16, 6),
                                "T", numProp("number", "Temperature in Kelvin (default: 800.0).", 1.0, 20000.0, 800.0),
                                "composition", Map.of("type", "array", "items", Map.of("type", "number", "minimum", 0.0, "maximum", 1.0), "description", "Mole fractions summing to 1 (defaults to equiatomic)."),
                                "unitScale", numProp("number", "Multiplier converting file entries to J/mol (default: 1312749.708 for Rydberg/atom; pass 1.0 if already J/mol).", 1e-12, 1e12, PairInteractionModel.RYDBERG_TO_J_PER_MOL),
                                "nEquil", numProp("integer", "Equilibration sweeps (default: 600).", 0, 100000, 600),
                                "nAvg", numProp("integer", "Averaging sweeps (default: 400).", 10, 100000, 400)),
                        List.of()),
                toolDef("analyze_cluster_percolation",
                        "Compute 1NN connected-component cluster size histogram, weight-averaged cluster size (Σ s²n_s / Σ sn_s), largest cluster fraction, and exact 3-torus periodic percolation for one or more co-clustering species (e.g. [\"Nb\",\"V\"] or [\"Zr\"]). Use this to distinguish dispersed SRO from percolating precipitates.",
                        Map.of(
                                "systemId", prop("string", "Stored Hamiltonian ID from list_systems."),
                                "inlineCec", prop("object", "Optional inline CECEntry JSON overriding systemId."),
                                "speciesGroup", Map.of("type", "array", "items", Map.of("type", "string"), "minItems", 1, "description", "Species treated as a unified cluster mask, e.g. [\"Nb\",\"V\"] for co-clustering."),
                                "composition", Map.of("type", "array", "items", Map.of("type", "number", "minimum", 0.0, "maximum", 1.0), "description", "Mole fractions summing to 1 (defaults to equiatomic)."),
                                "T", numProp("number", "Temperature in Kelvin (default: 1273.0).", 10.0, 20000.0, 1273.0),
                                "L", numProp("integer", "Supercell side length in BCC unit cells (default: 4).", 2, 16, 4),
                                "nEquil", numProp("integer", "Equilibration sweeps (default: 60).", 0, 100000, 60),
                                "nAvg", numProp("integer", "Averaging sweeps (default: 60).", 1, 100000, 60),
                                "seed", numProp("integer", "Deterministic PRNG seed (default: 42).", Long.MIN_VALUE, Long.MAX_VALUE, 42)),
                        List.of("speciesGroup")),
                toolDef("scan_ternary",
                        "Sweep a 3-component isothermal composition triangle using TernaryGridScan (exact binary subsystem extraction on edges; pure analytic corners). Pass sroPair (e.g. \"Nb-Ti\") for 1NN Warren-Cowley pair SRO instead of property. Cost scales as ~(n+1)(n+2)/2 MC points; keep n <= 6 for quick interactive exploration.",
                        Map.of(
                                "systemId", prop("string", "Ternary (3-component) Hamiltonian ID from list_systems."),
                                "T", numProp("number", "Isothermal temperature in Kelvin (default: 1000.0).", 10.0, 20000.0, 1000.0),
                                "property", enumProp("string", "Thermodynamic property to evaluate (default: ENTHALPY; ignored if sroPair is set).", List.of("ENTHALPY", "GIBBS_ENERGY", "ENTROPY")),
                                "sroPair", prop("string", "Optional unlike pair for 1NN Cowley-Warren SRO, e.g. \"Nb-Ti\"."),
                                "n", numProp("integer", "Grid subdivisions per triangle edge (default: 5).", 3, 12, 5),
                                "L", numProp("integer", "Supercell side length (default: 4).", 2, 12, 4),
                                "nEquil", numProp("integer", "Equilibration sweeps per point (default: 25).", 0, 5000, 25),
                                "nAvg", numProp("integer", "Averaging sweeps per point (default: 50).", 10, 5000, 50)),
                        List.of("systemId")),
                toolDef("scan_quaternary_square",
                        "Sweep dual quaternary (X,Y) composition squares (A-B-C-D and A-B-D-C per Jindal & Lele 2025 Fig. 20) covering all 6 binary edges. Pass sroPair (e.g. \"V-Zr\") for 1NN Warren-Cowley pair SRO instead of property. Cost scales as ~2*(n+1)^2 MC points; keep n <= 5 for interactive calls.",
                        Map.of(
                                "systemId", prop("string", "Quaternary (4-component) Hamiltonian ID from list_systems."),
                                "T", numProp("number", "Isothermal temperature in Kelvin (default: 1273.0).", 10.0, 20000.0, 1273.0),
                                "property", enumProp("string", "Thermodynamic property to evaluate (default: ENTHALPY; ignored if sroPair is set).", List.of("ENTHALPY", "GIBBS_ENERGY", "ENTROPY")),
                                "sroPair", prop("string", "Optional unlike pair for 1NN Cowley-Warren SRO, e.g. \"V-Zr\"."),
                                "n", numProp("integer", "Grid subdivisions per axis (default: 4).", 3, 8, 4),
                                "L", numProp("integer", "Supercell side length (default: 4).", 2, 12, 4),
                                "nEquil", numProp("integer", "Equilibration sweeps per point (default: 20).", 0, 5000, 20),
                                "nAvg", numProp("integer", "Averaging sweeps per point (default: 40).", 10, 5000, 40)),
                        List.of("systemId")));
    }

    private static Map<String, Object> toolDef(String name, String desc, Map<String, Object> props, List<String> req) {
        return Map.of(
                "name", name,
                "description", desc,
                "annotations", READ_ONLY_ANNOTATIONS,
                "inputSchema", Map.of(
                        "type", "object",
                        "properties", props,
                        "required", req,
                        "additionalProperties", false));
    }

    private static Map<String, Object> prop(String type, String description) {
        return Map.of("type", type, "description", description);
    }

    private static Map<String, Object> enumProp(String type, String description, List<String> values) {
        return Map.of("type", type, "description", description, "enum", values);
    }

    private static Map<String, Object> numProp(String type, String description, Number min, Number max, Number def) {
        return Map.of("type", type, "description", description, "minimum", min, "maximum", max, "default", def);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private Map<String, Object> summarizeCvcf(
            MCSGeometry geo, List<String> elements, LatticeConfig cfg, MCResult r,
            double H, double S, double G, TimeSeriesAnalyzer.StatsSummary stats,
            double swapRate, double[] effMu, List<Map<String, Object>> series,
            List<String> warnings, String mode) {
        var obs = PairSroExtractor.INSTANCE.extract(geo, r, cfg);
        double[] fX = scatteringArray(elements, XRAY_Z, 20.0);
        double[] bN = scatteringArray(elements, NEUTRON_B, 5.0);
        double iXrayH = DiffuseScatteringCalculator.diffuseIntensity(geo.getPositions(), cfg, 0, 0, 1, fX);
        double iNeutH = DiffuseScatteringCalculator.diffuseIntensity(geo.getPositions(), cfg, 0, 0, 1, bN);
        double iNeutOff = DiffuseScatteringCalculator.diffuseIntensity(geo.getPositions(), cfg, 0, 0, 0.5, bN);

        List<Map<String, Object>> mp = new ArrayList<>();
        if (obs.tetrahedronSro() != null) {
            for (var t : obs.tetrahedronSro().values()) {
                mp.add(Map.of("cfName", t.cfName, "probability", t.probability,
                        "reference", t.reference, "alpha", t.alpha));
                if (mp.size() >= 16) break;
            }
        }
        Map<String, Object> clusters = new LinkedHashMap<>();
        if (obs.clusterDistributions() != null) {
            for (var e : obs.clusterDistributions().entrySet()) {
                var d = e.getValue();
                clusters.put(elements.get(e.getKey()), Map.of(
                        "clusterCount", d.clusterCount(),
                        "largestClusterSize", d.largestClusterSize(),
                        "weightAvgClusterSize", d.weightAvgClusterSize(),
                        "percolates", d.percolates()));
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("mode", mode);
        res.put("elements", elements);
        res.put("T", r.getTemperature());
        res.put("composition", r.getComposition());
        res.put("enthalpy", H);
        res.put("entropy", S);
        res.put("gibbsEnergy", G);
        res.put("heatCapacity", stats.heatCapacity());
        res.put("stdEnthalpy", stats.stdHmixPerSite());
        res.put("tauInt", stats.tauInt());
        res.put("nEff", stats.nEff());
        res.put("acceptRate", r.getAcceptRate());
        res.put("swapRate", swapRate);
        if (effMu != null) res.put("effectiveDeltaMu", effMu);
        res.put("b2Lro", obs.b2Lro());
        res.put("sro", obs.pairSro() != null ? obs.pairSro() : Map.of());
        res.put("multipointSroSample", mp);
        res.put("clusters", clusters);
        res.put("diffractionH001", Map.of("iXrayH", iXrayH, "iNeutronH", iNeutH, "iNeutronOff", iNeutOff));
        if (!series.isEmpty()) res.put("series", series);
        res.put("warnings", warnings);
        return res;
    }

    private ModelSession buildCvcfSession(JsonNode req, List<String> warnings) throws Exception {
        var builder = new ModelSession.Builder(ctx.getHamiltonianStore());
        if (req.has("inlineCec") && !req.get("inlineCec").isNull()) {
            CECEntry cec = MAPPER.treeToValue(req.get("inlineCec"), CECEntry.class);
            String st = cec.structurePhase != null ? cec.structurePhase : "BCC_A2";
            String mod = cec.model != null ? cec.model : "T";
            if (mod.endsWith("_CVCF")) mod = mod.substring(0, mod.length() - 5);
            if (cec.hasTemperatureDependentTerms()) warnings.add("Inline CEC has b != 0 terms.");
            return builder.build(new SystemId(cec.elements, st, mod), EngineConfig.MCS, cec, null);
        }
        String sysId = text(req, "systemId", "Nb-Ti-V-Zr_BCC_A2_T_CVCF");
        if (sysId.endsWith("_CVCF")) sysId = sysId.substring(0, sysId.length() - 5);
        String[] parts = sysId.split("_");
        String elems = parts[0];
        String struct = parts.length >= 3 ? parts[1] + "_" + parts[2] : "BCC_A2";
        String mod = parts.length >= 4 ? parts[3] : "T";
        return builder.build(new SystemId(elems, struct, mod), EngineConfig.MCS, null);
    }

    private static Map<String, Object> squareToMap(QuaternarySquareScan.Result r) {
        List<Map<String, Object>> pts = new ArrayList<>();
        for (var p : r.points()) {
            pts.add(Map.of("x", p.x(), "y", p.y(), "value", p.value(), "region", p.region().name()));
        }
        return Map.of("slotOrder", r.elements(), "points", pts, "skipped", r.skipped());
    }

    private static double[] scatteringArray(List<String> elems, Map<String, Double> table, double fallback) {
        double[] out = new double[elems.size()];
        for (int i = 0; i < elems.size(); i++) out[i] = table.getOrDefault(elems.get(i), fallback + i * 2.0);
        return out;
    }

    private static double vijSweep(PairInteractionModel model, LatticeConfig cfg, double curE, double invRT, Random rng) {
        int N = cfg.getN();
        for (int m = 0; m < N; m++) {
            int i = rng.nextInt(N), j = rng.nextInt(N);
            int si = cfg.getOccupation(i), sj = cfg.getOccupation(j);
            if (si == sj) continue;
            double dE = model.deltaEExchange(cfg, i, j);
            if (dE <= 0.0 || rng.nextDouble() < Math.exp(-dE * invRT)) {
                cfg.setOccupation(i, sj); cfg.setOccupation(j, si); curE += dE;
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

    private static double[] b2Eta(List<Vector3D> pos, LatticeConfig cfg) {
        int K = cfg.getNumComp();
        int[][] c = new int[2][K];
        int[] n = new int[2];
        for (int i = 0; i < cfg.getN(); i++) {
            int sub = Math.abs(pos.get(i).getX() - Math.rint(pos.get(i).getX())) > 0.25 ? 1 : 0;
            c[sub][cfg.getOccupation(i)]++; n[sub]++;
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
                out.add(Map.of("i", i, "j", j, "probability", p, "reference", ref,
                        "alpha", ref > 0.0 ? 1.0 - p / ref : Double.NaN));
            }
        }
        return out;
    }

    private static Map<String, Object> rpcResult(JsonNode id, Object result) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        m.put("id", id);
        m.put("result", result);
        return m;
    }

    private static Map<String, Object> rpcError(JsonNode id, int code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        m.put("id", id);
        m.put("error", Map.of("code", code, "message", message));
        return m;
    }

    private static void writeJson(BufferedWriter writer, Object obj) throws IOException {
        writer.write(MAPPER.writeValueAsString(obj));
        writer.newLine();
        writer.flush();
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
        double[] x = new double[K]; Arrays.fill(x, 1.0 / K); return x;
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
