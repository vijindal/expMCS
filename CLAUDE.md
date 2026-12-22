# CLAUDE.md — expMCS

Agent context file. Read this before touching any code.

---

## What this project is

A Java application (CLI, JSON API, and a local web UI) for **Cluster Expansion (CE) thermodynamic calculations** on alloy systems. It identifies cluster basis functions, manages effective cluster interaction (ECI) Hamiltonians, and computes thermodynamic quantities with Metropolis Monte Carlo (MCS), the only engine. Earlier versions (named CEWorkbench) also had a Cluster Variation Method (CVM) engine. It was removed in commit `dd9d635`.

Three types of work:
- **Type-1a** — Cluster identification (4 stages: geometry → CF basis → C-matrix → CVCF transform)
- **Type-1b** — Scaffold an empty Hamiltonian JSON from cluster identification results
- **Type-2** — Thermodynamic calculation by MCS. H, Cv, SRO and CFs come from one point. G and S come only from a temperature scan at fixed composition (thermodynamic integration).

---

## Build and run

```bash
# App window (local web UI)
./gradlew runGui

# CLI — full pipeline with defaults
./gradlew run --args="all Nb-Ti BCC_A2 T"

# CLI — single-point MCS calculation (prints H)
./gradlew run --args="calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5 --verbose"

# CLI — temperature scan
./gradlew run --args="type2 Nb-Ti BCC_A2 T --verbose"

# Compile only
./gradlew compileJava
```

All Gradle tasks: `run` (CLI), `runGui` (app window), `runWeb` (headless), `runCli`, `runDebugCli`,
`build`, `test`, `installDist` (builds the launcher the
JSON API is invoked through).

---

## Package layout

```
org.ce
├─ ExpMcs.java               Desktop launcher: starts the web server, opens an app window
├─ ExpMcsContext.java        App-level wiring; shared by web UI and CLI
│
├─ model/                    Cluster math, Hamiltonian, MCS engine, persistent state, disk I/O
│   ├─ ModelSession.java     Immutable session (see below — most important class)
│   ├─ ThermodynamicResult   Result DTO (G/H/S, CFs, SRO)
│   ├─ ProgressEvent         Structured progress events for charts
│   ├─ PhysicsConstants      R_GAS etc.
│   ├─ cluster/              Cluster geometry, CF basis, C-matrix, CVCF pipeline
│   │   ├─ ClusterCFIdentificationPipeline  Stages 1–4, produces PipelineResult
│   │   ├─ CMatrixPipeline   C-matrix build
│   │   ├─ CvCfBasis         CVCF basis registry + transformation matrices
│   │   └─ StructurePhaseRegistry, SpaceGroup, ClusterMath, LinearAlgebra, …
│   ├─ mcs/                  MCS supercell state, geometry, Metropolis engine
│   │   ├─ MCSGeometry       Expensive per-(session, L) geometry; built once
│   │   ├─ MCSRunner         forTemperature(): ECI evaluation + transform
│   │   ├─ MetropolisMC      Sweep loop, accept/reject, raw observables
│   │   ├─ LatticeConfig     Atomic occupation array; mutable supercell state
│   │   ├─ Embeddings, LatticeDecomposer, McsSuggester
│   │   └─ McSimulationEngine, ReplicaExchangeEngine, SemiGrandCanonicalEngine
│   ├─ hamiltonian/          CECEntry (+CECTerm), CECEvaluator, CecDatabase (where a
│   │                        system's CECs come from), SubsystemExtractor
│   └─ storage/              Workspace (paths, SystemId), InputLoader
│
├─ calculation/              Public API, vocabulary, discovery, dispatch
│   ├─ Conditions/Range/ConditionsScan  Named conditions (see API contract below)
│   ├─ CalculationDescriptor Vocabulary: Property, Mode, Parameter, Registry
│   ├─ EciValidator          Strict ECI name/coverage validation
│   ├─ CalculationResult, QuantityDescriptor, ResultFormatter
│   └─ workflow/
│       ├─ CalculationService        calculate/calculateScan + execute
│       └─ thermo/ ThermodynamicWorkflow, MCSStatisticsProcessor
│
└─ ui/
    ├─ cli/   Main.java, ApiCommand.java (JSON API)
    ├─ web/   ExpMcsWebServer (HTTP + SSE jobs); UI in src/main/resources/web/
    (ExpMcsWindow, in org.ce, shows that UI in a JavaFX WebView; Export uses a native Save dialog)
    └─ mcp/   MCP server
```

