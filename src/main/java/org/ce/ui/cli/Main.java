package org.ce.ui.cli;

import org.ce.ExpMcsContext;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.storage.Workspace.SystemId;
import org.ce.model.storage.DataStore.HamiltonianStore;
import org.ce.model.hamiltonian.CECEntry;
import org.ce.model.ThermodynamicResult;
import org.ce.calculation.CalculationDescriptor.*;
import org.ce.calculation.CalculationResult;
import org.ce.calculation.Conditions;
import org.ce.calculation.ConditionsScan;
import org.ce.calculation.QuantityDescriptor;
import org.ce.calculation.Range;
import org.ce.calculation.ResultFormatter;
import org.ce.calculation.workflow.CalculationService;
import org.ce.model.cluster.ClusterIdentificationRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Main entry point for the CE Workbench CLI.
 *
 * <p>Result formatting delegates to {@link ResultFormatter} (shared with GUI).
 * Quantity availability is determined via {@link QuantityDescriptor} (shared with GUI).</p>
 */
public class Main {

    private static boolean verbose = false;

    private static void setupLogging() {
        if (!verbose) {
            java.util.logging.LogManager.getLogManager().reset();
            java.util.logging.Logger rootLogger = java.util.logging.Logger.getLogger("");
            rootLogger.setLevel(java.util.logging.Level.OFF);
        }
    }

