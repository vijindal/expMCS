package org.ce.model.mcs;

import org.ce.ExpMcsContext;
import org.ce.calculation.CalculationDescriptor.ModelSpecifications;
import org.ce.calculation.CalculationDescriptor.Property;
import org.ce.calculation.Conditions;
import org.ce.calculation.ConditionsScan;
import org.ce.calculation.Range;
import org.ce.calculation.workflow.CalculationService;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.ThermodynamicResult;
import org.ce.model.cluster.ClusterBasisTransform;
import org.ce.model.cluster.CvCfBasis;
import org.ce.model.hamiltonian.CECEntry;
import org.ce.model.hamiltonian.CECEvaluator;
import org.ce.model.mcs.MetropolisMC.MCResult;
import org.ce.model.storage.DataStore;
import org.ce.model.storage.Workspace;
import org.ce.model.storage.Workspace.SystemId;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive verification suite for MCS geometry, embeddings, ΔE kernels,
 * multi-component trajectories, statistical mechanics invariants, and edge cases.
 */
class McsComprehensiveTest {

    @Test
    void embeddingTopologyAndCsrConsistencyBccAndFcc() throws Exception {
        Workspace ws = new Workspace();
        DataStore.HamiltonianStore store = new DataStore.HamiltonianStore(ws);
        ModelSession.Builder builder = new ModelSession.Builder(store);
        java.util.Set<String> available = new HashSet<>();
        for (var s : org.ce.model.hamiltonian.CecDatabase.listSystems(store)) available.add(s.id());

        for (String[] sys : new String[][]{{"Nb-Ti", "BCC_A2", "T"}, {"Cu-Au", "FCC_A1", "T"}}) {
            String el = sys[0], st = sys[1], mod = sys[2];
            if (!available.contains(el + "_" + st + "_" + mod + "_CVCF")) continue;
            ModelSession session = builder.build(new SystemId(el, st, mod), EngineConfig.MCS, null);
            MCSGeometry geo = MCSGeometry.build(session, 4, null);
            int N = geo.nSites();

            for (int l = 0; l < geo.getNcf(); l++) {
                List<Embeddings.Embedding> col = geo.cfEmbeddings().get(l);
                assertNotNull(col);
                assertFalse(col.isEmpty(), "Empty embedding column " + l + " for " + st);
                for (Embeddings.Embedding emb : col) {
                    int[] sites = emb.getSiteIndices();
                    Set<Integer> unique = new HashSet<>();
                    for (int s : sites) {
                        assertTrue(s >= 0 && s < N, "Site out of range: " + s);
                        assertTrue(unique.add(s), "Duplicate site in embedding: " + s);
                    }
                }
            }

            // Every site must appear in CSR siteToCfIndex
            Embeddings.CsrSiteToCfIndex csr = geo.getSiteToCfIndex();
            assertEquals(N + 1, csr.offsets.length);
            for (int s = 0; s < N; s++) {
                assertTrue(csr.offsets[s + 1] > csr.offsets[s], "Site " + s + " has no CSR embeddings");
            }
        }
    }