**Dependency rule:** `ui` → `calculation` → `model`. Never reverse. `model` has no upward deps.

## Layer roles

**`model/`** — Cluster math, the Hamiltonian, and the MCS engine.

**`calculation/`** — **Public API, discovery, and dispatch.**
1. **API**: `CalculationService.calculate`/`calculateScan` is the single named entry
   point (see below). CLI, web UI, and external JVM callers all bottom out here.
2. **Discovery**: `CalculationDescriptor.Registry` tells the UI what can be
   calculated and which parameters a form needs.
3. **Statistics**: post-processing that must not live in the model layer
   (`MCSStatisticsProcessor` — τ_int, block averaging, jackknife Cv). Note this
   class exists but is not currently wired into `ThermodynamicWorkflow.runMcs`.

**`ui/`** — Collects inputs, dispatches, renders. No physics, no statistics.

---

## The calculation API contract

One entry point, used identically by CLI, web UI, and external callers — modelled on
pycalphad's `equilibrium(dbf, comps, phases, conditions)`:

```java
ThermodynamicResult r = service.calculate(session, conditions, property, sink, eventSink);
List<ThermodynamicResult> pts = service.calculateScan(session, scan, property, sink, eventSink);
```

- **Composition is named, never positional.** `Conditions(T, Map.of("Ti", 0.5))`.
  Any one element may be omitted and is derived to sum to 1. There is no
  "index 0 is the dependent species" convention any more — it caused a real
  silently-wrong-answer bug and was removed.
- **`ConditionsScan`** folds T and composition ranges into one object; at most one
  axis may vary per scan (enforced in the constructor).
- **MCS algorithm parameters** (`L`, `nEquil`, `nAvg`) go in `McsParams`, not in
  `Conditions` — they are not physical conditions.
- `execute(modelSpecs, jobSpecs, …)` still exists for metadata-driven
  form, but delegates to `calculateScan`, so there is one code path underneath.
- **External (non-JVM) callers** use the `api` subcommand: JSON on stdin/stdout.
  See README for the schema.

**Two hazards this API guards against — do not weaken them:**

1. **ECI names are matched by string.** `CECEvaluator` silently leaves an unmatched
   term's interaction at `0.0` and still reports success. `EciValidator` rejects
   both unmatched names and incomplete coverage before any calculation runs, reusing
   `CECEvaluator`'s own alias rules so the two cannot diverge.
2. **MCS results are statistical.** Report the error bars (`stdEnthalpy`) and do not
   compare runs with different seeds or sweep counts as if they were exact.

---

## The session contract — read this carefully

`ModelSession` is the central object. It is **immutable** and holds pre-computed
state for one (elements, structure, model, engine) identity:

| Field | Type | Content |
|-------|------|---------|
| `systemId` | `Workspace.SystemId` | elements / structure / model |
| `cecEntry` | `CECEntry` | loaded Hamiltonian (ECI terms) |
| `resolvedHamiltonianId` | `String` | actual Hamiltonian ID used, or `<inline>` |
| `engineConfig` | `EngineConfig` | `MCS` (the only value) |

**Built by** `ModelSession.Builder.build(systemId, engineConfig, progressSink)`, which
gets the CECs from `CecDatabase.lookup` (see "CEC databases" below) and checks every
term is finite.

An overload `build(systemId, engineConfig, cecEntry, progressSink)` takes a
caller-supplied `CECEntry` and skips the store — used by the JSON API when an
external tool supplies its own ECIs. Sessions built that way must **not** go through
`CalculationService.getOrBuildSession`, whose cache is keyed only on
(systemId, engineConfig) and would collide with a stored-Hamiltonian session.

**What `build()` does NOT do:** it does not run cluster identification. Despite the
name, the expensive Stage 1–4 pipeline runs lazily inside
`MCSGeometry.build(...)`. `ThermodynamicWorkflow` holds an `McsCache` keyed on
(session, L, T).

**Passed as first arg** to all `CalculationService` and `ThermodynamicWorkflow`
calculation methods. Never null.

---

## Dataflow

