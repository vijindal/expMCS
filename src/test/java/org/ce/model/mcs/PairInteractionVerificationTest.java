package org.ce.model.mcs;

import org.ce.model.PhysicsConstants;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link PairInteractionModel} against finite-difference total energies
 * and against Woodgate et al. (2025, arXiv:2503.13235) published Wang-Landau
 * snapshots for equiatomic Al-Ti-V-Nb (static b=0, 6-shell BCC V_ij).
 */
class PairInteractionVerificationTest {

    private static final Path AL_TI_V_NB_VIJ = Path.of(
            "C:\\Users\\admin\\OneDrive - IIT BHU\\proj\\Refrences\\woodgate2025\\b2_rsas\\05_wang-landau\\AlTiVNb\\AlTiVNb_V_ijs.txt");

    @Test
    void deltaEFlipAndExchangeMatchTotalEnergy() throws Exception {
        Assumptions.assumeTrue(Files.exists(AL_TI_V_NB_VIJ), "Reference V_ij file not present");
        double[][][] v = PairInteractionModel.loadBrawlVij(AL_TI_V_NB_VIJ, 4, 6);
        PairInteractionModel model = new PairInteractionModel(6, 4, v); // L=6, N=432
        LatticeConfig cfg = new LatticeConfig(model.nSites(), 4);
        Random rng = new Random(42L);
        cfg.randomise(new double[]{0.25, 0.25, 0.25, 0.25}, rng);

        // Verify deltaEFlip
        for (int t = 0; t < 25; t++) {
            int site = rng.nextInt(model.nSites());
            int oldSp = cfg.getOccupation(site);
            int newSp = (oldSp + 1 + rng.nextInt(3)) % 4;
            double e0 = model.totalEnergy(cfg);
            double dE = model.deltaEFlip(cfg, site, newSp);
            cfg.setOccupation(site, newSp);
            double e1 = model.totalEnergy(cfg);
            assertEquals(e1 - e0, dE, 1e-7, "deltaEFlip mismatch at trial " + t);
        }

        // Verify deltaEExchange (including direct neighbor pairs)
        for (int t = 0; t < 25; t++) {
            int i = rng.nextInt(model.nSites());
            int j = (i + 1 + rng.nextInt(15)) % model.nSites();
            int spI = cfg.getOccupation(i);
            int spJ = cfg.getOccupation(j);
            double e0 = model.totalEnergy(cfg);
            double dE = model.deltaEExchange(cfg, i, j);
            cfg.setOccupation(i, spJ);
            cfg.setOccupation(j, spI);
            double e1 = model.totalEnergy(cfg);
            assertEquals(e1 - e0, dE, 1e-7, "deltaEExchange mismatch at trial " + t);
        }
    }

    @Test
    void alTiVNbReproducesWoodgate2025WangLandau() throws Exception {
        Assumptions.assumeTrue(Files.exists(AL_TI_V_NB_VIJ), "Reference V_ij file not present");
        double[][][] v = PairInteractionModel.loadBrawlVij(AL_TI_V_NB_VIJ, 4, 6);
        int L = 6; // N=432 sites (supercell >= 2*L=12 > 4 so all 6 BCC shells are image-free)
        PairInteractionModel model = new PairInteractionModel(L, 4, v);
        int N = model.nSites();
        Random rng = new Random(2025L);

        // Reference energies from Woodgate et al. (2025) Wang-Landau snapshots (N=5488):
        //   T=4000 K: E/atom = -1610.8 J/mol, B2 eta ~ [0.007, 0.015, 0.004, 0.011]
        //   T= 800 K: E/atom = -10018.0 J/mol, B2 eta ~ [0.497, 0.484, 0.284, 0.270]
        double[] refT = {4000.0, 800.0};
        double[] refE = {-1610.8, -10018.0};

        LatticeConfig cfg = new LatticeConfig(N, 4);
        cfg.randomise(new double[]{0.25, 0.25, 0.25, 0.25}, rng);
        double curE = model.totalEnergy(cfg);

        for (int ti = 0; ti < refT.length; ti++) {
            double T = refT[ti];
            double invRT = 1.0 / (PhysicsConstants.R_GAS * T);
            int nEquil = (T < 1000.0) ? 1500 : 400;
            int nAvg = (T < 1000.0) ? 1000 : 600;
            for (int s = 0; s < nEquil; s++) {
                curE = sweep(model, cfg, curE, invRT, rng);
            }
            double sumE = 0.0;
            for (int s = 0; s < nAvg; s++) {
                curE = sweep(model, cfg, curE, invRT, rng);
                sumE += curE;
            }
            double ePerAtom = sumE / ((double) nAvg * N);
            double[] eta = b2Eta(cfg, L);
            System.out.printf("[Woodgate 2025 AlTiVNb] T=%.0f K | ref E=%.1f J/mol | expMCS E=%.1f J/mol | B2 eta=[%.3f, %.3f, %.3f, %.3f]%n",
                    T, refE[ti], ePerAtom, eta[0], eta[1], eta[2], eta[3]);

            assertEquals(refE[ti], ePerAtom, 900.0,
                    "AlTiVNb energy mismatch vs Woodgate 2025 at T=" + T);
            if (T == 4000.0) {
                assertTrue(eta[0] < 0.2 && eta[1] < 0.2, "T=4000 K should be disordered A2");
            } else {
                assertTrue(eta[0] > 0.35 && eta[1] > 0.35, "T=800 K should exhibit strong B2 Al/Ti ordering");
            }
        }
    }

    private static double sweep(PairInteractionModel model, LatticeConfig cfg, double curE, double invRT, Random rng) {
        int N = cfg.getN();
        for (int m = 0; m < N; m++) {
            int i = rng.nextInt(N);
            int j = rng.nextInt(N);
            int spI = cfg.getOccupation(i);
            int spJ = cfg.getOccupation(j);
            if (spI == spJ) continue;
            double dE = model.deltaEExchange(cfg, i, j);
            if (dE <= 0.0 || rng.nextDouble() < Math.exp(-dE * invRT)) {
                cfg.setOccupation(i, spJ);
                cfg.setOccupation(j, spI);
                curE += dE;
            }
        }
        return curE;
    }

    private static double[] b2Eta(LatticeConfig cfg, int L) {
        int[][] counts = new int[2][4];
        int[] nSub = new int[2];
        int idx = 0;
        for (int x = 0; x < L; x++) {
            for (int y = 0; y < L; y++) {
                for (int z = 0; z < L; z++) {
                    counts[0][cfg.getOccupation(idx++)]++; nSub[0]++;
                    counts[1][cfg.getOccupation(idx++)]++; nSub[1]++;
                }
            }
        }
        double[] eta = new double[4];
        for (int c = 0; c < 4; c++) {
            eta[c] = Math.abs((double) counts[0][c] / nSub[0] - (double) counts[1][c] / nSub[1]);
        }
        return eta;
    }
}
