package org.ce.ui.cli;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.ce.ExpMcsContext;
import org.ce.calculation.CalculationDescriptor.ModelSpecifications;
import org.ce.calculation.CalculationDescriptor.Property;
import org.ce.calculation.CalculationDescriptor.Registry;
import org.ce.calculation.ConditionsScan;
import org.ce.calculation.EciValidator;
import org.ce.calculation.QuantityDescriptor;
import org.ce.calculation.Range;
import org.ce.calculation.workflow.CalculationService;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.ThermodynamicResult;
import org.ce.model.cluster.CvCfBasis;
import org.ce.model.hamiltonian.CECEntry;
import org.ce.model.storage.Workspace.SystemId;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON request/response entry point for external (non-JVM) callers.
 *
 * <p>Reads one JSON request from stdin, writes one JSON response to stdout, and
 * sends all diagnostics to stderr so the payload is never polluted. Exit code is
 * 0 on success, 1 on any error (with a JSON error object still written to stdout
 * so callers can parse the reason).</p>
 *
 * <p>Two Hamiltonian modes:</p>
 * <ul>
 *   <li>{@code "hamiltonian"} present — caller supplies ECIs (must already be in
 *       the CVCF basis, J/mol). Validated strictly before use.</li>
 *   <li>{@code "hamiltonian"} omitted — the stored CEC database is used.</li>
 * </ul>
 */
public final class ApiCommand {

    /** Lenient mapper: unknown request keys (e.g. "$schema", "comment") are ignored. */
    private static final ObjectMapper IN = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static final ObjectMapper OUT = new ObjectMapper();

    private ApiCommand() {}

    /** Runs the api subcommand. Returns the process exit code. */
    public static int run(ExpMcsContext appCtx, InputStream stdin) {
        return run(appCtx, stdin, false);
    }

    /**
     * Runs the api subcommand. Returns the process exit code.
     *
     * @param helpRequested if {@code true} (caller passed {@code --help}/{@code -h}),
     *        stdin is not read and a self-documenting usage payload is printed
     *        instead. An empty/missing stdin request also gets this payload
     *        (under the {@code "usage"} key) alongside its error, so a caller
     *        who runs {@code api} with nothing piped in still discovers the
     *        request shape without needing to find API.md first.
     */
    public static int run(ExpMcsContext appCtx, InputStream stdin, boolean helpRequested) {
        // Physics and pipeline code writes progress directly to System.out (e.g.
        // "[Stage 3b] Testing..."). That would corrupt the JSON payload, so stdout is
        // redirected to stderr for the duration and the response is written to the
        // real stdout captured here.
        final PrintStream realOut = System.out;
        final PrintStream errOut = new PrintStream(new FileOutputStream(FileDescriptor.err), true);
        System.setOut(errOut);

        ObjectNode response;
        int exit = 0;
        try {
            if (helpRequested) {
                response = usage();
                System.setOut(realOut);
                realOut.println(OUT.writerWithDefaultPrettyPrinter().writeValueAsString(response));
                realOut.flush();
                return 0;
            }

            JsonNode req = IN.readTree(new String(stdin.readAllBytes(), StandardCharsets.UTF_8));
            if (req == null || req.isNull() || req.isMissingNode()) {
                ApiError err = new ApiError("EMPTY_REQUEST",
                        "No JSON request received on stdin. Run 'api --help' for usage, or see 'usage' below.");
                ObjectNode errJson = err.toJson();
                errJson.set("usage", usage());
                System.setOut(realOut);
                realOut.println(OUT.writerWithDefaultPrettyPrinter().writeValueAsString(errJson));
                realOut.flush();
                return 1;
            }

            response = req.has("describe")
                    ? handleDescribe(req.get("describe"))
                    : handleCalculate(appCtx, req);

        } catch (ApiError e) {
            response = e.toJson();
            exit = 1;
        } catch (Exception e) {
            response = OUT.createObjectNode();
            response.put("ok", false);
            response.put("error", "INTERNAL_ERROR");
            response.put("message", String.valueOf(e.getMessage()));
            exit = 1;
        } finally {
            System.setOut(realOut);
        }

        try {
            realOut.println(OUT.writerWithDefaultPrettyPrinter().writeValueAsString(response));
        } catch (Exception e) {
            realOut.println("{\"ok\":false,\"error\":\"SERIALIZATION_FAILED\"}");
            exit = 1;
        }
        realOut.flush();
        return exit;
    }