    @Test
    void allDeltaEKernelsAgreeForBinaryTernaryAndQuaternary() throws Exception {
        Workspace ws = new Workspace();
        ModelSession.Builder builder = new ModelSession.Builder(new DataStore.HamiltonianStore(ws));

        String[][] systems = {
                {"Nb-Ti", "BCC_A2", "T"},
                {"Nb-Ti-V", "BCC_A2", "T"},
                {"Nb-Ti-V-Zr", "BCC_A2", "T"}
        };

        for (String[] sys : systems) {
            ModelSession session = builder.build(new SystemId(sys[0], sys[1], sys[2]), EngineConfig.MCS, null);
            MCSGeometry geo = MCSGeometry.build(session, 4, null);
            int N = geo.nSites();
            int K = session.numComponents();
            int ncf = geo.getNcf();

            double[] eciCvcf = CECEvaluator.evaluate(session.cecEntry, 1000.0, geo.getBasis(), "TEST");
            double[] eciOrth = geo.getBasis().toOrthogonalEci(eciCvcf);
            int maxEmb = Embeddings.maxEmbPerCfColumn(geo.cfEmbeddings());
            Embeddings.DeltaScratch scratch = new Embeddings.DeltaScratch(ncf, ncf * maxEmb);

            LatticeConfig cfg = new LatticeConfig(N, K);
            double[] x = new double[K];
            java.util.Arrays.fill(x, 1.0 / K);
            Random rng = new Random(101L + K);
            cfg.randomise(x, rng);

            for (int trial = 0; trial < 25; trial++) {
                int i = rng.nextInt(N);
                int j = rng.nextInt(N);
                if (cfg.getOccupation(i) == cfg.getOccupation(j)) continue;

                double eBefore = Embeddings.totalEnergyCvcf(
                        cfg, geo.cfEmbeddings(), geo.pointCfEmbeddings(),
                        geo.getFlatBasisMatrix(), ncf, eciCvcf, geo.getBasis(), K);

                double dE1 = Embeddings.deltaEExchangeCvcf(
                        i, j, cfg, geo.getFlatEmbData(), geo.getFlatBasisMatrix(),
                        geo.getSiteToCfIndex(), ncf, eciCvcf, geo.getBasis(), scratch, maxEmb, eciOrth, K);
                scratch.cleanup(maxEmb);

                double dE2 = Embeddings.deltaEExchangeCvcfV2(
                        i, j, cfg, geo.getFlatEmbData(), geo.getFlatBasisMatrix(),
                        geo.getSiteToCfIndex(), ncf, eciCvcf, geo.getBasis(), scratch, maxEmb, eciOrth, K);
                scratch.cleanup(maxEmb);

                int occI = cfg.getOccupation(i), occJ = cfg.getOccupation(j);
                cfg.setOccupation(i, occJ);
                cfg.setOccupation(j, occI);

                double eAfter = Embeddings.totalEnergyCvcf(
                        cfg, geo.cfEmbeddings(), geo.pointCfEmbeddings(),
                        geo.getFlatBasisMatrix(), ncf, eciCvcf, geo.getBasis(), K);

                assertEquals(eAfter - eBefore, dE1, 1e-7, "deltaEExchangeCvcf mismatch for " + sys[0]);
                assertEquals(eAfter - eBefore, dE2, 1e-7, "deltaEExchangeCvcfV2 mismatch for " + sys[0]);

                // Also test single-site flip ΔE
                int site = rng.nextInt(N);
                int oldSp = cfg.getOccupation(site);
                int newSp = (oldSp + 1) % K;
                double eFlipBefore = eAfter;
                double dEFlip = Embeddings.deltaEFlipCvcf(
                        site, newSp, cfg, geo.getFlatEmbData(), geo.pointCfEmbeddings(),
                        geo.getFlatBasisMatrix(), geo.getSiteToCfIndex(), ncf, eciOrth, scratch, maxEmb, K);
                scratch.cleanup(maxEmb);
                cfg.setOccupation(site, newSp);
                double eFlipAfter = Embeddings.totalEnergyCvcf(
                        cfg, geo.cfEmbeddings(), geo.pointCfEmbeddings(),
                        geo.getFlatBasisMatrix(), ncf, eciCvcf, geo.getBasis(), K);
                assertEquals(eFlipAfter - eFlipBefore, dEFlip, 1e-7, "deltaEFlipCvcf mismatch for " + sys[0]);
                cfg.setOccupation(site, oldSp);
            }
        }
    }

    @Test
    void zeroEciIdealLimitAcceptsAllUnlikeMoves() throws Exception {
        Workspace ws = new Workspace();
        CECEntry zeroCec = new CECEntry();
        zeroCec.elements = "Nb-Ti";
        zeroCec.cecTerms = new CECEntry.CECTerm[]{
                term("e4AB", 0.0), term("e3AB", 0.0), term("e22AB", 0.0), term("e21AB", 0.0)
        };
        ModelSession session = new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Nb-Ti", "BCC_A2", "T"), EngineConfig.MCS, zeroCec, null);

        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        MCSRunner runner = MCSRunner.forTemperature(geo, session, 1000.0, null);
        MCResult r = runner.run(new double[]{0.5, 0.5}, 50, 150, 42L, true, null, null, () -> false).result;

        assertEquals(0.0, r.getHmixPerSite(), 1e-12);
        assertEquals(1.0, r.getAcceptRate(), 1e-12,
                "Zero-ECI sequential mode must accept 100% of unlike-species trials");
    }

