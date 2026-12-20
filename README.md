# expMCS — Enhanced Lattice Monte Carlo Workbench

Research-grade Java framework for **enhanced lattice Monte Carlo (MC)** simulations of multicomponent alloy thermodynamics, chemical short-range order (SRO), long-range order (LRO), phase separation, clustering topology, and synthetic diffuse scattering.

Supports both **Cluster Expansion (CVCF, orthogonal polynomial, and ATAT trigonometric site bases)** and **static multi-shell pairwise (`V_ij`) Hamiltonians**, with a minimal run-first web UI (inputs, live energy trace, summary table, optional result blocks from a View menu) driven by stored CEC files; the CLI and JSON API accept user-supplied CEC files (no database editing or scaffolding UI).

---

## Core Capabilities

| Category | Capability | Key Class |
|---|---|---|
| **Sampling Ensembles** | Canonical Metropolis (parallel spatial decomposition) | `MetropolisMC`, `LatticeDecomposer` |
| | **Replica Exchange / Parallel Tempering (REMC)** with `SwapCriterion` (`EXACT_T_DEPENDENT` default vs. `NAIVE_STATIC` ablation) and incremental energy tracking | `ReplicaExchangeEngine` |
| | **Semi-Grand Canonical (SGMC) & Variance-Constrained SGMC (VC-SGC)** (Sadigh et al., *PRB* **85**, 184203, 2012) with `effectiveDeltaMu` recovery | `SemiGrandCanonicalEngine` |
| **Hamiltonians & Safety** | Multi-basis CE (`CvCfBasis`, `PolynomialSiteBasis`, `AtatTrigoSiteBasis`) + `TempTermPolicy` guard (`ALLOW_LINEAR` with warnings, `STRICT_STATIC`, `STATIC_A_ONLY`) | `CECEvaluator`, `CECEntry` |
| | Static (`b = 0`) multi-shell BCC pairwise `V_ij` adapter with BraWl (`*_V_ijs.txt`) loader (`RYDBERG_TO_J_PER_MOL`) | `PairInteractionModel` |
| **Free Energy & Statistics** | Thermodynamic integration (`d(G/T)/d(1/T) = H`) anchored at `T_max` to ideal mixing entropy | `ThermodynamicIntegrator` |
| | Sokal integrated autocorrelation time (`τ_int`), `N_eff`, block averaging, and jackknife `C_v` | `TimeSeriesAnalyzer`, `MCSStatisticsProcessor` |
| **SRO, Topology & Diffraction** | Shell-resolved Warren–Cowley pair SRO (`1NN`, `2NN`, ...) and **C-matrix multipoint occupation-probability SRO** (triangles & tetrahedra; Goff et al. *PRB* **104**, 054109, 2021) | `PairSroExtractor`, `CMatrixPipeline` |
| | Connected-component 1NN cluster size distribution, weight-averaged cluster size `Σ s²n_s / Σ sn_s`, exact **3-torus periodic percolation**, multi-species co-clustering (`boolean[] speciesMask`), and BCC B2 Bragg–Williams `η` | `ClusterAnalyzer` |
| | Partial chemical structure factor `S_αβ(q)`, weighted X-ray/neutron/electron diffuse intensity `I(q)`, 2-D reciprocal-space slices, and isotropic Warren–Cowley powder Debye curves | `DiffuseScatteringCalculator` |
| **Composition Scanning & Export** | Ternary isothermal triangle & quaternary `(X,Y)` square composition scans with lower-order subsystem extraction; XYZ/POSCAR export; Python contour rendering | `TernaryGridScan`, `QuaternarySquareScan`, `SupercellSnapshotExporter` |

---

## Shipped Data & Inputs

- **Shipped BCC_A2 CVCF Hamiltonians** (`data/CEWorkbench/hamiltonians/`):
  `Nb-Ti-V-Zr`, `Al-Nb-Ti-V`, `Mo-Nb-Ta`, `Nb-Ti-V`, and binary subsystems (`Nb-Ti`, `Nb-V`, `Nb-Zr`, `Ti-V`, `Ti-Zr`, `V-Zr`).
- **Cluster & symmetry inputs** (`data/CEWorkbench/inputs/`):
  `BCC_A2`, `BCC_B2`, `FCC_A1`, `FCC_L12`, `HCP_A3`, `CUB_C15`, plus SGTE Unary v4.4 (`unary.dat`).

---

## Verified Reference Benchmarks

All tests live in `src/test/java/org/ce/model/mcs/` and pass via JUnit 5:

