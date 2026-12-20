package org.ce.model.mcs;

import org.ce.calculation.workflow.thermo.ThermodynamicIntegrator;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.PhysicsConstants;
import org.ce.model.ThermodynamicResult;
import org.ce.model.hamiltonian.CECEntry;
import org.ce.model.hamiltonian.CECEntry.CECTerm;
import org.ce.model.mcs.ReplicaExchangeEngine.SwapCriterion;
import org.ce.model.storage.DataStore;
import org.ce.model.storage.Workspace;
import org.ce.model.storage.Workspace.SystemId;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 1 verification suite:
 * <ol>
 *   <li>REMC {@link SwapCriterion#EXACT_T_DEPENDENT} vs. {@link SwapCriterion#NAIVE_STATIC}</li>
 *   <li>VC-SGC (Sadigh et al., Phys. Rev. B 85, 184203, 2012)</li>
 *   <li>Periodic 3-torus percolation, weight-averaged size, and multi-species co-clustering</li>
 *   <li>Published Nb-Ti-V-Zr benchmark reproduction (Jindal &amp; Lele, Calphad 89, 2025, 102825)</li>
 * </ol>
 */
class Phase1VerificationTest {

    // ------------------------------------------------------------------
    // 1. Replica Exchange: exact vs. naive swap criterion
    // ------------------------------------------------------------------

    @Test
    void remcExactAndNaiveAgreeOnStaticHamiltonian() throws Exception {
        ModelSession staticSession = inlineBinarySession(0.0, 0.0, 12_000.0, 0.0);
        MCSGeometry geo = MCSGeometry.build(staticSession, 4, null);
        double[] temps = {900.0, 1200.0, 1600.0};
        double[] x = {0.5, 0.5};

        var exact = new ReplicaExchangeEngine(geo, PhysicsConstants.R_GAS, SwapCriterion.EXACT_T_DEPENDENT)
                .run(staticSession, temps, x, 20, 40, 2, 101L, () -> false);
        var naive = new ReplicaExchangeEngine(geo, PhysicsConstants.R_GAS, SwapCriterion.NAIVE_STATIC)
                .run(staticSession, temps, x, 20, 40, 2, 101L, () -> false);

        assertEquals(exact.swapAcceptanceRate(), naive.swapAcceptanceRate(), 1e-12,
                "Static Hamiltonian: exact and naive swap criteria must agree identically");
        for (int k = 0; k < temps.length; k++) {
            assertEquals(exact.replicas().get(k).result().getHmixPerSite(),
                    naive.replicas().get(k).result().getHmixPerSite(), 1e-9);
        }
    }

    @Test
    void remcExactPreservesDetailedBalanceOnTDependentHamiltonian() throws Exception {
        // Strong temperature-dependent 1NN pair interaction: e21(T) = -4000 + 20 * T
        // (positive slope reverses interaction strength across T=600..1800 K).
        ModelSession tDepSession = inlineBinarySession(0.0, 0.0, -4000.0, 20.0);
        MCSGeometry geo = MCSGeometry.build(tDepSession, 4, null);
        double[] temps = {600.0, 1000.0, 1800.0};
        double[] x = {0.5, 0.5};

        var exact = new ReplicaExchangeEngine(geo, PhysicsConstants.R_GAS, SwapCriterion.EXACT_T_DEPENDENT)
                .run(tDepSession, temps, x, 100, 200, 2, 42L, () -> false);
        var naive = new ReplicaExchangeEngine(geo, PhysicsConstants.R_GAS, SwapCriterion.NAIVE_STATIC)
                .run(tDepSession, temps, x, 100, 200, 2, 42L, () -> false);

        // Reference canonical Metropolis at each T independently
        double hExact600 = exact.replicas().get(0).result().getHmixPerSite();
        double hNaive600 = naive.replicas().get(0).result().getHmixPerSite();
        double hCmc600 = MCSRunner.forTemperature(geo, tDepSession, 600.0, null)
                .run(x, 200, 400, 77L, null, null, () -> false).result.getHmixPerSite();

        double errExact = Math.abs(hExact600 - hCmc600);
        double errNaive = Math.abs(hNaive600 - hCmc600);
        System.out.printf("[REMC T-dep] T=600K | CMC=%.2f | Exact=%.2f (err=%.2f) | Naive=%.2f (err=%.2f) | swapExact=%.3f swapNaive=%.3f%n",
                hCmc600, hExact600, errExact, hNaive600, errNaive,
                exact.swapAcceptanceRate(), naive.swapAcceptanceRate());

        assertTrue(errExact < 150.0,
                "EXACT_T_DEPENDENT REMC should match canonical equilibrium at T=600K; err=" + errExact);
        assertTrue(errNaive > errExact,
                "NAIVE_STATIC should exhibit larger bias on a strongly T-dependent Hamiltonian");
    }

    // ------------------------------------------------------------------
    // 2. VC-SGC (Sadigh et al., Phys. Rev. B 85, 184203, 2012)
    // ------------------------------------------------------------------

    @Test
    void vcsgcZeroKappaMatchesStandardSgmcIdentically() throws Exception {
        ModelSession session = inlineBinarySession(0.0, 0.0, 12_000.0, 0.0);
        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        MCSRunner runner = MCSRunner.forTemperature(geo, session, 1500.0, null);
        var spec = new McSimulationEngine.SimulationSpec(
                new double[]{0.5, 0.5}, 40, 80, 55L, true, null, null, null, () -> false);

        var sgmc = new SemiGrandCanonicalEngine(geo, new double[]{0.0, 3000.0}).run(runner, spec).result();
        var vc0 = new SemiGrandCanonicalEngine(geo, new double[]{0.0, 3000.0}, 0.0, null).run(runner, spec).result();

        assertArrayEquals(sgmc.getComposition(), vc0.getComposition(), 1e-12);
        assertEquals(sgmc.getHmixPerSite(), vc0.getHmixPerSite(), 1e-12);
    }

    @Test
    void vcsgcRecoversExactIdealChemicalPotential() throws Exception {
        // Sadigh et al. (2012) Eq. (8): ideal solution has exact μ_B - μ_A = R*T*ln(x_B / (1 - x_B)).
        ModelSession ideal = inlineBinarySession(0.0, 0.0, 0.0, 0.0);
        MCSGeometry geo = MCSGeometry.build(ideal, 4, null);
        double T = 1000.0;
        MCSRunner runner = MCSRunner.forTemperature(geo, ideal, T, null);

        double[] target = {0.3, 0.7};
        double kappa = 40_000.0;
        var engine = new SemiGrandCanonicalEngine(geo, new double[]{0.0, 0.0}, kappa, target);
        var spec = new McSimulationEngine.SimulationSpec(
                target, 300, 1200, 88L, true, null, null, null, () -> false);

        double[] avgX = engine.run(runner, spec).result().getComposition();
        double[] effMu = engine.effectiveDeltaMu(avgX);
        double muCalc = effMu[1] - effMu[0];
        double muExact = PhysicsConstants.R_GAS * T * Math.log(avgX[1] / avgX[0]);

        System.out.printf("[VC-SGC ideal] <xB>=%.4f | μ_eff=%.1f J/mol | RT*ln(xB/xA)=%.1f J/mol%n",
                avgX[1], muCalc, muExact);
        assertEquals(muExact, muCalc, 400.0,
                "VC-SGC effective chemical potential must match exact ideal-solution value");
    }

    @Test
    void vcsgcStabilizesMiscibilityGapMidpoint() throws Exception {
        // Strongly phase-separating BCC binary (e21AB = +32000 -> J = 2000 J/mol, Tc ≈ 1528 K).
        // At T = 1000 K (deep inside miscibility gap), standard SGMC collapses toward x≈0 or 1,
        // whereas VC-SGC pins <xB> tightly around 0.5.
        ModelSession sep = inlineBinarySession(0.0, 0.0, 32_000.0, 0.0);
        MCSGeometry geo = MCSGeometry.build(sep, 4, null);
        MCSRunner runner = MCSRunner.forTemperature(geo, sep, 1000.0, null);
        var spec = new McSimulationEngine.SimulationSpec(
                new double[]{0.5, 0.5}, 200, 400, 19L, true, null, null, null, () -> false);

        double sgmcXb = new SemiGrandCanonicalEngine(geo, new double[]{0.0, 0.0})
                .run(runner, spec).result().getComposition()[1];
        double vcXb = new SemiGrandCanonicalEngine(geo, new double[]{0.0, 0.0}, 100_000.0, new double[]{0.5, 0.5})
                .run(runner, spec).result().getComposition()[1];

        System.out.printf("[VC-SGC gap] T=1000K (<Tc≈1528K) | SGMC <xB>=%.4f | VC-SGC <xB>=%.4f%n", sgmcXb, vcXb);
        assertTrue(Math.abs(sgmcXb - 0.5) > 0.3,
                "Standard SGMC should phase-collapse near 0 or 1 inside the miscibility gap, got " + sgmcXb);
        assertEquals(0.5, vcXb, 0.03,
                "VC-SGC must hold average composition near target 0.5 inside the miscibility gap");
    }

    // ------------------------------------------------------------------
    // 3. ClusterAnalyzer: percolation, weight-avg size, co-clustering
    // ------------------------------------------------------------------

    @Test
    void clusterAnalyzerDetectsPercolationAndWeightAvgSize() throws Exception {
        ModelSession session = inlineBinarySession(0.0, 0.0, 0.0, 0.0);
        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        int N = geo.nSites();

        // Case A: pure solute -> single percolating cluster of size N
        LatticeConfig pure = new LatticeConfig(N, 2);
        for (int i = 0; i < N; i++) pure.setOccupation(i, 1);
        var pureDist = ClusterAnalyzer.analyze1nnClusters(geo, pure, 1);
        assertTrue(pureDist.percolates());
        assertEquals(1.0, pureDist.largestClusterFraction(), 1e-12);
        assertEquals(N, pureDist.weightAvgClusterSize(), 1e-12);

        // Case B: exact 1NN closed chain wrapping around x-axis:
        // (0,0,0) -> (0.5,0.5,0.5) -> (1,0,0) -> ... -> (3.5,0.5,0.5) -> (0,0,0)
        LatticeConfig chain = new LatticeConfig(N, 2);
        for (int x = 0; x < 4; x++) {
            int corner = findSite(geo, x, 0.0, 0.0);
            int center = findSite(geo, x + 0.5, 0.5, 0.5);
            chain.setOccupation(corner, 1);
            chain.setOccupation(center, 1);
        }
        var chainDist = ClusterAnalyzer.analyze1nnClusters(geo, chain, 1);
        assertEquals(8, chainDist.totalSoluteAtoms());
        assertEquals(1, chainDist.clusterCount());
        assertEquals(8, chainDist.weightAvgClusterSize(), 1e-12);
        assertTrue(chainDist.percolates(), "Periodic 1NN wrapping chain must percolate");

        // Case C: finite dimer + isolated monomer -> non-percolating, <s_w> = (1^2 + 2^2)/3 = 5/3
        LatticeConfig finite = new LatticeConfig(N, 2);
        finite.setOccupation(findSite(geo, 0.0, 0.0, 0.0), 1);
        finite.setOccupation(findSite(geo, 0.5, 0.5, 0.5), 1);
        finite.setOccupation(findSite(geo, 2.0, 2.0, 2.0), 1);
        var finDist = ClusterAnalyzer.analyze1nnClusters(geo, finite, 1);
        assertEquals(3, finDist.totalSoluteAtoms());
        assertEquals(2, finDist.clusterCount());
        assertEquals(2, finDist.largestClusterSize());
        assertEquals(5.0 / 3.0, finDist.weightAvgClusterSize(), 1e-12);
        assertEquals(2.0 / 3.0, finDist.largestClusterFraction(), 1e-12);
        assertFalse(finDist.percolates(), "Isolated monomer + dimer must not percolate");
    }

    @Test
    void clusterAnalyzerSupportsMultiSpeciesCoClustering() throws Exception {
        Workspace ws = new Workspace();
        ModelSession session = new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Nb-Ti-V-Zr", "BCC_A2", "T"), EngineConfig.MCS, null);
        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        LatticeConfig cfg = new LatticeConfig(geo.nSites(), 4);
        cfg.randomise(new double[]{0.25, 0.25, 0.25, 0.25}, new java.util.Random(7L));

        // Nb+V (indices 0,2) and Ti+Zr (indices 1,3) partition all sites
        var nbV = ClusterAnalyzer.analyze1nnClusters(geo, cfg, new boolean[]{true, false, true, false});
        var tiZr = ClusterAnalyzer.analyze1nnClusters(geo, cfg, new boolean[]{false, true, false, true});
        assertEquals(geo.nSites(), nbV.totalSoluteAtoms() + tiZr.totalSoluteAtoms());
        assertTrue(nbV.weightAvgClusterSize() >= 1.0);
        assertTrue(tiZr.weightAvgClusterSize() >= 1.0);
    }

    // ------------------------------------------------------------------
    // 4. Published Reference: Jindal & Lele, Calphad 89 (2025) 102825
    // ------------------------------------------------------------------

    @Test
    void nbTiVZrEquiatomicAt1273KReproducesJindalLele2025() throws Exception {
        // Jindal & Lele (2025), Section 4.2, p. 15-16 for equiatomic Nb-Ti-V-Zr at 1273 K:
        //   - Ideal mixing entropy S_id = 11.53 J/(mol·K)
        //   - CVM configurational entropy S_conf = 11.08 J/(mol·K) (~4% below ideal)
        //   - H_mix > 0 (phase-separation tendency)
        //   - 1NN Cowley-Warren SRO: Nb-Zr and V-Zr strongly positive; Ti-Zr weakly negative/near 0
        Workspace ws = new Workspace();
        ModelSession session = new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Nb-Ti-V-Zr", "BCC_A2", "T"), EngineConfig.MCS, null);
        MCSGeometry geo = MCSGeometry.build(session, 4, null);
        double[] x = {0.25, 0.25, 0.25, 0.25};
        double[] temps = {1273.0, 2000.0, 4000.0, 10_000.0};

        var remc = new ReplicaExchangeEngine(geo)
                .run(session, temps, x, 15, 25, 1, 2025L, () -> false);

        // Evaluate pure enthalpic ECIs (a_i only, T=0) so thermodynamic integration
        // integrates the exact Gibbs-Helmholtz derivative d(G/T)/d(1/T) = <H_a>
        // rather than G_eff(T) = <a + b*T> (which introduces a spurious Σ b*v * ln(T_max/T) shift).
        double[] eciA = org.ce.model.hamiltonian.CECEvaluator.evaluate(
                session.cecEntry, 0.0, geo.basis, "TI-H-only");
        double[] eciB = org.ce.model.hamiltonian.CECEvaluator.evaluate(
                session.cecEntry, 1.0, geo.basis, "TI-a+b");
        for (int i = 0; i < eciB.length; i++) eciB[i] -= eciA[i];

        List<ThermodynamicResult> pts = new ArrayList<>();
        double[] bDotV = new double[remc.replicas().size()];
        for (int idx = 0; idx < remc.replicas().size(); idx++) {
            var out = remc.replicas().get(idx);
            var r = out.result();
            var obs = PairSroExtractor.INSTANCE.extract(geo, r, out.finalConfig());
            double[] cf = r.getAvgCFs();
            double hA = 0.0;
            double bv = 0.0;
            for (int i = 0; i < Math.min(cf.length, eciA.length); i++) {
                hA += eciA[i] * cf[i];
                bv += eciB[i] * cf[i];
            }
            bDotV[idx] = bv;
            pts.add(new ThermodynamicResult(
                    r.getTemperature(), x, Double.NaN, hA, Double.NaN,
                    Double.NaN, Double.NaN, null, cf, null)
                    .withSro(obs.pairSro())
                    .withTetrahedronSro(obs.tetrahedronSro())
                    .withB2Lro(obs.b2Lro())
                    .withClusterDistributions(obs.clusterDistributions()));
        }
        List<ThermodynamicResult> integrated = ThermodynamicIntegrator.integrateTemperatureScan(pts);
        ThermodynamicResult at1273 = integrated.get(0); // sorted ascending by REMC
        // Total integrated entropy S_tot = S_conf - Σ b*v  =>  S_conf = S_tot + Σ b*v
        // Wait: anchored with S_conf(T_max) ≈ S_id (neglecting residual b/R correlations at T_max).
        double sConf1273 = at1273.entropy;

        double sId = ThermodynamicIntegrator.idealMixingEntropy(x, PhysicsConstants.R_GAS);
        assertEquals(11.53, sId, 0.01);

        // Extract 1NN pair SRO alphas at 1273 K (element order: 0=Nb, 1=Ti, 2=V, 3=Zr)
        var pairs1nn = at1273.sro.get("1NN");
        double aNbZr = findAlpha(pairs1nn, 0, 3);
        double aVZr = findAlpha(pairs1nn, 2, 3);
        double aTiZr = findAlpha(pairs1nn, 1, 3);

        System.out.printf("[Jindal & Lele 2025 Nb-Ti-V-Zr 1273K] S_conf=%.3f (ref=11.08, S_id=%.3f) | H_a=%.1f | b·v=%.3f | a(Nb-Zr)=%.3f a(V-Zr)=%.3f a(Ti-Zr)=%.3f%n",
                sConf1273, sId, at1273.enthalpy, bDotV[0], aNbZr, aVZr, aTiZr);

        assertEquals(11.08, sConf1273, 0.35,
                "REMC+TI S_conf at 1273 K should agree closely with Jindal & Lele (2025) 11.08 J/(mol·K)");
        assertTrue(sConf1273 < sId, "S_conf must be lower than S_id due to SRO");
        assertTrue(at1273.enthalpy > 0.0, "Nb-Ti-V-Zr H_mix at 1273 K must be positive");
        assertTrue(aNbZr > 0.0, "Nb-Zr 1NN SRO must indicate clustering (alpha > 0)");
        assertTrue(aVZr > 0.0, "V-Zr 1NN SRO must indicate clustering (alpha > 0)");
        assertTrue(aTiZr < aNbZr && aTiZr < aVZr, "Ti-Zr must be less phase-separating than Nb-Zr and V-Zr");
    }

    // ------------------------------------------------------------------
    // 5. Temperature-dependent CEC policy guard
    // ------------------------------------------------------------------

    @Test
    void cecEvaluatorTempTermPolicies() throws Exception {
        ModelSession staticSession = inlineBinarySession(0.0, 0.0, 12_000.0, 0.0);
        ModelSession tDepSession = inlineBinarySession(0.0, 0.0, -4000.0, 20.0);
        MCSGeometry geo = MCSGeometry.build(staticSession, 2, null);

        assertFalse(staticSession.cecEntry.hasTemperatureDependentTerms());
        assertTrue(tDepSession.cecEntry.hasTemperatureDependentTerms());

        // STRICT_STATIC accepts b=0 and rejects b!=0
        assertDoesNotThrow(() -> org.ce.model.hamiltonian.CECEvaluator.evaluate(
                staticSession.cecEntry, 1000.0, geo.basis, "test", null,
                org.ce.model.hamiltonian.CECEvaluator.TempTermPolicy.STRICT_STATIC));
        assertThrows(IllegalArgumentException.class, () -> org.ce.model.hamiltonian.CECEvaluator.evaluate(
                tDepSession.cecEntry, 1000.0, geo.basis, "test", null,
                org.ce.model.hamiltonian.CECEvaluator.TempTermPolicy.STRICT_STATIC));

        // STATIC_A_ONLY returns identical ECIs across temperatures
        double[] a1000 = org.ce.model.hamiltonian.CECEvaluator.evaluate(
                tDepSession.cecEntry, 1000.0, geo.basis, "test", null,
                org.ce.model.hamiltonian.CECEvaluator.TempTermPolicy.STATIC_A_ONLY);
        double[] a10000 = org.ce.model.hamiltonian.CECEvaluator.evaluate(
                tDepSession.cecEntry, 10000.0, geo.basis, "test", null,
                org.ce.model.hamiltonian.CECEvaluator.TempTermPolicy.STATIC_A_ONLY);
        assertArrayEquals(a1000, a10000, 1e-12);

        // ALLOW_LINEAR matches default a + b*T evaluation and emits a warning when |b*T| > |a|
        List<String> sinkLines = new ArrayList<>();
        double[] lin = org.ce.model.hamiltonian.CECEvaluator.evaluate(
                tDepSession.cecEntry, 1000.0, geo.basis, "test", sinkLines::add,
                org.ce.model.hamiltonian.CECEvaluator.TempTermPolicy.ALLOW_LINEAR);
        assertEquals(16_000.0, lin[3], 1e-9);
        assertTrue(sinkLines.stream().anyMatch(s -> s.contains("WARNING") && s.contains("b != 0")),
                "ALLOW_LINEAR must warn when |b*T| > |a|");
    }

    // ------------------------------------------------------------------
    // 6. Multipoint occupation-probability SRO from C-matrix
    // ------------------------------------------------------------------

    @Test
    void multipointSroFromCMatrixExactRandomAndNormalization() throws Exception {
        Workspace ws = new Workspace();
        var hStore = new DataStore.HamiltonianStore(ws);

        // Check K=2 (Nb-Ti) at exact equiatomic random CVCF vector: [0.0625, 0.0, 0.25, 0.25]
        ModelSession bin = new ModelSession.Builder(hStore)
                .build(new SystemId("Nb-Ti", "BCC_A2", "T"), EngineConfig.MCS, null);
        MCSGeometry binGeo = MCSGeometry.build(bin, 2, null);
        double[] randBin = {0.0625, 0.0, 0.25, 0.25};
        double[] xBin = {0.5, 0.5};
        var sroBin = PairSroExtractor.extractMultipointSro(binGeo.basis, randBin, xBin);
        assertNotNull(sroBin);
        assertFalse(sroBin.isEmpty());
        for (var entry : sroBin.values()) {
            assertEquals(entry.reference, entry.probability, 1e-12,
                    "Random-state multipoint probability must equal p_rand for " + entry.cfName);
            assertEquals(0.0, entry.alpha, 1e-12,
                    "Random-state multipoint SRO alpha must be 0 for " + entry.cfName);
        }

        // Check exact probability normalization Σ wcv * CV = 1 on every triangle/tetrahedron block
        // and verify PairSroExtractor wires multipointSro into StructuralObservables on a real MC run.
        MCSRunner runner = MCSRunner.forTemperature(binGeo, bin, 100_000.0, null);
        var run = runner.run(xBin, 40, 80, 11L, null, null, () -> false);
        var obs = PairSroExtractor.INSTANCE.extract(binGeo, run.result, run.finalConfig);
        assertNotNull(obs.tetrahedronSro());
        for (var entry : obs.tetrahedronSro().values()) {
            assertTrue(entry.probability >= -1e-12 && entry.probability <= 1.0 + 1e-12,
                    "Probability out of [0,1] for " + entry.cfName + ": " + entry.probability);
        }

        // Verify K=4 (Nb-Ti-V-Zr) produces positive-probability multipoint entries & exact normalization
        ModelSession quat = new ModelSession.Builder(hStore)
                .build(new SystemId("Nb-Ti-V-Zr", "BCC_A2", "T"), EngineConfig.MCS, null);
        MCSGeometry quatGeo = MCSGeometry.build(quat, 2, null);
        double[] xQuat = {0.25, 0.25, 0.25, 0.25};
        var cm = quatGeo.basis.cvcfCMatrixData;
        assertNotNull(cm.cvConfigs);
        assertEquals(cm.cmat.size(), cm.cvConfigs.size());
        // Verify pure-A configuration (all species 0) gives p=1 for pure-A tetrahedron/triangle and 0 for all others
        var pureCfg = new LatticeConfig(quatGeo.nSites(), 4);
        double[] uFull = Embeddings.measureFullCVsFromConfig(
                pureCfg, quatGeo.cfEmbeddings, quatGeo.pointCfEmbeddings(),
                quatGeo.flatBasisMatrix, quatGeo.basis.numNonPointCfs, 4);
        double[] vPure = Embeddings.applyTinvTransform(uFull, quatGeo.basis);
        double[] xPure = {1.0, 0.0, 0.0, 0.0};
        // Check exact weighted normalization Σ wcv * CV = 1 on all cluster types t
        int tcdis = cm.cmat.size();
        int[] lc = new int[tcdis];
        for (int t = 0; t < tcdis; t++) lc[t] = cm.cmat.get(t).size();
        double[] vFullPure = org.ce.model.cluster.CMatrixPipeline.buildFullCVCFVector(
                vPure, xPure, quatGeo.basis.numNonPointCfs);
        double[][][] cvPure = org.ce.model.cluster.CMatrixPipeline.evaluateCVs(
                vFullPure, cm.cmat, cm.lcv, tcdis, lc);
        for (int t = 0; t < tcdis; t++) {
            for (int j = 0; j < lc[t]; j++) {
                double sum = 0.0;
                for (int v = 0; v < cm.lcv[t][j]; v++) {
                    sum += cm.wcv.get(t).get(j)[v] * cvPure[t][j][v];
                }
                assertEquals(1.0, sum, 1e-10, "C-matrix normalization failed for t=" + t + " j=" + j);
            }
        }
        // Check equiatomic high-T sample produces ABCD-type tetrahedron SRO entry
        var randQuatRun = MCSRunner.forTemperature(quatGeo, quat, 1_000_000.0, null)
                .run(xQuat, 10, 20, 17L, null, null, () -> false);
        var sroQuat = PairSroExtractor.extractMultipointSro(quatGeo.basis, randQuatRun.result.getAvgCFs(), xQuat);
        assertNotNull(sroQuat);
        assertTrue(sroQuat.keySet().stream().anyMatch(k -> k.startsWith("t0_") && k.endsWith("ABCD")),
                "Expected t0_*ABCD tetrahedron SRO entry in Nb-Ti-V-Zr");
        System.out.printf("[Multipoint SRO] K=2 entries=%d | K=4 entries=%d | t0_ABCD=%s%n",
                sroBin.size(), sroQuat.size(), sroQuat.get("t0_ABCD"));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static ModelSession inlineBinarySession(double e4, double e3, double e21a, double e21b) throws Exception {
        Workspace ws = new Workspace();
        CECEntry cec = new CECEntry();
        cec.elements = "Nb-Ti";
        cec.cecTerms = new CECTerm[]{
                term("e4AB", e4, 0.0),
                term("e3AB", e3, 0.0),
                term("e22AB", 0.0, 0.0),
                term("e21AB", e21a, e21b)
        };
        return new ModelSession.Builder(new DataStore.HamiltonianStore(ws))
                .build(new SystemId("Nb-Ti", "BCC_A2", "T"), EngineConfig.MCS, cec, null);
    }

    private static CECTerm term(String name, double a, double b) {
        CECTerm t = new CECTerm();
        t.name = name;
        t.a = a;
        t.b = b;
        return t;
    }

    private static int findSite(MCSGeometry geo, double x, double y, double z) {
        for (int i = 0; i < geo.nSites(); i++) {
            var p = geo.positions.get(i);
            if (Math.abs(p.getX() - x) < 1e-6
                    && Math.abs(p.getY() - y) < 1e-6
                    && Math.abs(p.getZ() - z) < 1e-6) {
                return i;
            }
        }
        throw new IllegalArgumentException("Site not found: " + x + "," + y + "," + z);
    }

    private static double findAlpha(List<ThermodynamicResult.PairSro> pairs, int i, int j) {
        for (var p : pairs) {
            if (p.i == i && p.j == j) return p.alpha;
        }
        throw new IllegalArgumentException("Pair not found: " + i + "-" + j);
    }
}