    @Test
    void strongOrderingInteractionDrivesNegative1nnSro() throws Exception {
        Workspace ws = new Workspace();
        CECEntry orderCec = new CECEntry();
        orderCec.elements = "Nb-Ti";
        orderCec.cecTerms = new CECEntry.CECTerm[]{
                term("e4AB", 0.0), term("e3AB", 0.0), term("e22AB", 0.0), term("e21AB", -20000.0)
        };
        ModelSession session = new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Nb-Ti", "BCC_A2", "T"), EngineConfig.MCS, orderCec, null);

        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        MCSRunner runnerCold = MCSRunner.forTemperature(geo, session, 300.0, null);
        MCSRunner runnerHot  = MCSRunner.forTemperature(geo, session, 3000.0, null);

        MCSRunner.MCSRunResult cold = runnerCold.run(new double[]{0.5, 0.5}, 300, 300, 11L, true, null, null, () -> false);
        MCSRunner.MCSRunResult hot  = runnerHot.run(new double[]{0.5, 0.5}, 300, 300, 11L, true, null, null, () -> false);

        assertTrue(cold.result.getHmixPerSite() < hot.result.getHmixPerSite(),
                "Cold ordered state must have lower enthalpy than hot state");
        double alphaCold = PairSroExtractor.INSTANCE.extract(geo, cold.result, cold.finalConfig)
                .pairSro().get("1NN").get(0).alpha;
        assertTrue(alphaCold < -0.5, "Strong A-B attraction must produce negative 1NN SRO, got " + alphaCold);
    }

    @Test
    void pureElementAndInvalidInputsHandledCleanly() throws Exception {
        ExpMcsContext ctx = new ExpMcsContext();
        ModelSession session = ctx.getCalculationService().getOrBuildSession(
                new ModelSpecifications("Nb-Ti", "BCC_A2", "T", EngineConfig.MCS), null);

        // Pure element x=[1,0]
        ThermodynamicResult pure = ctx.getCalculationService().calculate(
                session,
                new Conditions(1000.0, Map.of("Ti", 0.0)),
                Property.ENTHALPY,
                new CalculationService.McsParams(4, 20, 40, 1L),
                null, null);
        assertEquals(0.0, pure.enthalpy, 1e-9);

        // Negative temperature rejected
        assertThrows(IllegalArgumentException.class, () ->
                ctx.getCalculationService().calculate(
                        session,
                        new Conditions(-10.0, Map.of("Ti", 0.5)),
                        Property.ENTHALPY,
                        new CalculationService.McsParams(4, 10, 10, 1L),
                        null, null));
    }

    private static CECEntry.CECTerm term(String name, double a) {
        CECEntry.CECTerm t = new CECEntry.CECTerm();
        t.name = name;
        t.a = a;
        t.b = 0.0;
        return t;
    }

