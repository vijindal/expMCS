package org.ce.model.mcs;

import org.ce.model.PhysicsConstants;
import org.ce.model.mcs.MetropolisMC.MCResult;

import java.util.Random;
import java.util.concurrent.CancellationException;

/**
 * Semi-Grand Canonical Monte Carlo (SGMC) and Variance-Constrained SGMC (VC-SGC)
 * engine at fixed {@code (T, Δμ)} (and optional {@code κ, c}).
 *
 * <p>Trial moves flip a single site's species {@code s_old -> s_new} and accept
 * with {@code min(1, exp(-ΔΩ / (R*T)))}. For standard SGMC ({@code κ = 0}):
 * {@code Ω = E - Σ_s Δμ_s N_s}. For VC-SGC (Sadigh et al., Phys. Rev. B 85, 184203, 2012):
 * {@code Ω = E - Σ_s Δμ_s N_s + (κN/2) Σ_s (N_s/N - c_s)^2}, which for K=2 reduces
 * identically to {@code κN(x_B - c_B)^2}.
 * Returns the sampled average composition {@code <x>} in {@link MCResult#getComposition()}.</p>
 */
public final class SemiGrandCanonicalEngine implements McSimulationEngine {

    private final MCSGeometry geo;
    private final double[] deltaMu;
    private final double kappa;
    private final double[] targetComp;
    private final double R;

    public SemiGrandCanonicalEngine(MCSGeometry geo, double[] deltaMu) {
        this(geo, deltaMu, 0.0, null, PhysicsConstants.R_GAS);
    }

    public SemiGrandCanonicalEngine(MCSGeometry geo, double[] deltaMu, double R) {
        this(geo, deltaMu, 0.0, null, R);
    }

    public SemiGrandCanonicalEngine(MCSGeometry geo, double[] deltaMu, double kappa, double[] targetComp) {
        this(geo, deltaMu, kappa, targetComp, PhysicsConstants.R_GAS);
    }

    public SemiGrandCanonicalEngine(
            MCSGeometry geo, double[] deltaMu, double kappa, double[] targetComp, double R) {
        if (deltaMu == null || deltaMu.length != geo.numComp) {
            throw new IllegalArgumentException("deltaMu length must equal numComp=" + geo.numComp);
        }
        if (kappa < 0.0 || !Double.isFinite(kappa)) {
            throw new IllegalArgumentException("kappa must be finite and >= 0, got " + kappa);
        }
        if (kappa > 0.0) {
            if (targetComp == null || targetComp.length != geo.numComp) {
                throw new IllegalArgumentException("targetComp length must equal numComp=" + geo.numComp);
            }
            this.targetComp = targetComp.clone();
        } else {
            this.targetComp = null;
        }
        this.geo = geo;
        this.deltaMu = deltaMu.clone();
        this.kappa = kappa;
        this.R = R;
    }

    /**
     * Effective chemical potential vector recovered from VC-SGC average composition
     * (Sadigh et al. 2012): {@code μ_eff[s] = Δμ[s] - κ (<x[s]> - c[s])}.
     * For K=2, {@code μ_eff[1] - μ_eff[0] = (Δμ[1] - Δμ[0]) - 2κ (<x[1]> - c[1])}.
     */
    public double[] effectiveDeltaMu(double[] avgComp) {
        double[] eff = deltaMu.clone();
        if (kappa > 0.0 && targetComp != null) {
            for (int s = 0; s < eff.length; s++) {
                eff[s] -= kappa * (avgComp[s] - targetComp[s]);
            }
        }
        return eff;
    }

