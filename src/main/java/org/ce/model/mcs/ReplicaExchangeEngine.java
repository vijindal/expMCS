package org.ce.model.mcs;

import org.ce.model.ModelSession;
import org.ce.model.PhysicsConstants;
import org.ce.model.ProgressEvent;
import org.ce.model.mcs.MetropolisMC.MCResult;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Parallel Tempering / Replica Exchange Monte Carlo (REMC) across a ladder of
 * temperatures {@code T_0 < T_1 < ... < T_{M-1}}.
 *
 * <p>Each replica runs canonical Metropolis sweeps between adjacent-replica
 * exchange attempts, using the exact swap criterion for temperature-dependent
 * Hamiltonians:
 * {@code Δ = β_k (E_k(σ_{k+1}) - E_k(σ_k)) + β_{k+1} (E_{k+1}(σ_k) - E_{k+1}(σ_{k+1}))}.</p>
 */
public final class ReplicaExchangeEngine {

    public enum SwapCriterion {
        /**
         * Exact detailed-balance criterion for temperature-dependent Hamiltonians:
         * {@code Δ = β_k (E_k(σ_{k+1}) - E_k(σ_k)) + β_{k+1} (E_{k+1}(σ_k) - E_{k+1}(σ_{k+1}))}.
         */
        EXACT_T_DEPENDENT,
        /**
         * Static-Hamiltonian parallel-tempering approximation (for ablation/bias studies):
         * {@code Δ = (β_k - β_{k+1}) (E_{k+1}(σ_{k+1}) - E_k(σ_k))}.
         */
        NAIVE_STATIC
    }

    public record RemcResult(
            List<McSimulationEngine.SimulationOutput> replicas,
            double swapAcceptanceRate) {}

    private final MCSGeometry geo;
    private final double R;
    private final SwapCriterion swapCriterion;

    public ReplicaExchangeEngine(MCSGeometry geo) {
        this(geo, PhysicsConstants.R_GAS, SwapCriterion.EXACT_T_DEPENDENT);
    }

    public ReplicaExchangeEngine(MCSGeometry geo, double R) {
        this(geo, R, SwapCriterion.EXACT_T_DEPENDENT);
    }

    public ReplicaExchangeEngine(MCSGeometry geo, double R, SwapCriterion swapCriterion) {
        this.geo = geo;
        this.R = R;
        this.swapCriterion = swapCriterion != null ? swapCriterion : SwapCriterion.EXACT_T_DEPENDENT;
    }

    public RemcResult run(
            ModelSession session,
            double[] temperatures,
            double[] composition,
            int nEquilRounds,
            int nAvgRounds,
            int sweepsPerExchange,
            long seed,
            BooleanSupplier cancellationCheck) {
        return run(session, temperatures, composition, nEquilRounds, nAvgRounds,
                sweepsPerExchange, seed, cancellationCheck, null);
    }