**Type-1a — cluster identification** (`ClusterCFIdentificationPipeline.runFullWorkflow`):
Stage 1 geometric symmetry → Stage 2 algebraic CF orbits → Stage 3 orthogonal
C-matrix → Stage 4 CVCF transformation. Produces `PipelineResult`, held in memory.

**Type-2 MCS** — `ThermodynamicWorkflow.runMcs`:
```
MCSGeometry.build(session, L)             cached per (session, L)
  → MCSRunner.forTemperature(geo, session, T)   ECI eval + transform, cached per T
     → MetropolisMC                             equilibration + averaging sweeps
```

---

## ID conventions

| ID | Formula | Example |
|----|---------|---------|
| `hamiltonianId` | `{elements}_{structure}_{model}` | `Nb-Ti_BCC_A2_T` |
| CVCF Hamiltonian | `{hamiltonianId}_CVCF` | `Nb-Ti_BCC_A2_T_CVCF` |
| `clusterId` | `{structure}_{model}_{ncomp}` | `BCC_A2_T_bin` |
| ncomp suffix | 2→`bin`, 3→`tern`, 4→`quat` | — |

`SystemId` derives these. Use `SystemId.hamiltonianId()` and `SystemId.clusterId()` — do not construct them by hand.

---

## CVCF basis only

The Hamiltonian is always in the CVCF basis. There is no "ORTHO" mode.

---

## Input file naming convention

Cluster files: `inputs/clus/<structure>-<model>.txt` → e.g. `clus/BCC_A2-T.txt`
Symmetry files: `inputs/sym/<structure>-SG.txt` → e.g. `sym/BCC_A2-SG.txt`

`ModelSession.Builder` derives these paths automatically from `SystemId.structure` and `SystemId.model`. Do not hard-code file paths.

---

## Web UI job lifecycle

The UI is plain HTML/JS in `src/main/resources/web/`, served by `ExpMcsWebServer`
(JDK `HttpServer`, loopback only, same JVM as the backend).

1. `POST /api/job/start?kind=cvcf` starts a job on a virtual thread and returns an id.
   The request is validated first (L, T, sweeps, composition, temperature list).
2. `GET /api/job/events?id=` is a server-sent-event stream: `progress`, `trace_init`,
   `trace` (live energy), then `result`, `error` or `cancelled`. **A disconnected stream
   cancels the job.** `POST /api/job/cancel?id=` cancels explicitly.
3. The job calls the same `ThermodynamicWorkflow` / MCS engines as the CLI. There is no
   separate "build session" step: sessions are built or reused on demand.
4. UI jobs return a *lite* result (series + trace). Heavy blocks (order, structure,
   diffraction) are computed lazily from the stored final configurations via
   `GET /api/result/block?id=&rep=&block=`. The last 4 results are kept server-side.

**Thread rule:** session building and calculation are blocking and slow. Never run them on
an HTTP handler thread; run them inside a `Job`.

---

## CEC databases — where a system's CECs come from

`model/hamiltonian/CecDatabase` is the one place that decides this. The session builder,
CLI `view`, MCP `list_systems`/`view_hamiltonian` and the web UI (`/api/systems`,
`/api/cec`) all call it, so every frontend gets the same numbers for the same system.

- A stored Hamiltonian with `"database": true` in its JSON is a **CEC database**. Today
  that is `Nb-Ti-V-Zr_BCC_A2_T_CVCF` (Jindal & Lele 2025).
- Any subsystem of a database's elements (2 or more, same structure/model) is
  **extracted** from it with `SubsystemExtractor`. CVCF CECs are inherited unchanged
  (Eq. 30), so this is extraction, never transformation. The session's
  `resolvedHamiltonianId` then reads e.g. `Nb-Ti-V-Zr_BCC_A2_T_CVCF[Nb-Ti]`.
- **No file is kept per subsystem.** A stored file for an element set a database covers
  is ignored (with a log warning). The old per-subsystem files were moved to
  `data/CEWorkbench/archive/hamiltonians/`: the Nb-Zr one had unresolvable term names
  (every run with it had zero interactions) and the V-Zr one had different values from
  the database.
- **Elements must be in the database's order** (`Nb-Ti`, not `Ti-Nb`). CVCF letters
  A, B, C, … follow that order and some callers still pass composition positionally, so
  any other order is rejected, never silently reordered.