    /**
     * Self-documenting usage payload: request shapes, required fields, and
     * error codes — so an external caller can discover the API in-band
     * ({@code api --help} or an empty/missing stdin request) without needing
     * to find API.md first. Kept in sync by hand; if the request shapes
     * documented here drift from {@link #handleDescribe}/{@link #handleCalculate},
     * fix this method too.
     */
    private static ObjectNode usage() {
        ObjectNode out = OUT.createObjectNode();
        out.put("ok", true);
        out.put("command", "api");
        out.put("summary", "JSON request on stdin -> JSON response on stdout. "
                + "Two request modes: 'describe' (capability discovery) or a calculation request "
                + "('system' + 'calculation' + 'conditions', optionally 'hamiltonian'). "
                + "Full docs: API.md in the repo root.");

        ObjectNode describeExample = out.putObject("describeExample");
        describeExample.put("describe", "{\"elements\":\"Nb-Ti\",\"structure\":\"BCC_A2\",\"model\":\"T\",\"engine\":\"MCS\"}");
        describeExample.put("returns", "supported, expectedEciNames, calculations available for this system/engine");

        ObjectNode calcExample = out.putObject("calculateExample");
        ObjectNode calcReq = OUT.createObjectNode();
        ObjectNode calcSys = calcReq.putObject("system");
        calcSys.put("elements", "Nb-Ti");
        calcSys.put("structure", "BCC_A2");
        calcSys.put("model", "T");
        calcSys.put("engine", "MCS");
        calcReq.put("calculation", "GIBBS_ENERGY");
        ObjectNode calcCond = calcReq.putObject("conditions");
        calcCond.put("temperature", 1000);
        calcCond.putObject("composition").put("Ti", 0.5);
        calcExample.set("request", calcReq);
        calcExample.put("note", "'hamiltonian' is optional - omit to use the stored ECI database; "
                + "supply it (basis:'CVCF', units:'J/mol', cecTerms:[...]) to pass your own ECIs.");

        ArrayNode errorCodes = out.putArray("errorCodes");
        for (String code : new String[] {
                "EMPTY_REQUEST", "MISSING_SYSTEM", "INVALID_SYSTEM", "UNSUPPORTED_SYSTEM",
                "MISSING_CONDITIONS", "INVALID_CONDITIONS", "UNSUPPORTED_BASIS", "UNSUPPORTED_UNITS",
                "INVALID_HAMILTONIAN", "ECI_VALIDATION_FAILED", "NOT_IMPLEMENTED", "INTERNAL_ERROR" }) {
            errorCodes.add(code);
        }

        out.put("relatedCommand", "ternary_grid --help  (composition-grid isothermal-section scans)");
        return out;
    }

    // =========================================================================
    // describe — capability + expected-ECI-name discovery
    // =========================================================================

    private static ObjectNode handleDescribe(JsonNode d) throws ApiError {
        SystemSpec sys = SystemSpec.parse(d);

        ObjectNode out = OUT.createObjectNode();
        out.put("ok", true);
        out.set("system", sys.toJson());

        boolean supported = CvCfBasis.isSupported(sys.structure, sys.model, sys.elements.size());
        out.put("supported", supported);

        if (supported) {
            List<String> names = CvCfBasis.getNonPointCfNames(sys.structure, sys.model, sys.elements.size());
            out.put("ncf", names.size());
            ArrayNode arr = out.putArray("expectedEciNames");
            names.forEach(arr::add);
        } else {
            ArrayNode keys = out.putArray("supportedSystems");
            CvCfBasis.supportedKeys().forEach(keys::add);
        }

        ArrayNode calcs = out.putArray("calculations");
        for (Property p : implementedProperties(sys.engine)) calcs.add(p.name());

        ArrayNode notImpl = out.putArray("notImplemented");
        notImpl.add("PHASE_EQUILIBRIUM");

        return out;
    }