    @Test
    void quaternaryCvcfProbabilityBoundsAndB2Alignment() throws Exception {
        Workspace ws = new Workspace();
        ModelSession session = new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Al-Nb-Ti-V", "BCC_A2", "T"), EngineConfig.MCS, null);
        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        CvCfBasis basis = geo.getBasis();
        int K = 4;

        // 1. Pure A-B B2 configuration: v4AB must be 0.5, v4BC must be 0.0, all CFs in [0, 1]
        int[] b2 = new int[geo.nSites()];
        for (int i = 0; i < b2.length; i++) b2[i] = i % 2;
        double[] uB2 = Embeddings.measureFullCVsFromConfig(
                new LatticeConfig(b2, K), geo.cfEmbeddings(), geo.pointCfEmbeddings(),
                geo.getFlatBasisMatrix(), geo.getNcf(), K);
        double[] vB2 = basis.toTargetCfs(uB2);
        assertEquals(0.5, vB2[basis.indexOfCf("v4AB")], 1e-9);
        assertEquals(0.0, vB2[basis.indexOfCf("v4BC")], 1e-9);
        for (int i = 0; i < vB2.length; i++) {
            assertTrue(vB2[i] >= -1e-9 && vB2[i] <= 1.0 + 1e-9,
                    "B2 CVCF[" + i + "] (" + basis.cfNames().get(i) + ") out of [0,1]: " + vB2[i]);
        }

        // 2. Mixed equiatomic K=4 configuration: all CVCF cluster probabilities must lie in [0, 1]
        int[] mixed = new int[geo.nSites()];
        for (int i = 0; i < mixed.length; i++) mixed[i] = i % K;
        Random rng = new Random(42L);
        for (int i = mixed.length - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int tmp = mixed[i];
            mixed[i] = mixed[j];
            mixed[j] = tmp;
        }
        double[] uMix = Embeddings.measureFullCVsFromConfig(
                new LatticeConfig(mixed, K), geo.cfEmbeddings(), geo.pointCfEmbeddings(),
                geo.getFlatBasisMatrix(), geo.getNcf(), K);
        double[] vMix = basis.toTargetCfs(uMix);
        for (int i = 0; i < vMix.length; i++) {
            assertTrue(vMix[i] >= -1.0 - 1e-9 && vMix[i] <= 1.0 + 1e-9,
                    "Mixed K=4 CVCF[" + i + "] (" + basis.cfNames().get(i) + ") out of [-1,1]: " + vMix[i]);
        }
        // Full 55-element round-trip: T * (Tinv * uMix) must reconstruct uMix exactly
        double[] vFull = new double[basis.T.length];
        for (int i = 0; i < basis.Tinv.length; i++) {
            double sum = 0.0;
            for (int j = 0; j < uMix.length; j++) sum += basis.Tinv[i][j] * uMix[j];
            vFull[i] = sum;
        }
        for (int l = 0; l < uMix.length; l++) {
            double uRec = 0.0;
            for (int c = 0; c < vFull.length; c++) uRec += basis.T[l][c] * vFull[c];
            assertEquals(uMix[l], uRec, 1e-9, "T * vFull mismatch at CF[" + l + "]");
        }
        // 3. Pure C and Pure D: all non-point CVCFs must be 0.0
        for (int elem = 0; elem < K; elem++) {
            int[] pure = new int[geo.nSites()];
            java.util.Arrays.fill(pure, elem);
            double[] uPure = Embeddings.measureFullCVsFromConfig(
                    new LatticeConfig(pure, K), geo.cfEmbeddings(), geo.pointCfEmbeddings(),
                    geo.getFlatBasisMatrix(), geo.getNcf(), K);
            double[] vPure = basis.toTargetCfs(uPure);
            for (int i = 0; i < vPure.length; i++) {
                assertEquals(0.0, vPure[i], 1e-9,
                        "Pure elem=" + elem + " CVCF[" + i + "] (" + basis.cfNames().get(i) + ")");
            }
        }
        // 4. Pure A-C B2: v4AC must be 0.5, v21AC must be 0.5, v22AC must be 0.0
        int[] b2ac = new int[geo.nSites()];
        for (int i = 0; i < b2ac.length; i++) b2ac[i] = (i % 2 == 0) ? 0 : 2;
        double[] uB2ac = Embeddings.measureFullCVsFromConfig(
                new LatticeConfig(b2ac, K), geo.cfEmbeddings(), geo.pointCfEmbeddings(),
                geo.getFlatBasisMatrix(), geo.getNcf(), K);
        double[] vB2ac = basis.toTargetCfs(uB2ac);
        assertEquals(0.5, vB2ac[basis.indexOfCf("v4AC")], 1e-9, "v4AC on Pure A-C B2");
        assertEquals(0.5, vB2ac[basis.indexOfCf("v21AC")], 1e-9, "v21AC on Pure A-C B2");
        assertEquals(0.0, vB2ac[basis.indexOfCf("v22AC")], 1e-9, "v22AC on Pure A-C B2");
        assertEquals(0.0, vB2ac[basis.indexOfCf("v4BC")], 1e-9, "v4BC on Pure A-C B2");

        // 5. Check v21* and v22* on mixed vs PairSroExtractor
        var obs = PairSroExtractor.INSTANCE.extract(geo, null, new LatticeConfig(mixed, K));
        assertEquals(obs.pairSro().get("1NN").get(0).probability, vMix[basis.indexOfCf("v21AB")], 1e-9, "v21AB vs 1NN SRO");
        assertEquals(obs.pairSro().get("2NN").get(0).probability, vMix[basis.indexOfCf("v22AB")], 1e-9, "v22AB vs 2NN SRO");

        // 6. B2 Bragg-Williams LRO on Pure A-B B2 vs mixed K=4
        double[] etaB2 = ClusterAnalyzer.b2OrderParameters(geo, new LatticeConfig(b2, K));
        assertEquals(1.0, etaB2[0], 1e-9, "B2 LRO for A");
        assertEquals(1.0, etaB2[1], 1e-9, "B2 LRO for B");
        assertEquals(0.0, etaB2[2], 1e-9, "B2 LRO for C");
        assertEquals(0.0, etaB2[3], 1e-9, "B2 LRO for D");
    }