    @Override
    public SimulationOutput run(MCSRunner runner, SimulationSpec spec) {
        int N = geo.nSites();
        int K = geo.numComp;
        int ncf = geo.basis != null ? geo.basis.numNonPointCfs : 0;
        double T = runner.temperature();
        double invRT = 1.0 / (R * T);

        LocalEnergyModel energy = runner.energyModel();
        Random rng = new Random(spec.seed());

        LatticeConfig config;
        if (spec.initialConfig() != null && spec.initialConfig().getN() == N && spec.initialConfig().getNumComp() == K) {
            config = spec.initialConfig().copy();
        } else {
            config = new LatticeConfig(N, K);
            config.randomise(spec.composition(), rng);
        }

        double currentE = energy.totalEnergy(config);
        int[] counts = new int[K];
        double invN = 1.0 / N;
        if (kappa > 0.0) {
            for (int i = 0; i < N; i++) counts[config.getOccupation(i)]++;
        }

        for (int s = 0; s < spec.nEquil(); s++) {
            if (spec.cancellationCheck() != null && spec.cancellationCheck().getAsBoolean()) {
                throw new CancellationException("SGMC cancelled during equilibration (sweep " + s + ")");
            }
            for (int m = 0; m < N; m++) {
                int site = rng.nextInt(N);
                int oldSp = config.getOccupation(site);
                int newSp = (oldSp + 1 + rng.nextInt(K - 1)) % K;
                double dE = energy.deltaEFlip(config, site, newSp);
                double dOmega = dE - (deltaMu[newSp] - deltaMu[oldSp]);
                if (kappa > 0.0) {
                    dOmega += kappa * ((counts[newSp] * invN - targetComp[newSp])
                            - (counts[oldSp] * invN - targetComp[oldSp]) + invN);
                }
                if (dOmega <= 0.0 || rng.nextDouble() < Math.exp(-dOmega * invRT)) {
                    config.setOccupation(site, newSp);
                    currentE += dE;
                    if (kappa > 0.0) {
                        counts[oldSp]--;
                        counts[newSp]++;
                    }
                }
            }
        }

        int nAvg = spec.nAvg();
        double[] seriesE = new double[nAvg];
        double[] seriesHmix = new double[nAvg];
        double[][] seriesCF = new double[ncf][nAvg];
        double[] sumCF = new double[ncf];
        double[] sumComp = new double[K];
        double sumE = 0.0;
        long accepted = 0;
        long totalMoves = (long) nAvg * N;

        for (int s = 0; s < nAvg; s++) {
            if (spec.cancellationCheck() != null && spec.cancellationCheck().getAsBoolean()) {
                throw new CancellationException("SGMC cancelled during averaging (sweep " + s + ")");
            }
            for (int m = 0; m < N; m++) {
                int site = rng.nextInt(N);
                int oldSp = config.getOccupation(site);
                int newSp = (oldSp + 1 + rng.nextInt(K - 1)) % K;
                double dE = energy.deltaEFlip(config, site, newSp);
                double dOmega = dE - (deltaMu[newSp] - deltaMu[oldSp]);
                if (kappa > 0.0) {
                    dOmega += kappa * ((counts[newSp] * invN - targetComp[newSp])
                            - (counts[oldSp] * invN - targetComp[oldSp]) + invN);
                }
                if (dOmega <= 0.0 || rng.nextDouble() < Math.exp(-dOmega * invRT)) {
                    config.setOccupation(site, newSp);
                    currentE += dE;
                    if (kappa > 0.0) {
                        counts[oldSp]--;
                        counts[newSp]++;
                    }
                    accepted++;
                }
            }
            seriesE[s] = currentE;
            seriesHmix[s] = currentE;
            sumE += currentE;

            double[] comp = config.composition();
            for (int k = 0; k < K; k++) sumComp[k] += comp[k];

            double[] uFull = Embeddings.measureFullCVsFromConfig(
                    config, geo.cfEmbeddings, geo.pointCfEmbeddings(), geo.flatBasisMatrix, ncf, K);
            double[] vCvcf = Embeddings.applyTinvTransform(uFull, geo.basis);
            for (int l = 0; l < ncf; l++) {
                seriesCF[l][s] = vCvcf[l];
                sumCF[l] += vCvcf[l];
            }
        }

        double[] avgComp = new double[K];
        for (int k = 0; k < K; k++) avgComp[k] = sumComp[k] / nAvg;

        double[] avgCF = new double[ncf];
        for (int l = 0; l < ncf; l++) avgCF[l] = sumCF[l] / nAvg;

        double ePerSite = sumE / ((double) nAvg * N);
        MCResult result = new MCResult(
                T, avgComp, spec.nEquil(), nAvg, geo.L, N,
                (double) accepted / totalMoves, ePerSite, ePerSite,
                avgCF, seriesHmix, seriesE, seriesCF);
        return new SimulationOutput(result, config);
    }
}