    /**
     * Properties this build can actually compute for the given engine. Delegates to
     * {@link Registry#getAvailableProperties} so the API and GUI never carry two
     * independently-maintained lists that can drift out of sync.
     */
    private static List<Property> implementedProperties(EngineConfig engine) {
        return Registry.getAvailableProperties(engine);
    }

    // =========================================================================
    // calculate
    // =========================================================================

    private static ObjectNode handleCalculate(ExpMcsContext appCtx, JsonNode req) throws Exception {
        SystemSpec sys = SystemSpec.parse(req.get("system"));

        // ── Property ──────────────────────────────────────────────────────────
        String calcName = req.hasNonNull("calculation")
                ? req.get("calculation").asText().trim().toUpperCase()
                : Property.GIBBS_ENERGY.name();

        Property property;
        try {
            property = Property.valueOf(calcName);
        } catch (IllegalArgumentException e) {
            throw new ApiError("NOT_IMPLEMENTED",
                    "Unknown calculation '" + calcName + "'.")
                    .with("calculation", calcName);
        }
        if (!implementedProperties(sys.engine).contains(property)) {
            throw new ApiError("NOT_IMPLEMENTED",
                    "Calculation '" + calcName + "' is not implemented for engine " + sys.engine + ".")
                    .with("calculation", calcName);
        }

        // ── Conditions ────────────────────────────────────────────────────────
        ConditionsScan scan = parseConditions(req.get("conditions"));

        // ── MCS algorithm parameters (ignored for CVM) ───────────────────────
        CalculationService.McsParams mcsParams = parseMcsParams(req.get("mcsParams"));

        // ── Session (inline ECIs or stored database) ──────────────────────────
        CalculationService service = appCtx.getCalculationService();
        ModelSpecifications specs =
                new ModelSpecifications(sys.elementsRaw, sys.structure, sys.model, sys.engine);

        boolean inline = req.hasNonNull("hamiltonian");
        ModelSession session;
        if (inline) {
            CECEntry entry = parseHamiltonian(req.get("hamiltonian"), sys);
            validateEcis(entry, sys);
            // Bypass getOrBuildSession: its cache is keyed only on (systemId, engine)
            // and would collide with a stored-Hamiltonian session for the same system.
            session = new ModelSession.Builder(appCtx.getHamiltonianStore())
                    .build(new SystemId(sys.elementsRaw, sys.structure, sys.model), sys.engine, entry, null);
        } else {
            session = service.getOrBuildSession(specs, null);
        }

        // ── Run ───────────────────────────────────────────────────────────────
        List<ThermodynamicResult> points =
                service.calculateScan(session, scan, property, mcsParams, null, stderrProgressSink());

        // ── Response ──────────────────────────────────────────────────────────
        String snapshotDir = (req.hasNonNull("mcsParams") && req.get("mcsParams").hasNonNull("snapshotDir"))
                ? req.get("mcsParams").get("snapshotDir").asText() : null;
        double a0 = (req.hasNonNull("mcsParams") && req.get("mcsParams").hasNonNull("latticeParam"))
                ? req.get("mcsParams").get("latticeParam").asDouble() : 3.2;
        org.ce.model.mcs.MCSGeometry geo = (snapshotDir != null) ? service.getCachedMcsGeometry() : null;
        java.nio.file.Path snapDirPath = null;
        if (snapshotDir != null && geo != null) {
            snapDirPath = java.nio.file.Path.of(snapshotDir);
            java.nio.file.Files.createDirectories(snapDirPath);
        }

        ObjectNode out = OUT.createObjectNode();
        out.put("ok", true);
        out.set("system", sys.toJson());
        out.put("hamiltonianSource", inline ? "inline" : "store");
        if (!inline) out.put("hamiltonianId", session.resolvedHamiltonianId);
        out.put("calculation", property.name());

        ArrayNode arr = out.putArray("points");
        for (ThermodynamicResult r : points) {
            ObjectNode pt = pointToJson(r, sys, session);
            if (snapDirPath != null && r.finalConfig != null) {
                String fname = String.format(java.util.Locale.US, "%s_T%.0f.xyz",
                        sys.elementsRaw, r.temperature);
                java.nio.file.Path fpath = snapDirPath.resolve(fname);
                java.nio.file.Files.writeString(fpath,
                        org.ce.model.mcs.SupercellSnapshotExporter.toXyz(geo, r.finalConfig, sys.elements, a0));
                pt.put("snapshotFile", fpath.toString());
            }
            arr.add(pt);
        }
        return out;
    }