- An element set no database covers (`Al-Nb-Ti-V`, `Mo-Nb-Ta`) loads its own stored file.
  Two databases covering the same elements is an error.
- `CecDatabaseTest` checks that all 11 Nb-Ti-V-Zr subsystems resolve and pass
  `EciValidator`.

User-supplied CECs (inline, `Builder.build(..., cecEntry, ...)`) are a separate path and
are not affected.

---

## Workspace location

```
~/CEWorkbench/              (default, or ./data/CEWorkbench/ if it exists locally)
 ├─ inputs/clus/            cluster coordinate files
 ├─ inputs/sym/             symmetry group files
 ├─ hamiltonians/<id>/hamiltonian.json   CEC databases + stand-alone systems only
 └─ archive/hamiltonians/   superseded per-subsystem files (never read)
```

`new Workspace()` picks `./data/CEWorkbench/` if it exists, otherwise `~/CEWorkbench/`. Use `appCtx.getWorkspace()` to get paths — do not construct paths manually.

---

## Progress streaming pattern

All long-running operations accept `Consumer<String> progressSink` (text lines → progress messages) and `Consumer<ProgressEvent> eventSink` (structured events → live traces). Both may be null — always null-check before calling. Use the `emit(sink, msg)` helper pattern already present in each class.

```java
// correct
if (sink != null) sink.accept(msg);

// or the helper already in most classes
private static void emit(Consumer<String> sink, String msg) {
    if (sink != null) sink.accept(msg);
}
```

---

## What not to do

- Do not specify composition positionally. Use `Conditions` with element names —
  the positional convention caused a real silently-wrong-answer bug and was removed.
- Do not weaken `EciValidator` or duplicate `CECEvaluator`'s alias-matching rules.
  A second, divergent copy would let a name validate and then fail to map, silently
  zeroing that interaction.
- Do not report an MCS result without its error bar, and do not show G or S for a single
  point. They exist only after thermodynamic integration over a temperature scan.
- Do not run cluster identification eagerly in `ModelSession.Builder` — it is
  deliberately lazy, inside `MCSGeometry.build`.
- Do not store mutable state in `ModelSession` — it is shared read-only across all
  scan points.
- Do not add calculation-layer imports to `ModelSession.Builder` or anything else in
  `model/` — the dependency rule is one-way.
- Do not route a caller-supplied-ECI session through
  `CalculationService.getOrBuildSession` — its cache key would collide with the
  stored-Hamiltonian session for the same system.
- Do not run calculations on an HTTP handler thread — start a `Job` and stream its events.
- Do not add a stored Hamiltonian for a subsystem of a CEC database, and do not load
  Hamiltonians straight from `HamiltonianStore` in a frontend — go through
  `CecDatabase.lookup` so every caller gets the same CECs.

---

## Ternary isothermal-section plotting — why Python renders, Java computes

`TernaryGridScan` (Java, in-process, session-cached) sweeps a 2-D composition
grid over a 3-component system at fixed temperature and computes it directly
against `CalculationService.calculate` — not through `ConditionsScan`, which
supports only one varying axis at a time (temperature XOR one composition
element; see its class doc) and cannot express a full ternary sweep.

Rendering the result as a ternary contour is delegated to
`scripts/isothermal_section.py` (mpltern) rather than drawn in Java. This was
a deliberate choice, not a shortcut: no maintained Java library offers
ternary contour plotting — JFreeChart has no ternary axis support, and the
one abandoned point-plotting library found (`jTernaryPlot`, last updated
2013, unclear license) has no fill/contour capability. Plotly was also
checked and rejected: neither plotly.js nor Python plotly has a native
ternary contour trace either — Python's `figure_factory.create_ternary_contour`
is a convenience wrapper that does the same barycentric-to-Cartesian
transform-and-mask mpltern does internally, and that wrapper doesn't exist in
JS at all. mpltern is the only option that provides real ternary contour
support without hand-rolling the triangle geometry.

