package org.ce.model.mcs;

import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.PhysicsConstants;
import org.ce.model.cluster.ClusterPrimitives.Vector3D;
import org.ce.model.storage.DataStore;
import org.ce.model.storage.Workspace;
import org.ce.model.storage.Workspace.SystemId;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link DiffuseScatteringCalculator}: exact q=0 and row-sum conservation rules,
 * Laue monotonic powder limit, and BCC B2 H-point (0,0,1) superlattice peak matching
 * Woodgate et al. (2025, arXiv:2503.13235) AlTiVNb reciprocal-space data.
 */
class DiffuseScatteringTest {

    private static final Path AL_TI_V_NB_VIJ = Path.of(
            "C:\\Users\\admin\\OneDrive - IIT BHU\\proj\\Refrences\\woodgate2025\\b2_rsas\\05_wang-landau\\AlTiVNb\\AlTiVNb_V_ijs.txt");

    @Test
    void exactSumRulesAndLauePowderLimit() throws Exception {
        Workspace ws = new Workspace();
        ModelSession session = new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Nb-Ti-V-Zr", "BCC_A2", "T"), EngineConfig.MCS, null);
        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        LatticeConfig cfg = new LatticeConfig(geo.nSites(), 4);
        cfg.randomise(new double[]{0.25, 0.25, 0.25, 0.25}, new Random(13L));

        // 1. q = (0,0,0) vanishes identically by species conservation
        double[][] s0 = DiffuseScatteringCalculator.partialStructureFactor(geo.positions, cfg, 0.0, 0.0, 0.0);
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) {
                assertEquals(0.0, s0[a][b], 1e-12);
            }
        }

        // 2. Species row-sum rule: Σ_β S_αβ(q) == 0 for arbitrary q
        double[][] sq = DiffuseScatteringCalculator.partialStructureFactor(geo.positions, cfg, 0.25, 0.5, 0.75);
        for (int a = 0; a < 4; a++) {
            double rowSum = 0.0;
            for (int b = 0; b < 4; b++) rowSum += sq[a][b];
            assertEquals(0.0, rowSum, 1e-12, "Row sum rule violated for species " + a);
        }

        // 3. Powder Debye limit at alpha = 0 equals exact Laue monotonic background
        double[] x = {0.25, 0.25, 0.25, 0.25};
        double[] f = {41.0, 22.0, 23.0, 40.0}; // Z(Nb, Ti, V, Zr)
        double[] q = {0.5, 1.5, 3.0, 5.0};
        double[] r = {2.84, 3.28};
        int[] z = {8, 6};
        double[][][] zeroAlpha = new double[2][4][4];
        double[] I = DiffuseScatteringCalculator.powderIntensity(q, x, f, r, z, zeroAlpha);
        double expectedLaue = 0.0;
        for (int i = 0; i < 4; i++) {
            for (int j = i + 1; j < 4; j++) {
                expectedLaue += x[i] * x[j] * (f[i] - f[j]) * (f[i] - f[j]);
            }
        }
        for (double val : I) assertEquals(expectedLaue, val, 1e-10);
    }

    @Test
    void alTiVNbB2OrderingPeaksAtHPointMatchingWoodgate2025() throws Exception {
        Assumptions.assumeTrue(Files.exists(AL_TI_V_NB_VIJ), "Reference V_ij file not present");
        double[][][] v = PairInteractionModel.loadBrawlVij(AL_TI_V_NB_VIJ, 4, 6);
        int L = 6;
        PairInteractionModel model = new PairInteractionModel(L, 4, v);
        List<Vector3D> positions = buildBccPositions(L);
        int N = model.nSites();
        Random rng = new Random(2025L);
        LatticeConfig cfg = new LatticeConfig(N, 4);
        cfg.randomise(new double[]{0.25, 0.25, 0.25, 0.25}, rng);

        // Equilibrate into B2 ordered state at T = 800 K
        double invRT = 1.0 / (PhysicsConstants.R_GAS * 800.0);
        for (int s = 0; s < 1500; s++) {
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
                }
            }
        }

        // Woodgate et al. (2025) s2abofq exhibits its global ordering instability at H = (0,0,1).
        // Real-world physics check: X-rays are nearly blind to B2 (Al,Nb)(Ti,V) because the
        // sublattice-averaged Z cancels (0.5*13 + 0.27*41 ≈ 0.48*22 + 0.29*23), whereas coherent
        // neutron scattering lengths (Sears 1992: Al=+3.449, Ti=-3.438, V=-0.3824, Nb=+7.054 fm)
        // produce a massive B2 H=(0,0,1) superlattice peak.
        double[] fXray = {13.0, 22.0, 23.0, 41.0};
        double[] bNeutron = {3.449, -3.438, -0.3824, 7.054};
        double iXrayH = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0.0, 0.0, 1.0, fXray);
        double iNeutH = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0.0, 0.0, 1.0, bNeutron);
        double iNeutOff = DiffuseScatteringCalculator.diffuseIntensity(positions, cfg, 0.0, 0.0, 0.5, bNeutron);
        double[][] sH = DiffuseScatteringCalculator.partialStructureFactor(positions, cfg, 0.0, 0.0, 1.0);

        System.out.printf("[Diffuse S(q) AlTiVNb 800K] X-ray I(H)=%.2f | Neutron I(H)=%.1f vs I(0,0,0.5)=%.2f | S_AlTi(H)=%.3f S_AlNb(H)=%.3f%n",
                iXrayH, iNeutH, iNeutOff, sH[0][1], sH[0][3]);

        assertTrue(iNeutH > 50.0 * iNeutOff, "Neutron B2 superlattice intensity must peak sharply at H=(0,0,1)");
        assertTrue(iXrayH < 5.0, "X-ray B2 (0,0,1) peak should be nearly extinct due to (Al,Nb)/(Ti,V) Z cancellation");
        assertTrue(sH[0][1] < -10.0, "Al and Ti must strongly occupy opposite B2 sublattices (S_AlTi(H) << 0)");
        assertTrue(sH[0][3] > +5.0, "Al and Nb must share the same B2 sublattice (S_AlNb(H) >> 0)");

        // 2-D (h, 0, l) reciprocal slice sanity check
        double[][] slice = DiffuseScatteringCalculator.slice2D(
                positions, cfg, bNeutron,
                new double[]{0.0, 0.0, 0.0},
                new double[]{1.0, 0.0, 0.0},
                new double[]{0.0, 0.0, 1.0},
                5, 5);
        assertEquals(5, slice.length);
        assertEquals(iNeutH, slice[2][4], 1e-9);
    }

    private static List<Vector3D> buildBccPositions(int L) {
        List<Vector3D> pos = new java.util.ArrayList<>(2 * L * L * L);
        for (int x = 0; x < L; x++) {
            for (int y = 0; y < L; y++) {
                for (int z = 0; z < L; z++) {
                    pos.add(new Vector3D(x, y, z));
                    pos.add(new Vector3D(x + 0.5, y + 0.5, z + 0.5));
                }
            }
        }
        return pos;
    }
}