    /** Throttled progress reporter on stderr so stdout remains pure JSON. */
    private static java.util.function.Consumer<org.ce.model.ProgressEvent> stderrProgressSink() {
        final String[] engineName = {"MCS"};
        final int[] lastBucket = {-1};
        final long[] lastMs = {0L};
        return ev -> {
            if (ev instanceof org.ce.model.ProgressEvent.EngineStart start) {
                engineName[0] = start.engineType;
                lastBucket[0] = -1;
                lastMs[0] = System.currentTimeMillis();
                System.err.printf("[%s] started (%d steps)%n", engineName[0], start.totalSteps);
            } else if (ev instanceof org.ce.model.ProgressEvent.McSweep sw && sw.totalSteps > 0) {
                int pct = (int) ((100L * sw.step) / sw.totalSteps);
                int bucket = pct / 10;
                long now = System.currentTimeMillis();
                if (bucket > lastBucket[0] || sw.step == sw.totalSteps || now - lastMs[0] >= 10_000L) {
                    lastBucket[0] = bucket;
                    lastMs[0] = now;
                    String phase = sw.equilibration ? "equil" : "avg";
                    System.err.printf("[%s] %3d%% (%d/%d, %s, rate=%.3f)%n",
                            engineName[0], pct, sw.step, sw.totalSteps, phase, sw.acceptanceRate);
                }
            }
        };
    }

    /** Serializes one result; absent (NaN) quantities are omitted, never emitted as NaN. */
    private static ObjectNode pointToJson(ThermodynamicResult r, SystemSpec sys, ModelSession session) {
        ObjectNode p = OUT.createObjectNode();
        p.put("temperature", r.temperature);

        // Minimizer status. A false value means the numbers below came from a run
        // that hit its iteration limit — callers must not treat them as equilibrium.
        if (r.converged != null) {
            p.put("converged", r.converged);
            if (!r.converged) {
                p.put("iterations", r.iterations);
                if (!Double.isNaN(r.finalGradientNorm))
                    p.put("finalGradientNorm", r.finalGradientNorm);
            }
        }

        ObjectNode comp = p.putObject("composition");
        List<String> order = session.elements();
        for (int i = 0; i < order.size() && i < r.composition.length; i++) {
            comp.put(order.get(i), r.composition[i]);
        }

        // Drive quantity output from QuantityDescriptor so this stays in sync as
        // quantities are added, and so NaN never reaches the JSON (invalid JSON).
        for (QuantityDescriptor q : QuantityDescriptor.values()) {
            if (q.available(r)) p.put(jsonNameOf(q), q.extract(r));
        }

        double[] cfs = (r.optimizedCFs != null) ? r.optimizedCFs : r.avgCFs;
        if (cfs != null) {
            ObjectNode cfNode = p.putObject("correlationFunctions");
            List<String> names = CvCfBasis.isSupported(sys.structure, sys.model, sys.elements.size())
                    ? CvCfBasis.getNonPointCfNames(sys.structure, sys.model, sys.elements.size())
                    : List.of();
            // The CF vector trails point CFs (mole fractions, already reported under
            // "composition"); emit only the named non-point entries.
            int n = names.isEmpty() ? cfs.length : Math.min(cfs.length, names.size());
            for (int i = 0; i < n; i++) {
                cfNode.put(names.isEmpty() ? ("cf_" + i) : names.get(i), cfs[i]);
            }
        }

        // Cowley-Warren SRO (Jindal & Lele 2025, Eq. 40), keyed by neighbour shell.
        // alpha < 0 ordering, 0 random, > 0 clustering.
        if (r.sro != null && !r.sro.isEmpty()) {
            ObjectNode sroNode = p.putObject("sro");
            r.sro.forEach((shell, pairs) -> {
                ObjectNode shellNode = sroNode.putObject(shell);
                for (org.ce.model.ThermodynamicResult.PairSro s : pairs) {
                    if (s.i >= order.size() || s.j >= order.size()) continue;
                    ObjectNode e = shellNode.putObject(order.get(s.i) + "-" + order.get(s.j));
                    e.put("alpha", s.alpha);
                    e.put("probability", s.probability);
                    e.put("random", s.reference);
                }
            });
        }
        if (r.b2Lro != null && r.b2Lro.length > 0) {
            ObjectNode lroNode = p.putObject("b2Lro");
            for (int c = 0; c < r.b2Lro.length && c < order.size(); c++) {
                lroNode.put(order.get(c), r.b2Lro[c]);
            }
        }
        if (r.clusterDistributions != null && !r.clusterDistributions.isEmpty()) {
            ObjectNode clNode = p.putObject("clusters1NN");
            r.clusterDistributions.forEach((c, dist) -> {
                if (c < order.size()) {
                    ObjectNode e = clNode.putObject(order.get(c));
                    e.put("clusterCount", dist.clusterCount());
                    e.put("largestClusterSize", dist.largestClusterSize());
                    e.put("totalAtoms", dist.totalSoluteAtoms());
                }
            });
        }
        return p;
    }