    public static void main(String[] args) {
        if (args.length > 0 && (args[0].equals("--help") || args[0].equals("-h") || args[0].equalsIgnoreCase("help"))) {
            printHelp();
            return;
        }

        java.util.List<String> argList = new java.util.ArrayList<>(java.util.Arrays.asList(args));
        verbose = argList.remove("--verbose") || argList.remove("-v");
        EngineConfig engine = EngineConfig.MCS;
        int engineFlagIdx = argList.indexOf("--engine");
        if (engineFlagIdx >= 0) {
            if (engineFlagIdx + 1 >= argList.size()) {
                System.err.println("--engine requires a value (e.g. MCS)");
                System.exit(1);
            }
            String engineName = argList.get(engineFlagIdx + 1).toUpperCase();
            try {
                engine = EngineConfig.valueOf(engineName);
            } catch (IllegalArgumentException e) {
                System.err.println("Unknown --engine '" + engineName + "'. Use MCS.");
                System.exit(1);
            }
            argList.remove(engineFlagIdx + 1);
            argList.remove(engineFlagIdx);
        }
        args = argList.toArray(new String[0]);

        setupLogging();

        // Single shared context for all sub-commands
        ExpMcsContext appCtx;
        try {
            appCtx = new ExpMcsContext();
        } catch (Exception e) {
            System.err.println("Failed to initialise context: " + e.getMessage());
            System.exit(1);
            return;
        }

        // ── api ──────────────────────────────────────────────────────────────
        // JSON request on stdin -> JSON response on stdout. Diagnostics go to
        // stderr so the payload stays machine-parseable.
        if (args.length > 0 && args[0].equals("api")) {
            boolean helpRequested = args.length > 1 && (args[1].equals("--help") || args[1].equals("-h"));
            System.exit(ApiCommand.run(appCtx, System.in, helpRequested));
            return;
        }

        // ── ternary_grid ─────────────────────────────────────────────────────
        // JSON request on stdin -> JSON response on stdout: a ternary
        // composition-grid scan at fixed temperature (isothermal section data).
        if (args.length > 0 && args[0].equals("ternary_grid")) {
            boolean helpRequested = args.length > 1 && (args[1].equals("--help") || args[1].equals("-h"));
            System.exit(TernaryGridCommand.run(appCtx, System.in, helpRequested));
            return;
        }

        // ── quaternary_square ────────────────────────────────────────────────
        // JSON request on stdin -> JSON response on stdout: a quaternary
        // (X,Y)-square composition scan at fixed temperature (Fig. 20 "square plot").
        if (args.length > 0 && args[0].equals("quaternary_square")) {
            boolean helpRequested = args.length > 1 && (args[1].equals("--help") || args[1].equals("-h"));
            System.exit(QuaternarySquareCommand.run(appCtx, System.in, helpRequested));
            return;
        }

        // ── calc_min ─────────────────────────────────────────────────────────
        if (args.length > 0 && args[0].equals("calc_min")) {
            if (args.length == 2 && (args[1].equals("--help") || args[1].equals("-h"))) {
                printCalcMinUsage(System.out);
                return;
            }
            if (args.length < 6) {
                printCalcMinUsage(System.err);
                System.exit(1);
            }
            String elements  = args[1];
            String structure = args[2];
            String model     = args[3];
            double temp      = Double.parseDouble(args[4]);

            String lastArg = args[args.length - 1];
            Property requestedProp = engine.isMcs() ? Property.ENTHALPY : Property.GIBBS_ENERGY;
            int compEndIndex = args.length;

            if (lastArg.equalsIgnoreCase("G") || lastArg.equalsIgnoreCase("H") || lastArg.equalsIgnoreCase("S")) {
                requestedProp = switch (lastArg.toUpperCase()) {
                    case "H" -> Property.ENTHALPY;
                    case "S" -> Property.ENTROPY;
                    default  -> Property.GIBBS_ENERGY;
                };
                compEndIndex--;
            }

            Map<String, Double> comp = new LinkedHashMap<>();
            CalculationService.McsParams mcsParams = CalculationService.McsParams.DEFAULT;
            int mcsL = mcsParams.L(), mcsNEquil = mcsParams.nEquil(), mcsNAvg = mcsParams.nAvg();
            for (int i = 5; i < compEndIndex; i++) {
                String tokRaw = args[i];
                String key = tokRaw.contains("=") ? tokRaw.substring(0, tokRaw.indexOf('=')).trim() : "";
                String val = tokRaw.contains("=") ? tokRaw.substring(tokRaw.indexOf('=') + 1).trim() : "";
                if (key.equalsIgnoreCase("L")) { mcsL = Integer.parseInt(val); continue; }
                if (key.equalsIgnoreCase("nEquil")) { mcsNEquil = Integer.parseInt(val); continue; }
                if (key.equalsIgnoreCase("nAvg")) { mcsNAvg = Integer.parseInt(val); continue; }

                Map.Entry<String, Range> tok = parseCompToken(tokRaw);
                if (tok == null) {
                    System.err.println(
                            "Error: positional mole fractions are no longer supported.\n" +
                            "  Old: calc_min Nb-Ti-V BCC_A2 T 1000 0.3 0.4\n" +
                            "  New: calc_min Nb-Ti-V BCC_A2 T 1000 Ti=0.3 V=0.4");
                    System.exit(1);
                }
                comp.put(tok.getKey(), tok.getValue().start());
            }
            runCalcMin(appCtx, elements, structure, model, temp, comp, requestedProp,
                    engine, new CalculationService.McsParams(mcsL, mcsNEquil, mcsNAvg));
            return;
        }

        // ── positional-arg modes ─────────────────────────────────────────────
        String mode      = args.length > 0 ? args[0].toLowerCase() : "all";
        String elements  = args.length > 1 ? args[1] : "Nb-Ti";
        String structure = args.length > 2 ? args[2] : "BCC_B2";
        String model     = args.length > 3 ? args[3] : "T";

        if (!mode.equals("type1a")
                && !mode.equals("type2") && !mode.equals("all")
                && !mode.equals("view")) {
            System.err.println("Unknown mode: " + mode);
            System.err.println("Usage: <mode> [elements] [structure] [model] [--verbose] [--engine MCS]");
            System.err.println("  mode: type1a | type2 | all | calc_min | view | api | ternary_grid | quaternary_square");
            System.err.println("  Run with --help for full usage.");
            System.exit(1);
        }

        if (mode.equals("view")) {
            viewHamiltonian(appCtx, elements, structure, model);
            return;
        }

        SystemId system = new SystemId(elements, structure, model);
        String HAMILTONIAN_ID = system.hamiltonianId();
        int numComponents = elements.split("-").length;

        System.out.println("================================================================================");
        System.out.println("                    CE THERMODYNAMICS WORKBENCH");
        System.out.println("================================================================================");
        System.out.println("Mode      : " + mode);
        System.out.println("System    : " + elements + "  /  " + structure + "  /  " + model);
        System.out.println("Hamiltonian ID: " + HAMILTONIAN_ID);

        try {
            HamiltonianStore hamiltonianStore = appCtx.getHamiltonianStore();
            CalculationService service = appCtx.getCalculationService();
            Consumer<String> sink = verbose ? System.out::println : null;

            // ── TYPE-1a: Cluster Identification ──────────────────────────────
            if (mode.equals("type1a") || mode.equals("all")) {
                if (verbose) System.out.println("\n=== TYPE-1a: Cluster Identification ===\n");

                ClusterIdentificationRequest config = ClusterIdentificationRequest.builder()
                        .numComponents(numComponents)
                        .structurePhase(structure)
                        .model(model)
                        .build();

                org.ce.model.cluster.ClusterCFIdentificationPipeline.runFullWorkflow(config, sink);
                if (verbose) System.out.println("Identification complete.");
            }

            // ── TYPE-2: Thermodynamic Calculation (temperature scan) ─────────
            if (mode.equals("type2") || mode.equals("all")) {
                if (verbose) System.out.println("\n=== TYPE-2: Thermodynamic Calculation (" + engine + ") ===\n");

                // Equiatomic composition: 1/K for elements 2..K, element 1 derived.
                List<String> elemList = system.elementList();
                Map<String, Double> comp = new LinkedHashMap<>();
                double x = 1.0 / numComponents;
                for (int i = 1; i < elemList.size(); i++) comp.put(elemList.get(i), x);

                double tStart = 1000.0, tEnd = 1000.0, tStep = 100.0;

                ModelSpecifications modelSpecs = new ModelSpecifications(elements, structure, model, engine);
                ModelSession session = service.getOrBuildSession(modelSpecs, sink);
                ConditionsScan scan = new ConditionsScan(new Range(tStart, tEnd, tStep), toRanges(comp));

                if (verbose) {
                    System.out.println("System      : " + modelSpecs);
                    System.out.println("Composition : " + comp);
                    System.out.println("T range     : " + tStart + " K to " + tEnd + " K, step " + tStep + " K\n");
                    if (engine.isMcs()) {
                        System.out.println(String.format("MCS params  : L=%d, nEquil=%d, nAvg=%d\n",
                                CalculationService.McsParams.DEFAULT.L(),
                                CalculationService.McsParams.DEFAULT.nEquil(),
                                CalculationService.McsParams.DEFAULT.nAvg()));
                    }
                }

                Property scanProperty = engine.isMcs() ? Property.ENTHALPY : Property.GIBBS_ENERGY;
                List<ThermodynamicResult> results = service.calculateScan(
                        session, scan, scanProperty, CalculationService.McsParams.DEFAULT, sink, null);
                printResult(new CalculationResult.Grid(List.of(results)));
            }

        } catch (Exception e) {
            System.err.println("\nError: " + e.getMessage());
            if (verbose) e.printStackTrace();
            System.exit(1);
        }

        System.out.println("\n================================================================================");
    }

