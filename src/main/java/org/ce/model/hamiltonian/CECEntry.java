package org.ce.model.hamiltonian;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Represents a Cluster Expansion Coefficient (CEC) database entry.
 *
 * This corresponds directly to the contents of a cec.json file.
 */
public class CECEntry {

    /**
     * Elements string (example: "Nb-Ti").
     */
    public String elements;

    /**
     * Structure + phase identifier (example: "BCC_A2").
     */
    public String structurePhase;

    /**
     * Model identifier (example: "T").
     */
    public String model;

    /**
     * Array of cluster expansion terms.
     */
    public CECTerm[] cecTerms;

    /**
     * Units of the coefficients.
     */
    public String cecUnits;

    /**
     * Reference for the parameterization.
     */
    public String reference;

    /**
     * Additional notes.
     */
    public String notes;

    /**
     * Number of correlation functions (ncf).
     */
    public int ncf;

    /**
     * {@code true} marks this stored Hamiltonian as a CEC database: any subsystem
     * of its elements is served from it by extraction (see {@link CecDatabase}),
     * so no separate file is kept per subsystem. Absent (null) on ordinary entries.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Boolean database;

    /**
     * Returns {@code true} if any term has a non-zero temperature coefficient ({@code b != 0}).
     */
    public boolean hasTemperatureDependentTerms() {
        if (cecTerms == null) return false;
        for (CECTerm t : cecTerms) {
            if (t != null && t.b != 0.0) return true;
        }
        return false;
    }

    /**
     * Represents one Cluster Expansion coefficient term in the CEC database.
     *
     * Energy coefficient is temperature dependent:
     *
     *      J(T) = a + bT
     *
     * where
     *      a = constant coefficient
     *      b = temperature coefficient
     *
     * <p>Optional metadata fields (numSites, multiplicity, description) are
     * populated during scaffolding to help users identify which CF represents
     * which cluster type, and can be edited by users for documentation.</p>
     */
    public static class CECTerm {

        /**
         * Human-readable name of the correlation function
         * (e.g. "CF_0", "CF_1").
         */
        public String name;

        /**
         * Optional user-editable description identifying the cluster type
         * (e.g. "Point cluster (1 site, multiplicity 1)").
         */
        public String description;

        /**
         * Optional number of sites in this correlation function's cluster.
         * Populated during scaffolding to help users identify CF types.
         */
        public Integer numSites;

        /**
         * Optional multiplicity of this correlation function.
         * Populated during scaffolding to help users identify CF types.
         */
        public Double multiplicity;

        /**
         * Constant coefficient.
         */
        public double a;

        /**
         * Temperature coefficient.
         */
        public double b;

        /**
         * Validates that {@link #a} and {@link #b} are finite numbers.
         *
         * @throws IllegalStateException if either value is NaN or infinite
         */
        public void validate() {
            if (!Double.isFinite(a)) throw new IllegalStateException(
                    "CECTerm '" + name + "': a=" + a + " is not finite");
            if (!Double.isFinite(b)) throw new IllegalStateException(
                    "CECTerm '" + name + "': b=" + b + " is not finite");
        }
    }
}