    private static String jsonNameOf(QuantityDescriptor q) {
        return switch (q) {
            case GIBBS_ENERGY -> "gibbsEnergy";
            case ENTHALPY     -> "enthalpy";
            case ENTROPY      -> "entropy";
            case HEAT_CAPACITY-> "heatCapacity";
            case STD_ENTHALPY -> "stdEnthalpy";
        };
    }

    // =========================================================================
    // Parsing helpers
    // =========================================================================

    private static ConditionsScan parseConditions(JsonNode c) throws ApiError {
        if (c == null || c.isNull())
            throw new ApiError("MISSING_CONDITIONS", "Request has no 'conditions' object.");

        Range t = parseRange(c.get("temperature"), "temperature");
        if (t == null)
            throw new ApiError("MISSING_CONDITIONS", "conditions.temperature is required.");

        JsonNode compNode = c.get("composition");
        if (compNode == null || !compNode.isObject() || compNode.isEmpty())
            throw new ApiError("MISSING_CONDITIONS",
                    "conditions.composition must be a non-empty object of element -> fraction (or range).");

        Map<String, Range> comp = new LinkedHashMap<>();
        for (Iterator<String> it = compNode.fieldNames(); it.hasNext(); ) {
            String el = it.next();
            Range r = parseRange(compNode.get(el), "composition." + el);
            if (r != null) comp.put(el, r);
        }

        try {
            return new ConditionsScan(t, comp);
        } catch (IllegalArgumentException e) {
            throw new ApiError("INVALID_CONDITIONS", e.getMessage());
        }
    }

    /**
     * Parses the optional {@code "mcsParams": {"L":.., "nEquil":.., "nAvg":..}} block.
     * Absent or ignored (CVM engine) requests fall back to {@link CalculationService.McsParams#DEFAULT}.
     * Any field omitted within the object also falls back to its own default.
     */
    private static CalculationService.McsParams parseMcsParams(JsonNode n) throws ApiError {
        if (n == null || n.isNull()) return CalculationService.McsParams.DEFAULT;
        if (!n.isObject())
            throw new ApiError("INVALID_CONDITIONS", "mcsParams must be an object with L, nEquil, nAvg.");

        int L      = n.hasNonNull("L")      ? n.get("L").asInt()      : CalculationService.McsParams.DEFAULT.L();
        int nEquil = n.hasNonNull("nEquil") ? n.get("nEquil").asInt() : CalculationService.McsParams.DEFAULT.nEquil();
        int nAvg   = n.hasNonNull("nAvg")   ? n.get("nAvg").asInt()   : CalculationService.McsParams.DEFAULT.nAvg();
        Long seed  = n.hasNonNull("seed")   ? n.get("seed").asLong()  : null;
        boolean remc = n.hasNonNull("replicaExchange") && n.get("replicaExchange").asBoolean();

        if (L < 1) throw new ApiError("INVALID_CONDITIONS", "mcsParams.L must be >= 1 (got " + L + ").");
        if (nEquil < 0) throw new ApiError("INVALID_CONDITIONS", "mcsParams.nEquil must be >= 0 (got " + nEquil + ").");
        if (nAvg < 1) throw new ApiError("INVALID_CONDITIONS", "mcsParams.nAvg must be >= 1 (got " + nAvg + ").");

        return new CalculationService.McsParams(L, nEquil, nAvg, seed, remc);
    }