    // =========================================================================
    // Sub-commands
    // =========================================================================

    private static void printHelp() {
        System.out.println(
                "CE Thermodynamics Workbench (expMCS) CLI\n" +
                "\n" +
                "Usage:\n" +
                "  <mode> [elements] [structure] [model] [--verbose|-v] [--engine MCS]\n" +
                "\n" +
                "Modes:\n" +
                "  calc_min            Single-point MC calculation (run 'calc_min --help' for options)\n" +
                "  view                Print stored Hamiltonian CEC terms (a, b)\n" +
                "  type1a              Cluster/orbit identification only\n" +
                "  type2               Equiatomic MC calculation at 1000 K\n" +
                "  all                 Run type1a + type2 (default when no args: all Nb-Ti BCC_B2 T)\n" +
                "  api                 JSON stdin/stdout calculation endpoint (run 'api --help')\n" +
                "  ternary_grid        JSON stdin/stdout ternary isothermal grid (run 'ternary_grid --help')\n" +
                "  quaternary_square   JSON stdin/stdout quaternary square scan (run 'quaternary_square --help')\n" +
                "  --help, -h, help    Show this help message\n" +
                "\n" +
                "Examples:\n" +
                "  calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5\n" +
                "  calc_min Nb-Ti-V-Zr BCC_A2 T 1273 Ti=0.25 V=0.25 Zr=0.25 S L=8 nEquil=1000 nAvg=2000\n" +
                "  view Nb-Ti-V-Zr BCC_A2 T_CVCF\n" +
                "\n" +
                "JVM options:\n" +
                "  -Dexpmcs.tempEciPolicy=ALLOW_LINEAR|STRICT_STATIC|STATIC_A_ONLY\n" +
                "\n" +
                "Other Gradle tasks:\n" +
                "  runWeb              Local web visual viewer\n" +
                "  runMcp              Stdio MCP JSON-RPC 2.0 server for AI agents");
    }

    private static void printCalcMinUsage(java.io.PrintStream out) {
        out.println(
                "Usage: calc_min <elements> <structure> <model> <temp> <El>=<x> [<El>=<x> ...] [G|H|S] [--verbose]\n" +
                "                 [--engine MCS] [L=<n>] [nEquil=<n>] [nAvg=<n>]\n" +
                "  e.g.  calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5\n" +
                "  e.g.  calc_min Nb-Ti-V-Zr BCC_A2 T 1273 Ti=0.25 V=0.25 Zr=0.25 S\n" +
                "  e.g.  calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5 --engine MCS L=8 nEquil=1000 nAvg=2000\n" +
                "  Model must be the bare model name (e.g. 'T'); the '_CVCF' suffix is applied internally.\n" +
                "  Any element may be omitted; its fraction is derived as 1 - sum(given).");
    }