    public RemcResult run(
            ModelSession session,
            double[] temperatures,
            double[] composition,
            int nEquilRounds,
            int nAvgRounds,
            int sweepsPerExchange,
            long seed,
            BooleanSupplier cancellationCheck,
            Consumer<ProgressEvent> eventSink) {

        if (temperatures == null || temperatures.length < 2) {
            throw new IllegalArgumentException("REMC requires at least 2 temperatures");
        }
        int M = temperatures.length;
        double[] sortedT = temperatures.clone();
        Arrays.sort(sortedT);

        int N = geo.nSites();
        int K = geo.numComp;
        int ncf = geo.basis != null ? geo.basis.numNonPointCfs : 0;
        Random rng = new Random(seed);

        MCSRunner[] runners = new MCSRunner[M];
        LocalEnergyModel[] models = new LocalEnergyModel[M];
        LatticeConfig[] configs = new LatticeConfig[M];
        double[] currentE = new double[M];
        for (int k = 0; k < M; k++) {
            runners[k] = MCSRunner.forTemperature(geo, session, sortedT[k], null);
            models[k] = runners[k].energyModel();
            configs[k] = new LatticeConfig(N, K);
            configs[k].randomise(composition, new Random(rng.nextLong()));
            currentE[k] = models[k].totalEnergy(configs[k]);
        }

        // Accumulators for averaging rounds
        double[][] seriesE = new double[M][nAvgRounds];
        double[][] seriesH = new double[M][nAvgRounds];
        double[][][] seriesCF = new double[M][ncf][nAvgRounds];
        double[][] sumCF = new double[M][ncf];
        double[] sumE = new double[M];
        long[] moveAccepted = new long[M];
        long swapAttempts = 0;
        long swapAccepted = 0;

        int totalRounds = nEquilRounds + nAvgRounds;
        if (eventSink != null) {
            eventSink.accept(new ProgressEvent.EngineStart("REMC", totalRounds));
        }
        int reportStride = Math.max(1, totalRounds / 10);
        for (int round = 0; round < totalRounds; round++) {
            if (cancellationCheck != null && cancellationCheck.getAsBoolean()) {
                throw new CancellationException("REMC cancelled at round " + round);
            }

            // Parallel canonical sweeps across all replicas
            final int roundIdx = round;
            java.util.stream.IntStream.range(0, M).parallel().forEach(k -> {
                Random localRng = new Random(seed ^ (roundIdx * 0x9E3779B97F4A7C15L + k * 31L));
                double invRT = 1.0 / (R * sortedT[k]);
                LatticeConfig cfg = configs[k];
                LocalEnergyModel em = models[k];
                double eLoc = currentE[k];
                for (int s = 0; s < sweepsPerExchange; s++) {
                    for (int m = 0; m < N; m++) {
                        int i = localRng.nextInt(N);
                        int j = localRng.nextInt(N);
                        int occI = cfg.getOccupation(i);
                        int occJ = cfg.getOccupation(j);
                        if (occI == occJ) continue;
                        double dE = em.deltaEExchange(cfg, i, j);
                        if (dE <= 0.0 || localRng.nextDouble() < Math.exp(-dE * invRT)) {
                            cfg.setOccupation(i, occJ);
                            cfg.setOccupation(j, occI);
                            eLoc += dE;
                            if (roundIdx >= nEquilRounds) moveAccepted[k]++;
                        }
                    }
                }
                currentE[k] = eLoc;
            });

            // Alternate even/odd adjacent replica swap attempts
            int parity = round & 1;
            for (int k = parity; k + 1 < M; k += 2) {
                swapAttempts++;
                double eKK = currentE[k];
                double eK1K1 = currentE[k + 1];
                double betaK = 1.0 / (R * sortedT[k]);
                double betaK1 = 1.0 / (R * sortedT[k + 1]);
                double delta;
                double eKK1 = Double.NaN;
                double eK1K = Double.NaN;
                if (swapCriterion == SwapCriterion.EXACT_T_DEPENDENT) {
                    eKK1 = models[k].totalEnergy(configs[k + 1]);
                    eK1K = models[k + 1].totalEnergy(configs[k]);
                    delta = betaK * (eKK1 - eKK) + betaK1 * (eK1K - eK1K1);
                } else {
                    delta = (betaK - betaK1) * (eK1K1 - eKK);
                }
                if (delta <= 0.0 || rng.nextDouble() < Math.exp(-delta)) {
                    LatticeConfig tmp = configs[k];
                    configs[k] = configs[k + 1];
                    configs[k + 1] = tmp;
                    if (swapCriterion == SwapCriterion.EXACT_T_DEPENDENT) {
                        currentE[k] = eKK1;
                        currentE[k + 1] = eK1K;
                    } else {
                        currentE[k] = models[k].totalEnergy(configs[k]);
                        currentE[k + 1] = models[k + 1].totalEnergy(configs[k + 1]);
                    }
                    swapAccepted++;
                }
            }

            if (eventSink != null) {
                double[] eps = new double[M];
                for (int k = 0; k < M; k++) eps[k] = currentE[k] / N;
                eventSink.accept(new ProgressEvent.ReplicaEnergies(
                        round + 1, totalRounds, round < nEquilRounds, sortedT.clone(), eps));
            }

            if (round >= nEquilRounds) {
                int avgIdx = round - nEquilRounds;
                for (int k = 0; k < M; k++) {
                    double e = currentE[k];
                    seriesE[k][avgIdx] = e;
                    seriesH[k][avgIdx] = e;
                    sumE[k] += e;
                    double[] uFull = Embeddings.measureFullCVsFromConfig(
                            configs[k], geo.cfEmbeddings, geo.pointCfEmbeddings(), geo.flatBasisMatrix, ncf, K);
                    double[] vCvcf = Embeddings.applyTinvTransform(uFull, geo.basis);
                    for (int l = 0; l < ncf; l++) {
                        seriesCF[k][l][avgIdx] = vCvcf[l];
                        sumCF[k][l] += vCvcf[l];
                    }
                }
            }

            if (eventSink != null && ((round + 1) % reportStride == 0 || round + 1 == totalRounds)) {
                double rate = swapAttempts > 0 ? (double) swapAccepted / swapAttempts : 0.0;
                eventSink.accept(new ProgressEvent.McSweep(
                        round + 1, totalRounds, Double.NaN, rate, round < nEquilRounds, null));
            }
        }

        List<McSimulationEngine.SimulationOutput> outputs = new ArrayList<>(M);
        long totalMovesPerReplica = (long) nAvgRounds * sweepsPerExchange * N;
        for (int k = 0; k < M; k++) {
            double[] avgCF = new double[ncf];
            for (int l = 0; l < ncf; l++) avgCF[l] = sumCF[k][l] / nAvgRounds;
            double ePerSite = sumE[k] / ((double) nAvgRounds * N);
            MCResult r = new MCResult(
                    sortedT[k], composition, (long) nEquilRounds * sweepsPerExchange,
                    (long) nAvgRounds * sweepsPerExchange, geo.L, N,
                    (double) moveAccepted[k] / totalMovesPerReplica,
                    ePerSite, ePerSite, avgCF, seriesH[k], seriesE[k], seriesCF[k]);
            outputs.add(new McSimulationEngine.SimulationOutput(r, configs[k]));
        }

        double swapRate = swapAttempts > 0 ? (double) swapAccepted / swapAttempts : 0.0;
        return new RemcResult(outputs, swapRate);
    }
}
