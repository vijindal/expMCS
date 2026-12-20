package org.ce.model.hamiltonian;

import org.ce.model.cluster.ClusterBasisTransform;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Unified evaluator for Cluster Expansion Coefficients (CEC).
 * Maps named Hamiltonian terms to basis correlation functions.
 */
public class CECEvaluator {

    private static final Logger LOG = Logger.getLogger(CECEvaluator.class.getName());

    /** Policy for handling non-zero temperature coefficients ({@code b}) in {@code a + b*T}. */
    public enum TempTermPolicy {
        /** Evaluate {@code a + b*T} and warn when {@code |b*T| > |a|} or {@code T > 3000 K}. */
        ALLOW_LINEAR,
        /** Reject any Hamiltonian containing {@code b != 0}. */
        STRICT_STATIC,
        /** Evaluate constant enthalpy coefficients {@code a} only (ignore {@code b}). */
        STATIC_A_ONLY
    }

    private static final double HIGH_T_WARN_K = 3000.0;

    /**
     * True when the linear form a + b·T is being pushed hard at {@code temperature}: some term has
     * |b·T| &gt; |a|, or T exceeds {@link #HIGH_T_WARN_K}. Same rule as the evaluator's own warning,
     * exposed so frontends can show it without re-deriving the thresholds.
     */
    public static boolean linearExtrapolationLikely(CECEntry cec, double temperature) {
        if (cec == null || cec.cecTerms == null || !cec.hasTemperatureDependentTerms()) return false;
        if (temperature > HIGH_T_WARN_K) return true;
        for (CECEntry.CECTerm t : cec.cecTerms)
            if (t != null && t.b != 0.0 && Math.abs(t.b * temperature) > Math.abs(t.a)) return true;
        return false;
    }

    private static TempTermPolicy defaultTempTermPolicy() {
        String prop = System.getProperty("expmcs.tempEciPolicy");
        if (prop == null || prop.isBlank()) return TempTermPolicy.ALLOW_LINEAR;
        return TempTermPolicy.valueOf(prop.trim().toUpperCase(java.util.Locale.ROOT));
    }

    public static double[] evaluate(CECEntry cec, double temperature, ClusterBasisTransform basis, String label) {
        return evaluate(cec, temperature, basis, label, null, defaultTempTermPolicy());
    }

    /**
     * Evaluates ECI at a given temperature and maps them to the basis.
     */
    public static double[] evaluate(CECEntry cec, double temperature, ClusterBasisTransform basis, String label, java.util.function.Consumer<String> sink) {
        return evaluate(cec, temperature, basis, label, sink, defaultTempTermPolicy());
    }

    /**
     * Evaluates ECI at a given temperature using the explicit {@link TempTermPolicy}.
     */
    public static double[] evaluate(CECEntry cec, double temperature, ClusterBasisTransform basis, String label,
                                    java.util.function.Consumer<String> sink, TempTermPolicy policy) {
        TempTermPolicy activePolicy = policy != null ? policy : TempTermPolicy.ALLOW_LINEAR;
        int ncf = basis.numNonPointCfs();
        double[] eci = new double[ncf];
        boolean[] mapped = new boolean[ncf];

        if (cec == null || cec.cecTerms == null || cec.cecTerms.length == 0) {
            LOG.warning(String.format("[%s] No CEC terms provided — all interactions will be zero!", label));
            return eci;
        }

        LOG.info(String.format("[%s-MAPPING] Loading CEC: elements=%s, notes=%s, ref=%s", 
                label, cec.elements, cec.notes, cec.reference));

        // 1. Build an optimized lookup map for this specific basis session
        Map<String, Integer> lookup = buildLookupMap(basis);

        // 2. Evaluate and map CEC terms into the ECI vector
        int loadCount = 0;
        int bDominatedCount = 0;
        boolean hasMappedB = false;
        java.util.List<String> unmatchedCecs = new java.util.ArrayList<>();
        
        for (CECEntry.CECTerm term : cec.cecTerms) {
            String termName = term.name;
            if (termName == null) continue;

            if (activePolicy == TempTermPolicy.STRICT_STATIC && term.b != 0.0) {
                throw new IllegalArgumentException(String.format(
                        "[%s] STRICT_STATIC rejected temperature-dependent CEC term '%s' (b=%g)",
                        label, termName, term.b));
            }

            Integer idx = resolveIndex(termName, lookup, basis.cfNames().size());

            if (idx != null && idx >= 0 && idx < ncf) {
                double val = (activePolicy == TempTermPolicy.STATIC_A_ONLY)
                        ? term.a
                        : term.a + term.b * temperature;
                if (activePolicy == TempTermPolicy.ALLOW_LINEAR && term.b != 0.0) {
                    hasMappedB = true;
                    if (Math.abs(term.b * temperature) > Math.abs(term.a)) {
                        bDominatedCount++;
                    }
                }
                eci[idx] = val;
                mapped[idx] = true;
                loadCount++;
                
                LOG.info(String.format("[%s-EXTRACT] %-8s (idx %d): file_a = %.2f -> eci[%d] = %.6f", 
                        label, termName, idx, term.a, idx, val));
            } else {
                unmatchedCecs.add(termName);
            }
        }

        if (activePolicy == TempTermPolicy.ALLOW_LINEAR && hasMappedB
                && (bDominatedCount > 0 || temperature > HIGH_T_WARN_K)) {
            String warn = String.format(
                    "[%s-WARNING] Temperature-dependent CEC (b != 0) evaluated at T=%.1f K (%d term(s) with |b*T| > |a|); "
                            + "linear extrapolation may distort high-T sampling and thermodynamic integration (van de Walle & Ceder 2002; Kaptay 2014).",
                    label, temperature, bDominatedCount);
            LOG.warning(warn);
            if (sink != null) sink.accept("  " + warn);
        }

        // 3. Quality Report
        reportMappingQuality(label, basis, mapped, unmatchedCecs, loadCount, ncf);

        // 4. User-visible ECI report
        if (sink != null) {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("  [%s Model] Evaluated ECIs at T=%.1f K:\n", label, temperature));
            for (int i = 0; i < ncf; i++) {
                if (mapped[i]) {
                    sb.append(String.format("    - %-12s: %10.6f J/mol\n", basis.cfNames().get(i), eci[i]));
                }
            }
            sink.accept(sb.toString().trim());
        }

