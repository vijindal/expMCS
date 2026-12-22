package org.ce.model;

/**
 * Thermodynamic equilibrium state produced by CVM or MCS engines.
 *
 * <p>Used by workflow and UI layers. Provides a stable, clean API with standard
 * thermodynamic field names (gibbsEnergy, enthalpy, entropy, stdEnthalpy, heatCapacity).</p>
 *
 * <p>All fields are public for direct, ergonomic access by consumers.</p>
 */
public class ThermodynamicResult {

    public final double   temperature;
    public final double[] composition;

    public final double   gibbsEnergy;
    public final double   enthalpy;
    public final double   entropy;       // NaN unless filled by thermodynamic integration
    public final double   stdEnthalpy;   // NaN if not from MCS
    public final double   heatCapacity;  // NaN if not from MCS
    public final double[] avgCFs;
    public final double[] stdCFs;
    /** The specific property that was requested for this calculation (optional). */
    public final org.ce.calculation.CalculationDescriptor.Property requestedProp;

    /** One Cowley-Warren pair SRO parameter. */
    public static final class PairSro {
        public final int i;
        public final int j;
        public final double probability;
        public final double reference;
        public final double alpha;

        public PairSro(int i, int j, double probability, double reference, double alpha) {
            this.i = i;
            this.j = j;
            this.probability = probability;
            this.reference = reference;
            this.alpha = alpha;
        }

        @Override
        public String toString() {
            return String.format("PairSro[%d-%d p=%.6f ref=%.6f alpha=%+.6f]",
                    i, j, probability, reference, alpha);
        }
    }

    /** Cowley-Warren quaternary tetrahedron SRO parameter. */
    public static final class TetrahedronSro {
        public final String cfName;
        public final double probability;
        public final double reference;
        public final double alpha;

        public TetrahedronSro(String cfName, double probability, double reference, double alpha) {
            this.cfName = cfName;
            this.probability = probability;
            this.reference = reference;
            this.alpha = alpha;
        }

        @Override
        public String toString() {
            return String.format("TetrahedronSro[%s p=%.6f ref=%.6f alpha=%+.6f]",
                    cfName, probability, reference, alpha);
        }
    }

    /**
     * Cowley-Warren short-range order parameters (Jindal &amp; Lele 2025, Eq. 40),
     * keyed by neighbour shell — {@code "1NN"} and {@code "2NN"}. Null if not
     * computed.
     *
     * <p>Set separately from the constructor via {@link #withSro} so the existing
     * constructor signatures stay unchanged.</p>
     */
    public java.util.Map<String, java.util.List<PairSro>> sro;

    /** Attaches SRO parameters and returns {@code this} for chaining. */
    public ThermodynamicResult withSro(
            java.util.Map<String, java.util.List<PairSro>> sro) {
        this.sro = sro;
        return this;
    }

    /**
     * Cowley-Warren quaternary tetrahedron SRO (Jindal &amp; Lele 2025, Eq.
     * 41), keyed by CVCF CF name (e.g. {@code "v4ABCD1"}). Null unless computed.
     */
    public java.util.Map<String, TetrahedronSro> tetrahedronSro;

    /** Attaches tetrahedron SRO parameters and returns {@code this} for chaining. */
    public ThermodynamicResult withTetrahedronSro(
            java.util.Map<String, TetrahedronSro> tetrahedronSro) {
        this.tetrahedronSro = tetrahedronSro;
        return this;
    }

    /** Per-species BCC B2 Bragg-Williams order parameters |x_c(alpha) - x_c(beta)|. */
    public double[] b2Lro;

    /** Attaches B2 LRO parameters and returns {@code this} for chaining. */
    public ThermodynamicResult withB2Lro(double[] b2Lro) {
        this.b2Lro = b2Lro;
        return this;
    }

    /** Per-species 1NN connected-component cluster size distributions. */
    public java.util.Map<Integer, org.ce.model.mcs.ClusterAnalyzer.ClusterDistribution> clusterDistributions;

    /** Attaches 1NN cluster size distributions and returns {@code this} for chaining. */
    public ThermodynamicResult withClusterDistributions(
            java.util.Map<Integer, org.ce.model.mcs.ClusterAnalyzer.ClusterDistribution> clusterDistributions) {
        this.clusterDistributions = clusterDistributions;
        return this;
    }

    /** Equilibrated final supercell configuration (MCS only). */
    public org.ce.model.mcs.LatticeConfig finalConfig;

    /** Attaches the final supercell configuration and returns {@code this} for chaining. */
    public ThermodynamicResult withFinalConfig(org.ce.model.mcs.LatticeConfig finalConfig) {
        this.finalConfig = finalConfig;
        return this;
    }

    public ThermodynamicResult(
            double temperature,
            double[] composition,
            double gibbsEnergy,
            double enthalpy,
            double entropy,
            double stdEnthalpy,
            double heatCapacity,
            double[] avgCFs,
            double[] stdCFs,
            org.ce.calculation.CalculationDescriptor.Property requestedProp) {

        this.temperature  = temperature;
        this.composition  = composition.clone();
        this.gibbsEnergy  = gibbsEnergy;
        this.enthalpy     = enthalpy;
        this.entropy      = entropy;
        this.stdEnthalpy  = stdEnthalpy;
        this.heatCapacity = heatCapacity;
        this.avgCFs       = avgCFs != null ? avgCFs.clone() : null;
        this.stdCFs       = stdCFs != null ? stdCFs.clone() : null;
        this.requestedProp = requestedProp;
    }

    public ThermodynamicResult(
            double temperature,
            double[] composition,
            double gibbsEnergy,
            double enthalpy,
            double entropy,
            double stdEnthalpy,
            double heatCapacity,
            double[] avgCFs,
            double[] stdCFs) {
        this(temperature, composition, gibbsEnergy, enthalpy, entropy, stdEnthalpy, heatCapacity, avgCFs, stdCFs, null);
    }

    /** Returns true when {@link #gibbsEnergy} holds a physically valid G value. */
    public boolean isFreeEnergyValid() { return !Double.isNaN(gibbsEnergy); }
}