    /** Accepts a scalar (fixed) or {"start":..,"end":..,"step":..} object. */
    private static Range parseRange(JsonNode n, String where) throws ApiError {
        if (n == null || n.isNull()) return null;
        if (n.isNumber()) return Range.fixed(n.asDouble());
        if (n.isObject()) {
            if (!n.hasNonNull("start") || !n.hasNonNull("end"))
                throw new ApiError("INVALID_CONDITIONS",
                        where + " range requires 'start' and 'end' (and 'step' when they differ).");
            double start = n.get("start").asDouble();
            double end   = n.get("end").asDouble();
            double step  = n.hasNonNull("step") ? n.get("step").asDouble() : 0.0;
            if (Math.abs(start - end) > 1e-9 && Math.abs(step) < 1e-12)
                throw new ApiError("INVALID_CONDITIONS",
                        where + " range has start != end but step is 0 — this would not terminate.");
            return new Range(start, end, step);
        }
        throw new ApiError("INVALID_CONDITIONS", where + " must be a number or a {start,end,step} object.");
    }

    private static CECEntry parseHamiltonian(JsonNode h, SystemSpec sys) throws ApiError {
        // Basis and units must be declared explicitly — CEWorkbench applies no
        // transformation, so a caller sending orthogonal/eV values would otherwise
        // silently get wrong physics.
        String basis = h.hasNonNull("basis") ? h.get("basis").asText().trim() : "CVCF";
        if (!basis.equalsIgnoreCase("CVCF"))
            throw new ApiError("UNSUPPORTED_BASIS",
                    "hamiltonian.basis must be 'CVCF' (got '" + basis + "'). "
                    + "CEWorkbench applies no basis transformation; convert before sending.");

        String units = h.hasNonNull("units") ? h.get("units").asText().trim() : "J/mol";
        if (!units.equalsIgnoreCase("J/mol"))
            throw new ApiError("UNSUPPORTED_UNITS",
                    "hamiltonian.units must be 'J/mol' (got '" + units + "').");

        JsonNode terms = h.get("cecTerms");
        if (terms == null || !terms.isArray() || terms.isEmpty())
            throw new ApiError("INVALID_HAMILTONIAN", "hamiltonian.cecTerms must be a non-empty array.");

        List<CECEntry.CECTerm> list = new ArrayList<>();
        for (JsonNode t : terms) {
            if (!t.hasNonNull("name"))
                throw new ApiError("INVALID_HAMILTONIAN", "Every cecTerms entry requires a 'name'.");
            CECEntry.CECTerm term = new CECEntry.CECTerm();
            term.name = t.get("name").asText();
            term.a = t.hasNonNull("a") ? t.get("a").asDouble() : 0.0;
            term.b = t.hasNonNull("b") ? t.get("b").asDouble() : 0.0;
            term.validate();
            list.add(term);
        }

        CECEntry entry = new CECEntry();
        entry.elements = sys.elementsRaw;
        entry.structurePhase = sys.structure;
        entry.model = sys.model;
        entry.cecUnits = "J/mol";
        entry.cecTerms = list.toArray(new CECEntry.CECTerm[0]);
        entry.ncf = list.size();
        entry.notes = "Supplied inline via api";
        return entry;
    }

