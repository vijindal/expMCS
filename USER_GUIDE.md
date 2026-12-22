# User Guide

How to run calculations with expMCS.

For calling expMCS from your own code, see [API.md](API.md).
For internal architecture, see [CLAUDE.md](CLAUDE.md).

**Contents**

- [Installation](#installation)
- [Core concepts](#core-concepts)
- [Supported systems](#supported-systems)
- [Using the GUI](#using-the-gui)
- [Using the command line](#using-the-command-line)
- [Specifying composition](#specifying-composition)
- [Reading the output](#reading-the-output)
- [Short-range order](#short-range-order)
- [Where your data lives](#where-your-data-lives)
- [Adding a new system](#adding-a-new-system)
- [Troubleshooting](#troubleshooting)

---

## Installation

Requires the Java toolchain set in `build.gradle` (Java 25). Nothing else. Gradle ships with the repository.

```bash
git clone https://github.com/vijindal/expMCS.git
cd expMCS
./gradlew build
```

Verify the install with a small run:

```bash
./gradlew run --args="calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5 L=4 nEquil=200 nAvg=400"
```

You should get an enthalpy of about 2200 J/mol. Monte Carlo results are statistical, so the digits vary between runs.

---

## Core concepts

Four things identify a calculation.

**Elements** — the alloy system, hyphenated in a fixed order, e.g. `Nb-Ti` or
`Mo-Nb-Ta`. The order matters: it determines which element is `A`, `B`, `C` in
ECI names, and which one is derived when you omit a mole fraction.

**Structure** — the crystal lattice, e.g. `BCC_A2` (disordered body-centred
cubic), `FCC_A1`, `HCP_A3`, `BCC_B2` (ordered).

**Model** — the cluster approximation. `T` means the tetrahedron approximation:
the largest cluster retained is a 4-site tetrahedron. This sets how much
short-range order the model can represent.

**Engine**: Metropolis Monte Carlo (`MCS`) on a supercell. It is the only engine.
Earlier versions (named CEWorkbench) also had a Cluster Variation Method engine.
It has been removed. CVM calculations are now done in expCVM.

Together these pick a **Hamiltonian**: the set of effective cluster interactions
(ECIs) describing how much energy each cluster configuration contributes. Without
ECIs for your system, no calculation is possible — see
[Adding a new system](#adding-a-new-system).

---

## Supported systems

**Cluster basis** (the mathematics is implemented):

| Structure | Model | Components |
|---|---|---|
| BCC_A2 | T | 2, 3, 4 |
| FCC_A1 | T | 2, 3, 4 |
| HCP_A3 | T | 2, 3, 4 |
| BCC_B2 | T | 2 |

**Shipped ECI data** (calculations work out of the box):

| System | Structure |
|---|---|
| Nb-Ti | BCC_A2 |
| Nb-Zr | BCC_A2 |
| Nb-Ti-V | BCC_A2 |
| Nb-Ti-V-Zr | BCC_A2 |

These two tables are different, and the difference matters. A structure being in
the first table means expMCS *can* handle it; only systems in the second
have interaction data included. For anything else you supply ECIs yourself.

---

## Using the web viewer

```bash
./gradlew runGui        # desktop window (JavaFX WebView; no browser or port needed)
./gradlew runWeb        # headless server for a browser tab: http://localhost:8765
```

Opens a local page (default `http://localhost:8765`, loopback only; `--args="--port 9000 --no-open"` to change).
The window is built for one job: running an MCS calculation.

- **Left column — inputs.** Hamiltonian (system dropdown in the header), ensemble, composition
  (the last element is derived), temperatures, supercell size L, seed, equilibration and
  averaging sweeps, and **Run** (it becomes **Stop** while a run is active).
  - **REMC** (replica exchange, T-dependent ECI): a comma-separated temperature list, at least 2.
  - **CMC** (canonical MC): one temperature.
- **Top right — live energy trace.** Energy per site (J/mol) against sweep (CMC) or exchange
  round (REMC), updated while the run is in progress. The equilibration phase is shaded and a
  running mean is drawn. For REMC, a selector picks which temperature's replica is shown.
- **Below — summary table.** ⟨H⟩, S, G, Cv, acceptance rate, τ_int, N_eff and swap rate, with
  errors and units, one row per temperature. While running it shows the running ⟨E⟩.
- **View ▾ — optional blocks**, computed on first use from the stored final configuration and
  remembered between sessions: 1NN pair SRO (on by default), properties vs T (REMC), multipoint
  SRO, cluster statistics, 3D supercell, diffraction S(q). They can be switched on and off after
  the run without re-running.
- **Export ▾** — JSON (inputs, summary, trace), trace CSV, series CSV, structure XYZ, trace PNG.

Each optional block is labelled with its temperature and its source. The 1NN pair SRO and the
multipoint SRO are **averages over the run**. The cluster statistics, 3D supercell and diffraction
describe the **final configuration** of the selected replica (a single snapshot, so they are
noisier at small L). The summary table is averaged over all averaging sweeps.
Only the last run is kept. SGMC, VC-SGC and V_ij runs are available through the CLI and JSON
API but not in this window.

## Using the command line

```bash
./gradlew run --args="<mode> <elements> <structure> <model> [options]"
```

| Mode | Purpose |
|---|---|
| `calc_min` | Single-point calculation at a given T and composition |
| `type2` | Temperature scan at equiatomic composition |
| `type1a` | Cluster identification only |
| `type1b` | Scaffold an empty Hamiltonian |
| `all` | `type1a` → `type1b` → `type2` |
| `view` | Print a Hamiltonian's ECI table |
| `api` | JSON in/out — see [API.md](API.md) |

Add `--verbose` to any mode for more detail.

> `ternary_grid` and `quaternary_square` are separate JSON stdin/stdout
> subcommands (not part of the `<mode> <elements> <structure> <model>`
> pattern above) for composition-grid scans — see [API.md](API.md).

### Examples

```bash
# Binary at 1000 K, equiatomic
./gradlew run --args="calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5"

# Quaternary
./gradlew run --args="calc_min Nb-Ti-V-Zr BCC_A2 T 1273 Ti=0.25 V=0.25 Zr=0.25"

# Inspect the ECIs being used
./gradlew run --args="view Nb-Ti BCC_A2 T"
```

`calc_min` prints the enthalpy. For its error, the heat capacity and SRO, use the
[JSON API](API.md). G and S come only from a temperature scan at fixed
composition (thermodynamic integration of the enthalpy).

---

## Specifying composition

Composition is given as **`Element=fraction`** pairs. Never as bare numbers —
positional mole fractions are not accepted.

```bash
Ti=0.5                    # binary Nb-Ti: Nb derived as 0.5
Ti=0.33 V=0.34            # ternary Nb-Ti-V: Nb derived as 0.33
Ti=0.25 V=0.25 Zr=0.25    # quaternary: Nb derived as 0.25
```

**You may omit one element** — its fraction is derived so the total is 1. Omit
none and the values must already sum to 1. Omit two or more and you get an
`Underdetermined` error, because the composition isn't uniquely defined.

This is deliberate. An earlier positional convention silently produced wrong
answers for systems with three or more components, because there was no way to
tell which number belonged to which element. Naming them removes the ambiguity.

---

## Reading the output

```
  T           :         1000.0 K
  x           : [0.5000, 0.5000]
  H (J/mol)       :      2214.3770000563
```

| Quantity | Meaning |
|---|---|
| **G** | Gibbs energy of mixing, J/mol. Temperature scan only. Negative favours the solid solution over separated pure elements. |
| **H** | Enthalpy of mixing, J/mol. Negative = ordering tendency, positive = clustering. |
| **S** | Configurational entropy, J/(mol·K). Temperature scan only. Compare against the ideal value R·ln(K) for K components. It is lower when short-range order removes configurational freedom. |

Useful reference points: R·ln 2 = 5.763, R·ln 3 = 9.134, R·ln 4 = 11.526
J/(mol·K). An entropy close to these means a nearly random solution; well below
means significant SRO.

Correlation functions describe the sampled cluster populations. They are
mainly diagnostic — for a physical picture of ordering, use SRO instead.

---

## Short-range order

Calculations produce **Cowley-Warren SRO parameters**, which quantify how
far the atomic arrangement departs from random:

```
α = 1 − p(unlike pair) / (x_P · x_R)
```

| α | Meaning |
|---|---|
| **< 0** | Unlike neighbours *enriched* — ordering |
| **= 0** | Random solution |
| **> 0** | Unlike neighbours *depleted* — clustering / phase-separation tendency |

Reported per neighbour shell (`1NN`, `2NN`) and per element pair. Magnitudes
typically fall as temperature rises, since thermal disorder washes order out —
though in a multicomponent system an individual pair need not decrease
monotonically, because pairs compete for the same atoms.

SRO is currently exposed through the [JSON API](API.md#short-range-order) and
the Java API.

---

## Where your data lives

```
data/CEWorkbench/            (or ~/CEWorkbench/)
 ├─ inputs/
 │   ├─ clus/                cluster geometry, e.g. BCC_A2-T.txt
 │   └─ sym/                 symmetry operations, e.g. BCC_A2-SG.txt
 └─ hamiltonians/
     └─ Nb-Ti-V-Zr_BCC_A2_T_CVCF/
         └─ hamiltonian.json      ← the CEC database (ECI values)
```

### Subsystems come from the CEC database

`Nb-Ti-V-Zr_BCC_A2_T_CVCF` is marked as a **CEC database** (`"database": true`).
Pick any 2, 3 or 4 of its elements — `Nb-Ti`, `Ti-V-Zr`, … — and expMCS extracts that
subsystem's CECs from it. In the CVCF basis lower-order CECs carry over unchanged,
so nothing is recalculated, and there is no separate file per subsystem.

List the elements in the database's order (`Nb-Ti-V-Zr`): `Nb-Zr` works, `Zr-Nb` is
rejected with a message giving the right order. To see a subsystem's CECs:

```bash
./gradlew run --args="view Nb-Zr BCC_A2 T"
```

In the app window, tick the elements under **System** and press **View CECs**.

expMCS looks for this directory in order:

1. `$CEWORKBENCH_DATA` (or `-Dceworkbench.data=...`)
2. `./data/CEWorkbench` relative to where you launched it
3. `~/CEWorkbench`

The data folder and the `CEWORKBENCH_DATA` setting keep their earlier names on purpose.

**Set `CEWORKBENCH_DATA` if you run from anywhere other than the project
directory** — otherwise the inputs won't be found.

### The Hamiltonian file

```json
{
  "elements": "Nb-Ti",
  "structurePhase": "BCC_A2",
  "cecTerms": [
    { "name": "e21AB", "a": 6240.0, "b": 0.0 },
    { "name": "e22AB", "a": 3120.0, "b": 0.0 }
  ]
}
```

Each term is an ECI evaluated as **`a + b·T`** — put a temperature-independent
value in `a` and leave `b` at 0 unless you have a temperature-dependent fit.
Units are J/mol.

Term names identify clusters: `e21`/`e22` are 1st- and 2nd-nearest-neighbour
pairs, `e3` triangles, `e4` tetrahedra. The trailing letters are element pairs
by position — for `Nb-Ti-V`, `AB` is Nb-Ti, `AC` is Nb-V, `BC` is Ti-V.

**Names must match the basis exactly.** A name that doesn't match is not a
warning — the calculation refuses to run, because a silently-ignored ECI would
produce plausible but wrong energies. To see the exact names your system
expects, use the `describe` call in [API.md](API.md#discovering-what-a-system-expects).

---

## Adding a new system

To calculate a system with no shipped ECIs:

1. Confirm the structure and component count are in
   [Supported systems](#supported-systems).
2. Obtain ECIs — typically by fitting to first-principles energies with a
   cluster-expansion tool, then converting to the CVCF basis in J/mol.
3. Create `hamiltonians/<elements>_<structure>_<model>_CVCF/hamiltonian.json`
   with those values. Add `"database": true` if its subsystems should be served
   from it. Don't add a file for a subsystem of an existing database: it would be
   ignored.

Passing ECIs **inline** through the [JSON API](API.md) avoids the file layout
entirely, and is the better route when another program generates them.

---

## Troubleshooting

### "No CECs for … no CEC database covers these elements"

There are no ECIs for that system: no database contains all its elements, and
there is no stored `<elements>_<structure>_<model>_CVCF` file. Check the element
symbols. See [Adding a new system](#adding-a-new-system).

### "Elements must be distinct and listed in the CEC database's order"

Reorder the elements as the message says, e.g. `Nb-Zr` instead of `Zr-Nb`.

### "Failed to load cluster file"

expMCS cannot find its `inputs/` directory. Set `CEWORKBENCH_DATA` to your
`data/CEWorkbench` path, or run from the project root.

### "Unknown element 'Xx' for system [Nb, Ti]"

A composition name doesn't match the element list. Spelling is flexible on case
but the symbol must be one of the system's elements.

### "Underdetermined: N elements unspecified"

You omitted more than one mole fraction. Specify all but one.

### "Only one condition axis may vary per scan"

Both temperature and a composition have differing Start and End. Fix one of them
to a single value. Multi-dimensional scans require repeated calls.

### "ECI_VALIDATION_FAILED"

Supplied ECI names don't line up with the basis. The error lists `unmatched`
(names not recognized), `unmapped` (basis entries you didn't supply), and
`expected` (the full correct list). Both problems are fatal by design — see
[the Hamiltonian file](#the-hamiltonian-file).

### When a result looks noisy

Monte Carlo results are statistical. To judge whether a result is converged:

- Check `stdEnthalpy` in the [JSON API](API.md). It is the standard error.
- Increase `L`, `nEquil` and `nAvg` and see whether the value moves.
- Fix the `seed` to compare runs fairly.
- Low temperatures equilibrate slowly. Use more equilibration sweeps there.

### Results look physically wrong

Sanity checks worth running before trusting a number:

- Entropy (temperature scan) should be **below** R·ln(K) and should **increase** with temperature.
- Enthalpy of mixing should approach zero as temperature rises.
- Gibbs energy (temperature scan) should **decrease** monotonically with temperature.
- At a pure element, G, H, and S should all be ≈ 0.

If any of these fail, suspect poor sampling first (small `L`, short runs), then the ECI values.