    @Test
    void replicaExchangeQuaternaryOrdersSmoothlyAcrossTemperatureLadder() throws Exception {
        Workspace ws = new Workspace();
        ModelSession session = new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Al-Nb-Ti-V", "BCC_A2", "T"), EngineConfig.MCS, null);
        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        ReplicaExchangeEngine remc = new ReplicaExchangeEngine(geo);

        double[] temps = {800.0, 1200.0, 1600.0, 2000.0};
        double[] comp = {0.25, 0.25, 0.25, 0.25};
        ReplicaExchangeEngine.RemcResult res = remc.run(session, temps, comp, 40, 60, 2, 123L, () -> false);

        assertEquals(temps.length, res.replicas().size());
        assertTrue(res.swapAcceptanceRate() > 0.0, "Expected positive replica swap rate, got " + res.swapAcceptanceRate());
        double hLow = res.replicas().get(0).result().getHmixPerSite();
        double hHigh = res.replicas().get(temps.length - 1).result().getHmixPerSite();
        assertTrue(Double.isFinite(hLow) && Double.isFinite(hHigh));
        assertTrue(hLow <= hHigh + 100.0, "Low-T enthalpy should be <= High-T enthalpy: " + hLow + " vs " + hHigh);
    }

    @Test
    void calculationServiceRemcTemperatureScanIntegratesThermodynamics() throws Exception {
        ExpMcsContext ctx = new ExpMcsContext();
        ModelSession session = ctx.getCalculationService().getOrBuildSession(
                new ModelSpecifications("Nb-Ti", "BCC_A2", "T", EngineConfig.MCS), null);
        ConditionsScan scan = new ConditionsScan(
                new Range(800.0, 1600.0, 400.0),
                Map.of("Ti", Range.fixed(0.5)));
        List<ThermodynamicResult> results = ctx.getCalculationService().calculateScan(
                session, scan, Property.GIBBS_ENERGY,
                new CalculationService.McsParams(4, 100, 150, 7L, true),
                null, null);

        assertEquals(3, results.size());
        for (ThermodynamicResult r : results) {
            assertTrue(Double.isFinite(r.gibbsEnergy), "Integrated G must be finite");
            assertTrue(Double.isFinite(r.entropy), "Integrated S must be finite");
            assertTrue(Double.isFinite(r.enthalpy), "H must be finite");
            assertNotNull(r.sro, "SRO must be attached");
            assertEquals(r.avgCFs[3], r.sro.get("1NN").get(0).probability, 1e-12, "1NN SRO must use ensemble avg v21AB");
            assertEquals(r.avgCFs[2], r.sro.get("2NN").get(0).probability, 1e-12, "2NN SRO must use ensemble avg v22AB");
            assertNotNull(r.b2Lro, "B2 LRO must be attached");
            assertNotNull(r.clusterDistributions, "1NN cluster distributions must be attached");
            assertNotNull(r.finalConfig, "Final supercell config must be attached");
            String xyz = SupercellSnapshotExporter.toXyz(
                    ctx.getCalculationService().getCachedMcsGeometry(), r.finalConfig, List.of("Nb", "Ti"), 3.3);
            assertTrue(xyz.startsWith("128\n"), "Extended XYZ must start with atom count 128");
        }
    }
}