- **ATAT `emc2`** (`McsBaselineTest`): canonical 1NN pair and multi-cluster SGMC agreement.
- **Jindal & Lele (*Calphad* **89**, 2025, 102825)** (`Phase1VerificationTest`): equiatomic `Nb-Ti-V-Zr` at 1273 K — REMC + pure-enthalpy TI gives `S_conf = 11.144 J/(mol·K)` (ref: `11.08`, `S_id = 11.526`), `H_a > 0`, and matching 1NN SRO signs (`V-Zr = +0.261`, `Nb-Zr = +0.064`, `Ti-Zr = -0.105`).
- **Sadigh et al. (*Phys. Rev. B* **85**, 184203, 2012)** (`Phase1VerificationTest`): VC-SGC recovers ideal chemical potential `μ_eff = 4799.0 J/mol` vs. exact `RT ln(x_B/x_A) = 4784.3 J/mol` and stabilizes `⟨x_B⟩ = 0.5007` deep inside a miscibility gap where standard SGMC collapses to `0.0286`.
- **REMC `T`-dependent swap ablation** (`Phase1VerificationTest`): on `e21(T) = -4000 + 20T`, `EXACT_T_DEPENDENT` maintains `75.0%` swap acceptance (matching canonical MC to `0.17%`), while `NAIVE_STATIC` collapses to `0.0%` swap acceptance.
- **Woodgate et al. (2025, arXiv:2503.13235)** (`PairInteractionVerificationTest`, `DiffuseScatteringTest`): equiatomic `AlTiVNb` (static 6-shell `V_ij`) matches Wang–Landau energies and B2 order parameters (`800 K`: `E = -9856.3` vs. `-10018.0 J/mol`, `η = [0.500, 0.481, 0.287, 0.269]` vs. `[0.497, 0.484, 0.284, 0.270]`), and reproduces the B2 `H = (0,0,1)` superlattice ordering peak (X-ray nearly extinct at `I = 0.23`; coherent neutron `I = 2876.8` vs. `2.45` off-peak).

> Tests reading external files from the local reference folder automatically skip via JUnit `Assumptions` if those files are not present.

---

## Temperature-Dependent CEC Policy

Linear-in-`T` Hamiltonians (`a + b*T`) include non-configurational (vibrational/electronic) contributions that require care during high-`T` extrapolation and thermodynamic integration (van de Walle & Ceder 2002; Kaptay 2014). Control behavior via `CECEvaluator.TempTermPolicy` or JVM property:

```bash
-Dexpmcs.tempEciPolicy=ALLOW_LINEAR    # default: evaluate a + b*T and warn if |b*T| > |a| or T > 3000 K
-Dexpmcs.tempEciPolicy=STRICT_STATIC   # reject any Hamiltonian with b != 0
-Dexpmcs.tempEciPolicy=STATIC_A_ONLY   # evaluate constant enthalpy terms (a) only
```

`CalculationService` also emits a warning whenever `ThermodynamicIntegrator` runs on a Hamiltonian with `b != 0`.

---

## Getting Started

Requires **Java 25** (configured in `build.gradle` toolchain; Gradle wrapper included).

```bash
./gradlew runGui        # Desktop app window (one process; closes with the window). Headless server: runWeb
./gradlew packageApp    # Self-contained app: build/dist/expMCS/expMCS.exe (bundled JRE + data, ~57 MB, double-click)
./gradlew runCli        # Run CLI (type1a | type2 | all | calc_min | view | api)
./gradlew test          # Run full JUnit 5 verification suite

# Targeted verification runs
./gradlew test --tests "org.ce.model.mcs.Phase1VerificationTest"
./gradlew test --tests "org.ce.model.mcs.PairInteractionVerificationTest"
./gradlew test --tests "org.ce.model.mcs.DiffuseScatteringTest"
```

---

## Scope & Known Limitations

- **Pure simulation scope:** no deterministic CVM/multi-phase equilibrium solver and no CEC database editing/scaffolding (`type1b`) UI are included (`expMCS` consumes stored or caller-supplied CEC/pair-interaction files directly).
- **`PairInteractionModel`** currently supports BCC neighbor shells 1–6 and requires `2 * L > maxOffset` (e.g., `L >= 5` for 6-shell interactions) to avoid periodic self-images.
- **Thermodynamic integration with `b != 0`:** `ThermodynamicIntegrator` integrates the effective energy returned by MC (`a + b*T` unless `STATIC_A_ONLY` is used); use static (`b = 0`) ECIs or supply pure enthalpic `H_a` terms for unbiased `S_conf` (a warning is emitted automatically).

---

## Documentation

| Document | Purpose |
|---|---|
| **[USER_GUIDE.md](USER_GUIDE.md)** | Usage walkthrough (inherited from CEWorkbench) |
| **[API.md](API.md)** | Java / JSON API details |
| **[CLAUDE.md](CLAUDE.md)** | Architecture conventions & contributor notes |
| **[CHANGELOG.md](CHANGELOG.md)** | Historical development milestones |

---

## Key References

- J. M. Sanchez, F. Ducastelle, D. Gratias, *Physica A* **128**, 334–350 (1984).
- A. van de Walle, G. Ceder, *Rev. Mod. Phys.* **74**, 11–45 (2002); A. van de Walle, *Calphad* **33**, 266–278 (2009).
- B. Sadigh, P. Erhart, A. Stukowski, A. Caro, E. Martinez, L. Zepeda-Ruiz, *Phys. Rev. B* **85**, 184203 (2012).
- G. Kaptay, *Calphad* **44**, 81–94 (2014).
- J. M. Goff, B. Y. Li, S. B. Sinnott, I. Dabo, *Phys. Rev. B* **104**, 054109 (2021).
- V. Jindal, S. Lele, *Calphad* **89**, 102825 (2025).
- C. D. Woodgate et al., *arXiv:2503.13235* (2025).

## License

MIT — see [LICENSE](LICENSE).