    /**
     * Strict ECI check. Rejects both unmatched names and incomplete coverage —
     * either would silently leave interactions at 0.0 in {@code CECEvaluator}.
     */
    private static void validateEcis(CECEntry entry, SystemSpec sys) throws Exception {
        int K = sys.elements.size();
        if (!CvCfBasis.isSupported(sys.structure, sys.model, K))
            throw new ApiError("UNSUPPORTED_SYSTEM",
                    "No CVCF basis registered for " + sys.structure + "/" + sys.model + "/" + K
                    + " components. " + CvCfBasis.supportedSummary());

        List<String> expected = CvCfBasis.getNonPointCfNames(sys.structure, sys.model, K);

        // Delegates to the same alias-resolution the evaluator uses, so a name that
        // passes validation here is guaranteed to map at evaluation time.
        EciValidator.Result result = EciValidator.validate(entry, expected);
        if (!result.isValid()) {
            ApiError err = new ApiError("ECI_VALIDATION_FAILED",
                    "Supplied ECIs do not map cleanly onto the "
                    + sys.structure + "/" + sys.model + " basis. Unmapped ECIs would "
                    + "silently default to 0.0, producing wrong energies.");
            err.arrays.put("unmatched", result.unmatched);
            err.arrays.put("unmapped", result.unmapped);
            err.arrays.put("expected", result.expected);
            throw err;
        }
    }

    // =========================================================================
    // Value types
    // =========================================================================

    /** Parsed and validated {@code "system"} block. */
    private static final class SystemSpec {
        final String elementsRaw;
        final List<String> elements;
        final String structure;
        final String model;
        final EngineConfig engine;

        private SystemSpec(String elementsRaw, List<String> elements,
                           String structure, String model, EngineConfig engine) {
            this.elementsRaw = elementsRaw;
            this.elements = elements;
            this.structure = structure;
            this.model = model;
            this.engine = engine;
        }

        static SystemSpec parse(JsonNode s) throws ApiError {
            if (s == null || s.isNull())
                throw new ApiError("MISSING_SYSTEM", "Request has no 'system' object.");

            String elements  = text(s, "elements");
            String structure = text(s, "structure");
            String model     = text(s, "model");

            // The _CVCF suffix belongs only to the derived storage ID; CvCfBasis.generate
            // rejects anything but the bare model name.
            if (model.toUpperCase().endsWith("_CVCF"))
                throw new ApiError("INVALID_SYSTEM",
                        "system.model must be the bare model name (e.g. 'T'), not '" + model
                        + "'. The _CVCF suffix is applied internally to the stored Hamiltonian ID.");

            String engineStr = s.hasNonNull("engine") ? s.get("engine").asText().trim() : "MCS";
            EngineConfig engine;
            try {
                engine = EngineConfig.valueOf(engineStr.toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new ApiError("INVALID_SYSTEM",
                        "system.engine must be 'MCS' (CVM is not supported in expMCS), got '" + engineStr + "'.");
            }

            SystemId id = new SystemId(elements, structure, model);
            List<String> list;
            try {
                list = id.elementList();
            } catch (IllegalArgumentException e) {
                throw new ApiError("INVALID_SYSTEM", e.getMessage());
            }
            return new SystemSpec(elements, list, structure, model, engine);
        }

        private static String text(JsonNode s, String field) throws ApiError {
            if (!s.hasNonNull(field) || s.get(field).asText().isBlank())
                throw new ApiError("INVALID_SYSTEM", "system." + field + " is required.");
            return s.get(field).asText().trim();
        }

        ObjectNode toJson() {
            ObjectNode n = OUT.createObjectNode();
            ArrayNode els = n.putArray("elements");
            elements.forEach(els::add);
            n.put("structure", structure);
            n.put("model", model);
            n.put("engine", engine.name());
            return n;
        }
    }

    /** Error carrying a machine-readable code plus optional detail arrays. */
    private static final class ApiError extends Exception {
        final String code;
        final Map<String, String> extras = new LinkedHashMap<>();
        final Map<String, List<String>> arrays = new LinkedHashMap<>();

        ApiError(String code, String message) {
            super(message);
            this.code = code;
        }

        ApiError with(String k, String v) {
            extras.put(k, v);
            return this;
        }

        ObjectNode toJson() {
            ObjectNode n = OUT.createObjectNode();
            n.put("ok", false);
            n.put("error", code);
            n.put("message", getMessage());
            extras.forEach(n::put);
            arrays.forEach((k, vals) -> {
                ArrayNode a = n.putArray(k);
                vals.forEach(a::add);
            });
            return n;
        }
    }
}