    private static void viewHamiltonian(ExpMcsContext appCtx, String elements, String structure, String model) {
        SystemId system = new SystemId(elements, structure, model);
        String hamiltonianId = system.hamiltonianId();

        try {
            CECEntry entry = appCtx.getHamiltonianStore().load(hamiltonianId);

            System.out.println("\n=== HAMILTONIAN: " + hamiltonianId + " ===");
            System.out.println("Elements: " + entry.elements
                    + " | Structure: " + entry.structurePhase
                    + " | Model: " + entry.model);
            System.out.println(String.format("\n  %-4s  %-12s  %-14s  %-14s",
                    "Idx", "Name", "a (J/mol)", "b (J/mol/K)"));
            System.out.println("  " + "-".repeat(50));
            for (int i = 0; i < entry.cecTerms.length; i++) {
                CECEntry.CECTerm term = entry.cecTerms[i];
                System.out.println(String.format("  [%02d]  %-12s  %14.6f  %14.6f",
                        i, term.name, term.a, term.b));
            }
            System.out.println();
        } catch (Exception e) {
            System.err.println("Error loading Hamiltonian: " + e.getMessage());
            if (verbose) e.printStackTrace();
            System.exit(1);
        }
    }

    /**
     * Single-point calculation at given temperature and composition.
     */
    private static void runCalcMin(ExpMcsContext appCtx,
                                   String elements, String structure, String model,
                                   double temp, Map<String, Double> composition, Property requestedProp,
                                   EngineConfig engine, CalculationService.McsParams mcsParams) {
        try {
            if (model.toUpperCase().endsWith("_CVCF")) {
                throw new IllegalArgumentException(
                        "model must be the bare model name (e.g. 'T'), not '" + model
                        + "'. The _CVCF suffix is applied internally to the stored Hamiltonian ID.");
            }
            CalculationService service = appCtx.getCalculationService();
            Consumer<String> sink = verbose ? System.out::println : null;

            ModelSpecifications modelSpecs = new ModelSpecifications(elements, structure, model, engine);
            ModelSession session = service.getOrBuildSession(modelSpecs, sink);
            Conditions conditions = new Conditions(temp, composition);

            System.out.println("System: " + modelSpecs);
            if (engine.isMcs()) {
                System.out.println(String.format("MCS params: L=%d, nEquil=%d, nAvg=%d",
                        mcsParams.L(), mcsParams.nEquil(), mcsParams.nAvg()));
            }
            System.out.println();
            Consumer<org.ce.model.ProgressEvent> eventSink = verbose ? ev -> {
                if (ev instanceof org.ce.model.ProgressEvent.CvmIteration it) {
                    System.out.printf("  [ITER %d] G=%.6f H=%.6f S=%.6f gradNorm=%.6e cfs=%s%n",
                            it.iteration, it.gibbsEnergy, it.enthalpy, it.entropy, it.gradientNorm,
                            java.util.Arrays.toString(it.cfs));
                }
            } : null;
            ThermodynamicResult result =
                    service.calculate(session, conditions, requestedProp, mcsParams, sink, eventSink);
            printResult(new CalculationResult.Single(result));

        } catch (Exception e) {
            if (verbose) e.printStackTrace();
            else System.err.println("Error: " + e.getMessage());
        }
    }

    /** Parses "Ti=0.3" or "Ti=0.1:0.9:0.1". Returns null if not a composition token. */
    private static Map.Entry<String, Range> parseCompToken(String tok) {
        int eq = tok.indexOf('=');
        if (eq <= 0) return null;
        String sym = tok.substring(0, eq).trim();
        String val = tok.substring(eq + 1).trim();
        String[] parts = val.split(":");
        try {
            return switch (parts.length) {
                case 1 -> Map.entry(sym, Range.fixed(Double.parseDouble(parts[0])));
                case 3 -> Map.entry(sym, new Range(Double.parseDouble(parts[0]),
                                                    Double.parseDouble(parts[1]),
                                                    Double.parseDouble(parts[2])));
                default -> throw new IllegalArgumentException(
                        "Bad composition token '" + tok + "'. Use El=x or El=start:end:step");
            };
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Non-numeric mole fraction in '" + tok + "'");
        }
    }

    private static Map<String, Range> toRanges(Map<String, Double> fixed) {
        Map<String, Range> out = new LinkedHashMap<>();
        for (var e : fixed.entrySet()) out.put(e.getKey(), Range.fixed(e.getValue()));
        return out;
    }

    // =========================================================================
    // Output helpers
    // =========================================================================

    private static void printResult(CalculationResult calcResult) {
        switch (calcResult) {
            case CalculationResult.Single s ->
                System.out.print(ResultFormatter.fullBlock(s.value()));
            case CalculationResult.Grid g -> {
                List<List<ThermodynamicResult>> grid = g.values();
                List<ThermodynamicResult> flat = grid.stream().flatMap(List::stream).toList();
                System.out.print(flat.size() == 1
                        ? ResultFormatter.fullBlock(flat.get(0))
                        : ResultFormatter.table(flat));
            }
        }
    }
}
