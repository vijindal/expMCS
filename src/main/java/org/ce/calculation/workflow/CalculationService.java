package org.ce.calculation.workflow;

import org.ce.calculation.CalculationDescriptor.*;
import org.ce.calculation.CalculationResult;
import org.ce.calculation.Conditions;
import org.ce.calculation.ConditionsScan;
import org.ce.calculation.workflow.thermo.ThermodynamicIntegrator;
import org.ce.calculation.workflow.thermo.ThermodynamicWorkflow;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.ProgressEvent;
import org.ce.model.ThermodynamicResult;
import org.ce.model.mcs.LatticeConfig;
import org.ce.model.storage.Workspace.SystemId;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Central service for thermodynamic calculations and parameter scans.
 *
 * <p>{@link #calculate} / {@link #calculateScan} are the single named entry point —
 * the one call CLI, GUI, and any external Java caller all route through, mirroring
 * pycalphad's {@code equilibrium(dbf, comps, phases, conditions)}. {@link #execute}
 * remains as the metadata-driven entry point used by the GUI's dynamic form
 * ({@link Registry}); it delegates to {@link #calculateScan} internally, so there is
 * exactly one calculation code path underneath both.</p>
 */
public class CalculationService {

    private final ModelSession.Builder  sessionBuilder;
    private final ThermodynamicWorkflow thermoWorkflow;
    private ModelSession cachedSession = null;

    public CalculationService(ModelSession.Builder sessionBuilder, ThermodynamicWorkflow thermoWorkflow) {
        this.sessionBuilder = sessionBuilder;
        this.thermoWorkflow = thermoWorkflow;
    }

    /** Algorithm parameters for the MCS engine. Not physical conditions. */
    public record McsParams(int L, int nEquil, int nAvg, Long seed, boolean replicaExchange) {
        public static final McsParams DEFAULT = new McsParams(4, 1000, 2000, null, false);
        public McsParams(int L, int nEquil, int nAvg) { this(L, nEquil, nAvg, null, false); }
        public McsParams(int L, int nEquil, int nAvg, Long seed) { this(L, nEquil, nAvg, seed, false); }
    }

    /** Single calculation point — the named entry point external callers use directly. */
    public ThermodynamicResult calculate(ModelSession session, Conditions conditions, Property property,
            McsParams mcsParams, Consumer<String> textSink, Consumer<ProgressEvent> eventSink) throws Exception {
        double[] x = conditions.resolveComposition(session.elements());
        return thermoWorkflow.runCalculation(session, new ThermodynamicWorkflow.Request(
                conditions.temperature(), x, property, textSink, eventSink,
                mcsParams.L(), mcsParams.nEquil(), mcsParams.nAvg(), mcsParams.seed(), null));
    }

    public ThermodynamicResult calculate(ModelSession session, Conditions conditions, Property property,
            Consumer<String> textSink, Consumer<ProgressEvent> eventSink) throws Exception {
        return calculate(session, conditions, property, McsParams.DEFAULT, textSink, eventSink);
    }

    /** Conditions scan — one call, returns every point (warm-starting or REMC, plus TI for T-scans). */
    public List<ThermodynamicResult> calculateScan(ModelSession session, ConditionsScan scan, Property property,
            McsParams mcsParams, Consumer<String> textSink, Consumer<ProgressEvent> eventSink) throws Exception {
        scan.validateAgainst(session.elements()); // fail-fast before running anything

        if (mcsParams.replicaExchange() && scan.pointCount() >= 2) {
            double[] firstX = scan.pointAt(0).resolveComposition(session.elements());
            boolean sameComp = true;
            double[] temps = new double[scan.pointCount()];
            temps[0] = scan.pointAt(0).temperature();
            for (int i = 1; i < scan.pointCount(); i++) {
                Conditions c = scan.pointAt(i);
                temps[i] = c.temperature();
                if (!Arrays.equals(firstX, c.resolveComposition(session.elements()))) {
                    sameComp = false;
                    break;
                }
            }
            if (sameComp) {
                List<ThermodynamicResult> remcOut = thermoWorkflow.runTemperatureScanRemc(
                        session, temps, firstX, property,
                        mcsParams.L(), mcsParams.nEquil(), mcsParams.nAvg(), mcsParams.seed(),
                        textSink, eventSink);
                warnIfTempDependentTi(session, textSink);
                return ThermodynamicIntegrator.integrateTemperatureScan(remcOut);
            }
        }

        List<ThermodynamicResult> out = new ArrayList<>();
        LatticeConfig prevConfig = null;
        double[] prevX = null;
        boolean constantComposition = true;
        for (int i = 0; i < scan.pointCount(); i++) {
            Conditions c = scan.pointAt(i);
            double[] x = c.resolveComposition(session.elements());
            if (prevX != null && !Arrays.equals(prevX, x)) {
                constantComposition = false;
                prevConfig = null;
            }
            ThermodynamicWorkflow.StepOutput step = thermoWorkflow.runCalculationWithState(
                    session,
                    new ThermodynamicWorkflow.Request(
                            c.temperature(), x, property, textSink, eventSink,
                            mcsParams.L(), mcsParams.nEquil(), mcsParams.nAvg(),
                            mcsParams.seed(), prevConfig, null));
            out.add(step.result());
            prevConfig = step.finalConfig();
            prevX = x;
            if (eventSink != null) {
                eventSink.accept(new ProgressEvent.ScanPoint(i + 1, scan.pointCount()));
            }
        }
        if (constantComposition && out.size() >= 2) {
            warnIfTempDependentTi(session, textSink);
            return ThermodynamicIntegrator.integrateTemperatureScan(out);
        }
        return out;
    }

    private static void warnIfTempDependentTi(ModelSession session, Consumer<String> textSink) {
        if (session.cecEntry != null && session.cecEntry.hasTemperatureDependentTerms()) {
            String msg = "  [WARNING] Thermodynamic Integration is running on a temperature-dependent CEC (b != 0): "
                    + "integrated G/S uses E(T)=a+b*T rather than pure enthalpy H=a (see van de Walle & Ceder 2002).";
            if (textSink != null) textSink.accept(msg);
            java.util.logging.Logger.getLogger(CalculationService.class.getName()).warning(msg.trim());
        }
    }

    /** Semi-Grand Canonical MC single point or temperature scan at fixed {@code deltaMu}. */
    public List<ThermodynamicResult> calculateSemiGrandScan(
            ModelSession session,
            ConditionsScan scan,
            double[] deltaMu,
            McsParams mcsParams,
            Consumer<String> textSink,
            Consumer<ProgressEvent> eventSink) throws Exception {
        scan.validateAgainst(session.elements());
        List<ThermodynamicResult> out = new ArrayList<>();
        LatticeConfig prevConfig = null;
        for (int i = 0; i < scan.pointCount(); i++) {
            Conditions c = scan.pointAt(i);
            double[] x0 = c.resolveComposition(session.elements());
            ThermodynamicWorkflow.StepOutput step = thermoWorkflow.runSemiGrand(
                    session, c.temperature(), x0, deltaMu, Property.ENTHALPY,
                    mcsParams.L(), mcsParams.nEquil(), mcsParams.nAvg(), mcsParams.seed(),
                    prevConfig, textSink, eventSink);
            out.add(step.result());
            prevConfig = step.finalConfig();
            if (eventSink != null) {
                eventSink.accept(new ProgressEvent.ScanPoint(i + 1, scan.pointCount()));
            }
        }
        return out;
    }

    public List<ThermodynamicResult> calculateScan(ModelSession session, ConditionsScan scan, Property property,
            Consumer<String> textSink, Consumer<ProgressEvent> eventSink) throws Exception {
        return calculateScan(session, scan, property, McsParams.DEFAULT, textSink, eventSink);
    }

    public CalculationResult execute(ModelSpecifications modelSpecs, JobSpecifications jobSpecs,
                                    Consumer<String> textSink, Consumer<ProgressEvent> eventSink) throws Exception {

        if (textSink != null) {
            textSink.accept("\n  [Workflow] Stage 1: Loading Specifications...");
            textSink.accept(String.format("    > Model: %s / %s / %s [%s]",
                    modelSpecs.elements(), modelSpecs.structure(), modelSpecs.modelName(), modelSpecs.engineConfig()));
            textSink.accept(String.format("    > Job:   %s in %s mode",
                    jobSpecs.getProperty().displayName, jobSpecs.getMode().displayName));

            ConditionsScan scanPreview = jobSpecs.get(Parameter.CONDITIONS_SCAN)
                    .map(ConditionsScan.class::cast)
                    .orElse(null);
            if (scanPreview != null) {
                textSink.accept(String.format("      - T: %s", scanPreview.temperature()));
                textSink.accept(String.format("      - x: %s", scanPreview.composition()));
            }

            if (modelSpecs.engineConfig().isMcs()) {
                textSink.accept(String.format("      - L: %s", (Integer) jobSpecs.getOrDefault(Parameter.MCS_L)));
                textSink.accept(String.format("      - Equil: %s sweeps", (Integer) jobSpecs.getOrDefault(Parameter.MCS_NEQUIL)));
                textSink.accept(String.format("      - Avg: %s sweeps", (Integer) jobSpecs.getOrDefault(Parameter.MCS_NAVG)));
            }
        }

        ModelSession session = getOrBuildSession(modelSpecs, textSink);

        return switch (jobSpecs.getMode()) {
            case ANALYSIS -> runAnalysis(session, jobSpecs, textSink, eventSink);
        };
    }

    private CalculationResult.Grid runAnalysis(ModelSession session, JobSpecifications jobSpecs,
                                              Consumer<String> textSink, Consumer<ProgressEvent> eventSink) throws Exception {

        ConditionsScan scan = jobSpecs.get(Parameter.CONDITIONS_SCAN)
                .map(ConditionsScan.class::cast)
                .orElseGet(() -> {
                    Conditions c = jobSpecs.get(Parameter.COMPOSITION)
                            .map(Conditions.class::cast)
                            .orElseThrow(() -> new IllegalStateException(
                                    "No conditions specified (neither COMPOSITION nor CONDITIONS_SCAN set)."));
                    return ConditionsScan.fixedAt(c);
                });

        Long seed = jobSpecs.<Long>get(Parameter.MCS_SEED).orElse(null);
        boolean remc = Boolean.TRUE.equals(jobSpecs.<Boolean>getOrDefault(Parameter.MCS_REMC));
        McsParams mcsParams = new McsParams(
                jobSpecs.getOrDefault(Parameter.MCS_L),
                jobSpecs.getOrDefault(Parameter.MCS_NEQUIL),
                jobSpecs.getOrDefault(Parameter.MCS_NAVG),
                seed,
                remc);

        List<ThermodynamicResult> points =
                calculateScan(session, scan, jobSpecs.getProperty(), mcsParams, textSink, eventSink);

        // Grid is 1-D today (single varying axis); wrap as a single row.
        List<List<ThermodynamicResult>> grid = new ArrayList<>();
        grid.add(points);
        return new CalculationResult.Grid(grid);
    }

    public synchronized ModelSession getOrBuildSession(ModelSpecifications modelSpecs, Consumer<String> textSink) throws Exception {
        SystemId systemId = new SystemId(modelSpecs.elements(), modelSpecs.structure(), modelSpecs.modelName());
        EngineConfig engineConfig = modelSpecs.engineConfig();

        if (cachedSession != null && cachedSession.systemId.equals(systemId) && cachedSession.engineConfig == engineConfig) {
            if (textSink != null) {
                textSink.accept("  [Session] Reusing cached session: " + cachedSession.label());
            }
            return cachedSession;
        }

        if (textSink != null) {
            textSink.accept("  [Session] Building new session for " + modelSpecs.elements() + " / " + modelSpecs.structure() + " / " + modelSpecs.modelName());
        }
        cachedSession = sessionBuilder.build(systemId, engineConfig, textSink);
        return cachedSession;
    }

    public synchronized ModelSession getLastCachedSession() { return cachedSession; }

    public org.ce.model.mcs.MCSGeometry getCachedMcsGeometry() {
        return thermoWorkflow.getCachedGeometry();
    }
}