        return eci;
    }

    /**
     * Builds a case-insensitive map containing canonical names and e/v aliases.
     *
     * <p>Public so that validation code (e.g. the JSON API's strict ECI check) can
     * resolve names through <em>exactly</em> the same rules this evaluator uses.
     * A second, divergent copy of the matching logic would let a name validate but
     * fail to map — silently zeroing that interaction.</p>
     */
    public static Map<String, Integer> buildLookupMap(ClusterBasisTransform basis) {
        return buildAliasMap(basis.cfNames().subList(0, basis.numNonPointCfs()));
    }

    /**
     * Builds the alias map from a bare list of non-point CF names, so callers that
     * have only the names (e.g. pre-flight API validation, before a basis has been
     * generated) resolve identically to a full-basis evaluation.
     *
     * <p>This is the single definition of the accepted-spelling rules; both
     * {@link #buildLookupMap} and validators route through it.</p>
     */
    public static Map<String, Integer> buildAliasMap(List<String> nonPointCfNames) {
        Map<String, Integer> map = new HashMap<>(nonPointCfNames.size() * 3);
        for (int i = 0; i < nonPointCfNames.size(); i++) {
            String name = nonPointCfNames.get(i).toLowerCase();
            map.put(name, i);

            // Normalize "v" basis functions to also accept "e" Hamiltonian terms
            if (name.startsWith("v")) {
                map.put("e" + name.substring(1), i);
            } else if (name.startsWith("e")) {
                map.put("v" + name.substring(1), i);
            }

            // Pair-type terms (v21PQ / v22PQ) also accept the published CVCF-paper
            // notation e2PQ1 / e2PQ2 (Jindal & Lele, Calphad 89 (2025) 102825, Table 17),
            // where the neighbor-shell digit trails the species letters instead of
            // leading them.
            if (name.length() > 3 && name.startsWith("v2") && (name.charAt(2) == '1' || name.charAt(2) == '2')) {
                char shell = name.charAt(2);
                String species = name.substring(3);
                map.put("e2" + species + shell, i);
            }
        }
        return map;
    }

    /**
     * Resolves a CEC term name to a basis index using the map or legacy fallbacks.
     * Returns {@code null} when the name matches nothing in the basis.
     *
     * <p>Public for the same reason as {@link #buildLookupMap} — validators must
     * resolve names identically to the evaluator.</p>
     */
    public static Integer resolveIndex(String name, Map<String, Integer> lookup, int maxTcf) {
        String key = name.toLowerCase();
        
        // 1. Map-based lookup (Handles Case-insensitive, Direct, and E/V aliases)
        Integer idx = lookup.get(key);
        if (idx != null) return idx;

        // 2. CF_i fallback (Legacy orthogonal nomenclature)
        if (key.startsWith("cf_")) {
            try {
                int col = Integer.parseInt(key.substring(3));
                if (col < maxTcf) return col;
            } catch (NumberFormatException ignored) {}
        }

        return null;
    }

    private static void reportMappingQuality(String label, ClusterBasisTransform basis, boolean[] mapped,
                                           java.util.List<String> unmatched, int loadCount, int ncf) {
        java.util.List<String> unmappedCfs = new java.util.ArrayList<>();
        List<String> cfNames = basis.cfNames();
        for (int i = 0; i < ncf; i++) {
            if (!mapped[i]) unmappedCfs.add(cfNames.get(i));
        }

        if (!unmappedCfs.isEmpty()) {
            LOG.warning(String.format("[%s-MAPPING] Unmapped CFs (missing from Hamiltonian): %s",
                    label, unmappedCfs));
        }
        if (!unmatched.isEmpty()) {
            LOG.warning(String.format("[%s-MAPPING] Unmatched CEC terms (not found in basis): %s", 
                    label, unmatched));
        }
        
        LOG.info(String.format("[%s-SUMMARY] ✓ Extracted %d ECIs (expected %d non-point CFs)", 
                label, loadCount, ncf));
    }
}