Java remains the sole source of truth for the physics: `TernaryPlotRenderer`
writes the already-computed grid to a temp JSON file and shells out to the
script's `--from-json` mode, which only turns numbers into pixels — it never
recomputes anything. This split (Java computes / Python renders) is shared
by the
JSON API (`TernaryGridCommand`'s `"render":true`), so there is one rendering
code path, not two.

### Four composition regions, each handled differently

Every grid point falls into exactly one region, classified by how many of
its three mole fractions are exactly zero:

- **Interior** (all three &gt; 0) — a genuine ternary MCS run via the
  session passed into `TernaryGridScan.run`. If the run throws or gives no
  value (NaN), the point is skipped and no synthetic data is substituted
  for it.
- **Edge** (exactly one = 0) — never evaluated on the ternary Hamiltonian at
  all. Swept as its own 1-D scan on a genuine **binary** MCS session.
  `BinarySubsystemExtractor` extracts the binary-pair CVCF terms
  (point/pair/triangle/tetrahedron terms whose CVCF name refers only to the
  two edge elements — e.g. `e21AB`, `e22AB`, `e3AB`, `e4AB`) from the ternary
  Hamiltonian's `cecTerms`, renamed to the binary basis's own A/B letter
  assignment, and builds a real 2-component `ModelSession` from them (cached
  per pair for the life of the scan). This is sound because binary-cluster
  CECs are inherited unchanged into any higher-order system containing that
  pair (Eq. 30 of the paper) — no transformation, only extraction. Evaluating
  the ternary Hamiltonian at a zero-composition edge was tried first. The
  true binary problem has a smaller configuration space and is the sounder
  calculation.
- **Corner** (two = 0, i.e. a pure element) — no calculation at all. G/H/S
  are trivially 0 by definition (nothing to mix with a single component).
  Pair SRO's Eq. 40 reference `x_P*x_R` is 0 there, making alpha
  mathematically undefined, so no point is emitted for SRO at a corner.

An earlier version of this scan tried to paper over interior near-edge
failures by linearly interpolating between the nearest edge value and a
converged interior point further along the same composition ray. This was
removed: for a near-**corner** interior point (two mole fractions both
small, but nonzero), "nearest edge" is ambiguous between two edges, and the
single-axis interpolation could snap the result almost entirely onto one
edge's value — producing a visibly wrong, discontinuous-looking point right
next to the correct interior contour. Skipping non-convergent points outright
is simpler and never wrong; only real solved values (interior, edge, or the
analytic corner) are ever reported.

### SRO in the ternary grid — why only pair SRO, and why some CFs are skipped

`TernaryGridScan.Quantity` is either a `PropertyQuantity` (G/H/S) or a
`PairSroQuantity` (1st-neighbour Cowley-Warren pair SRO for one unlike
species pair). Both route through the same single-point `calculate` call —
every MCS calculation already computes SRO as a side effect
(`ThermodynamicWorkflow.computeSro`), so `PairSroQuantity` just extracts a
different field from the same `ThermodynamicResult`, not a separate
calculation path.

Only pair SRO (1NN) is exposed. Extending this to triangle/tetrahedron
multi-site SRO looks straightforward at first — cluster probabilities for
*every* cluster type are already available via
`CVMGibbsModel.State`'s cluster variables — but most CVCF correlation
functions for triangle/tetrahedron clusters are not single physical
probabilities. `CvCfBasis.VSpec` makes this explicit: each CF is defined as
either `product(...)` (a single site-atom-pair probability, directly
SRO-eligible via `alpha = 1 − ρ/reference`) or `diff(...)`/`combo(...)` (a
signed linear combination of multiple probabilities, e.g. the ternary
binary-triangle CFs `v3AB = ρ^RPR − ρ^PRP`). A `diff`-type CF has no natural
`[0,1]` reference, so `1 − value/reference` isn't meaningful for it.

The literature confirms there's no shortcut around this: Goff, Li, Sinnott,
Dabo (PRB 104, 054109, 2021) — one of the two papers the Eq. 41 SRO code
cites — define one SRO-like parameter per distinct, symmetry-labeled
*occupation probability*, never on a signed difference of probabilities.
Nor does the "orthogonal" (Chebyshev/Inden-polynomial) basis used internally
by `CMatrixPipeline`/`ClusterCFIdentificationPipeline` help: those orthogonal
CFs are themselves signed polynomial moments of occupation, related to the
CVCF `diff`-type CFs by an invertible linear transform (`CvCfBasis`'s
`T`/`Tinv`) — swapping basis just trades one signed combination for another,
it doesn't produce a probability. If multi-site SRO is added later, the
`diff`-type CFs need to be split into their constituent `product(...)` terms
(each a real probability with a real reference) rather than computed
directly from the CF as defined.

**A pair-SRO scan only attempts that pair's own edge.** `PairSroQuantity`
(A,B) is undefined on the *other* two binary edges of a ternary system —
those edges each exclude one of A/B, so the pair being asked about doesn't
even exist there. `TernaryGridScan.run` checks `isPairEdge` before running
the edge's binary solve for an SRO request and, if it's the wrong edge,
skips the point without attempting a calculation or counting it in
`skipped` — exactly like a corner. This matters for interpreting `skipped`:
before this check existed, an SRO scan's `skipped` count included every
point on the two irrelevant edges (a large, systematic inflation that made
SRO look far less reliable than G/H/S on the *same* underlying MCS runs,
when in fact the interior/edge success rate is identical — verified by
diffing the exact composition sets that succeeded for G vs. SRO on the same
grid). After the fix, `skipped` means the same thing for every quantity:
a real computation was attempted and failed.

---

## Quaternary square-plot plotting — square geometry, always-both-variants design

`QuaternarySquareScan` (Java, in-process, session-cached) sweeps a 2-D
`(X,Y)` unit-square grid over a 4-component system at fixed temperature,
mapping to the quaternary composition simplex via the paper's Fig. 20
formula (slot0..slot3 are role labels, not literal elements — which system
element plays which slot is caller policy, see `run`'s `slotOrder`
parameter):

```
x(slot0) = Y(1-X)
x(slot1) = (1-X)(1-Y)
x(slot2) = X(1-Y)
x(slot3) = XY
```

This covers only a 2-D slice of the full 3-D quaternary simplex, not all of
it: the square's corners and boundaries land exactly on the tetrahedron's
corners/edges, but the interior sweeps one particular family of paths
through the tetrahedron's interior, not every possible quaternary
composition — the same caveat `TernaryGridScan`'s triangle doesn't need,
since a 2-D triangle *is* the full ternary composition space.

### Why two fixed slot orderings, always

`QuaternarySquareScan.Variant` (`STANDARD` / `V_ZR_SWAPPED`) exists at the
scan level — it swaps which formula expression feeds slots 2 and 3, so a
second square reaches edges the first cannot. But the frontend
(`QuaternarySquareCommand`) made a deliberate
simplification on top of that: rather than expose a `variant`/`slotOrder`
picker, it always computes and returns **exactly two** results for the
caller's elements A-B-C-D — `A-B-C-D` and `A-B-D-C` (last two swapped) —
both with `Variant.STANDARD`, varying `slotOrder` instead of `Variant` to
get the second parametrization. Together these two square parametrizations
reach all six binary edges of the composition tetrahedron; a single square
only reaches four.

This means `Variant.V_ZR_SWAPPED` is never actually invoked by any shipped
frontend today — a future reader grepping for its callers will only find it
in `QuaternarySquareScan` itself and in scratch smoke tests that exercise
the scan's raw API directly. It is not dead code: it is the mechanism the
"swap the last two elements" frontend behavior *could* have used, before
the design settled on expressing the swap via `slotOrder` instead, which
generalizes better (it works for any `slotOrder`, not just the specific
Nb-Ti-V-Zr-shaped case the enum's naming suggests).

### Region taxonomy — no `EDGE` region

Unlike the ternary triangle, the square's boundary geometry is genuinely
different, not just relabeled:

- A ternary triangle boundary zeroes exactly **one** mole fraction (a 1-D
  edge of a 2-D simplex) — `TernaryGridScan.Region.EDGE`, its own binary
  sub-session.
- A quaternary square boundary zeroes exactly **two** mole fractions at
  once. Working through the formula at a boundary, say X=0:
  `slot2 = X(1-Y) = 0` and `slot3 = XY = 0` simultaneously. This is already
  a **binary** point, not a three-element "edge" case — hence the region is
  named `SQUARE_EDGE_BINARY`, not `EDGE`.
- A square corner (X,Y both in {0,1}) zeroes exactly **three** mole
  fractions (a pure element), one more than a triangle corner's two.

Three regions total, reached from `zeroCount` (how many of the four mole
fractions are exactly 0) rather than which axis is at a boundary:

- **`INTERIOR`** (`zeroCount == 0`) — a genuine quaternary MCS run.
- **`SQUARE_EDGE_BINARY`** (`zeroCount == 2`) — a genuine binary MCS run,
  extracted the same way `TernaryGridScan`'s `EDGE` points are (see above),
  just for a 2-of-4 subset instead of 2-of-3.
- **`CORNER`** (`zeroCount == 3`) — no calculation; G/H/S are trivially 0;
  no point is emitted for SRO (undefined reference mole fraction).

`zeroCount` can never be exactly 1 under this parametrization — see
`QuaternarySquareScan.Region`'s Javadoc for the full derivation. An earlier
draft of this scan assumed (wrongly, by analogy with the triangle) that a
square boundary would zero exactly one component and built an `EDGE`
region and a ternary-subsystem fallback for it; a smoke test's region
counts immediately contradicted that assumption (`EDGE=0` where `>0` was
expected), and the dead ternary-fallback code was removed rather than left
unreachable.

### `SubsystemExtractor` generalizes `BinarySubsystemExtractor`

Solving a `SQUARE_EDGE_BINARY` point needs the same trick the ternary
`EDGE` case needed: extract a true lower-order sub-Hamiltonian rather than
evaluate the parent Hamiltonian at a zero-composition point (which stays
numerically fragile even where fewer elements are actually involved — see
the ternary section above). Here that means extracting a **binary**
sub-Hamiltonian from a **quaternary** parent — a 2-of-4 subset, not the
ternary case's 2-of-3.

Rather than duplicate `BinarySubsystemExtractor`'s letter-canonicalization
logic for a different subset size — which CLAUDE.md's "what not to do"
section explicitly prohibits for any ECI-matching logic — `SubsystemExtractor.extract(parentEntry,
parentElements, subsetElements)` generalizes it to **any N-of-M subset**
(2 ≤ N ≤ M). `BinarySubsystemExtractor.extractBinary` is now a thin wrapper
that calls it with a 2-element subset; behavior is unchanged (verified
byte-for-byte against `BinaryExtractionVerification`, which still passes
24/24 published Table 17 values). The three CVCF term-name spellings it
resolves — internal letter form (`v21AB`), positional (`CF_45`, via
`CvCfBasis`), and the paper's element-named form (`e2NbTi1`) — are
unchanged from the original class, just parameterized over subset size
instead of hardcoded to 2.

### Why Python still renders, but more simply

`SquarePlotRenderer` + `scripts/square_section.py` follow the same
Java-computes/Python-renders split as `TernaryPlotRenderer` (see above), but
the renderer itself is much thinner: the `(X,Y)` square is already
Cartesian, so no special ternary-axis library is needed — plain
`matplotlib.pyplot.tricontourf` over the (possibly irregular) computed point
set does the job.

Contour and colorbar levels are chosen via `matplotlib.ticker.MaxNLocator`
(`plt.MaxNLocator(nbins=10).tick_values(vmin, vmax)`), which auto-rounds to
a step sized to the *data's own range* — multiples of 1000 for a
Gibbs-energy plot spanning tens of thousands of J/mol, multiples of 0.05 for
an SRO plot spanning roughly [-1,1], multiples of 1 for an entropy plot
spanning a few J/mol·K — rather than a single hardcoded step that would look
wrong for at least one of those quantities. Colorbar tick labels are
formatted with thousands separators and only as many decimals as the chosen
step actually needs (`0` for a 1000-step, `2` for a 0.05-step).

### SRO — same caveats as ternary

Only 1st-neighbour pair SRO is exposed here too, for the identical reason:
most triangle/tetrahedron CVCF correlation functions are `diff`-type signed
combinations of probabilities, not a single physical probability with a
natural `[0,1]` reference — see the ternary section above ("SRO in the
ternary grid") for the full argument, which applies unchanged. A pair-SRO
request only attempts that pair's own `SQUARE_EDGE_BINARY` points, mirroring
`isPairEdge` in the ternary case.

---

## Key files for context

| File | Why |
|------|-----|
| `model/ModelSession.java` | Session contract + Builder — most important class |
| `model/storage/Workspace.java` | `SystemId`, ID derivation, path layout, data-root resolution |
| `model/cvm/CvCfBasis.java` | CVCF basis registry; expected ECI names per system |
| `model/hamiltonian/CECEvaluator.java` | Name→basis ECI mapping and its alias rules |
| `model/mcs/MCSGeometry.java` · `MCSRunner.java` · `MetropolisMC.java` | MCS geometry, ECI setup, sweep loop |
| `calculation/Conditions.java` | Named-composition API entry type |
| `calculation/EciValidator.java` | Strict ECI validation |
| `calculation/workflow/CalculationService.java` | Public API (`calculate`/`calculateScan`) |
| `calculation/workflow/thermo/ThermodynamicWorkflow.java` | MCS dispatch, caching, SRO wiring |
| `ui/cli/ApiCommand.java` | JSON API for external callers |
| `ui/cli/TernaryGridCommand.java` | JSON API for ternary composition-grid scans (`ternary_grid` subcommand); optional `"render":true` returns a base64 PNG |
| `calculation/workflow/TernaryGridScan.java` | In-process ternary composition-grid sweep, binary-edge fallback for edge points |
| `calculation/workflow/BinarySubsystemExtractor.java` | Thin wrapper over `SubsystemExtractor.extract` for one 2-element pair |
| `calculation/workflow/TernaryPlotRenderer.java` | Shells out to `scripts/isothermal_section.py` (mpltern) to render a grid result to PNG |
| `ui/cli/QuaternarySquareCommand.java` | JSON API for quaternary square-plot scans (`quaternary_square` subcommand); always returns two fixed slot-order results (A-B-C-D, A-B-D-C), each with its own optional `"render":true` PNG |
| `calculation/workflow/QuaternarySquareScan.java` | In-process quaternary (X,Y)-square composition sweep; region taxonomy INTERIOR/SQUARE_EDGE_BINARY/CORNER (no EDGE — see the square-plot section above) |
| `model/hamiltonian/SubsystemExtractor.java` | Extracts a sub-Hamiltonian for any N-of-M element subset; the engine behind `CecDatabase` and `BinarySubsystemExtractor` |
| `model/hamiltonian/CecDatabase.java` | Decides where a system's CECs come from: database subsystem extraction, or a stand-alone stored file |
| `calculation/workflow/SquarePlotRenderer.java` | Shells out to `scripts/square_section.py` (plain matplotlib) to render a square-plot grid result to PNG |
| `ExpMcsContext.java` | App wiring — how layers connect |

---

## Testing

Tests are JUnit tests under `src/test/java`. Run them with:

```bash
./gradlew test
```

`CliApiRegressionTest` pins the JSON API output. `ExpMcsWebServerTest` and
`ExpMcsMcpServerTest` cover the web and MCP frontends. Smoke-check the CLI after any
change to the calculation path (results are statistical, so values vary with the seed):

```bash
./gradlew run --args="calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5 L=4 nEquil=200 nAvg=400"
```

For MCS-specific changes (`model/mcs/**`), also run `AnalyticConfigVerificationTest` (it is
part of `./gradlew test`).

It cross-checks orthogonal CFs, CVCF CFs, energy, ΔE, and Metropolis trajectory against
configurations with independently-derivable ground truth (pure element, perfectly
ordered B2, perfectly random, composition boundaries) for K=2/3/4, not just
internal self-consistency between MCS's own code paths. This suite caught a real
point-CF-column-ordering bug that silently broke K≥3 CVCF energies while every
internal-consistency check kept passing. Internal-consistency-only checks are not
sufficient for the MCS correctness gate.

For changes to `SubsystemExtractor` or `BinarySubsystemExtractor`, check the extracted
binary pairs for Nb-Ti-V-Zr against Table 17 of Jindal & Lele 2025 as published, not
against the stored Hamiltonian file. The old `BinaryExtractionVerification` scratch class
was removed. No test replaces it yet.

For web-UI changes (`src/main/resources/web/**`, `ui/web/**`), start `./gradlew runWeb --args="--no-open --port 8765"` and run:

```bash
node scripts/ui-smoke.mjs
```

Drives the real page in headless Edge/Chrome over the DevTools protocol (Node >= 22): input
validation, live energy trace + Stop, a full REMC run, replica selector, lazy View-menu blocks,
a CMC run, exports, and zero console errors. Expect `RESULT: PASS`. Canvas plots are not pixel-checked.

