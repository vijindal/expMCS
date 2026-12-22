package org.ce.calculation.workflow.thermo;

import org.ce.model.PhysicsConstants;
import org.ce.model.ThermodynamicResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Thermodynamic Integration (TI) for canonical Monte Carlo temperature scans.
 *
 * <p>Integrates {@code d(G/T)/d(1/T) = H} via the trapezoidal rule from the
 * highest-temperature point {@code T_max}, anchored to the ideal random-solution
 * mixing entropy {@code S_id = -R * sum(x_i * ln(x_i))}.</p>
 */
public final class ThermodynamicIntegrator {

    private ThermodynamicIntegrator() {}

    /** Ideal configurational mixing entropy {@code -R * sum(x_i * ln(x_i))} in J/(mol·K). */
    public static double idealMixingEntropy(double[] x, double R) {
        double s = 0.0;
        for (double xi : x) {
            if (xi > 0.0) s -= xi * Math.log(xi);
        }
        return R * s;
    }

    /**
     * Integrates {@code G(T)} and {@code S(T)} across a constant-composition temperature scan.
     * Input order is preserved in the returned list.
     */
    public static List<ThermodynamicResult> integrateTemperatureScan(List<ThermodynamicResult> points) {
        return integrateTemperatureScan(points, PhysicsConstants.R_GAS);
    }

    /**
     * Integrates {@code G(T)} and {@code S(T)} across a constant-composition temperature scan
     * using gas constant {@code R}.
     */
    public static List<ThermodynamicResult> integrateTemperatureScan(List<ThermodynamicResult> points, double R) {
        if (points == null || points.isEmpty()) return List.of();

        // Sort indices by descending temperature (integrate from T_max down to T_min)
        List<Integer> order = new ArrayList<>(points.size());
        for (int i = 0; i < points.size(); i++) order.add(i);
        order.sort(Comparator.comparingDouble((Integer idx) -> points.get(idx).temperature).reversed());

        ThermodynamicResult[] out = new ThermodynamicResult[points.size()];

        int firstIdx = order.get(0);
        ThermodynamicResult p0 = points.get(firstIdx);
        double tPrev = p0.temperature;
        double hPrev = p0.enthalpy;
        double sId = idealMixingEntropy(p0.composition, R);
        double gOverT = (hPrev / tPrev) - sId;
        out[firstIdx] = withGS(p0, tPrev * gOverT, sId);

        for (int k = 1; k < order.size(); k++) {
            int idx = order.get(k);
            ThermodynamicResult pk = points.get(idx);
            double tk = pk.temperature;
            double hk = pk.enthalpy;
            if (tk > 0.0 && tPrev > 0.0 && Double.isFinite(hk) && Double.isFinite(hPrev)) {
                gOverT += 0.5 * (hPrev + hk) * ((1.0 / tk) - (1.0 / tPrev));
                double gk = tk * gOverT;
                double sk = (hk - gk) / tk;
                out[idx] = withGS(pk, gk, sk);
            } else {
                out[idx] = pk;
            }
            tPrev = tk;
            hPrev = hk;
        }
        return List.of(out);
    }

    private static ThermodynamicResult withGS(ThermodynamicResult r, double g, double s) {
        ThermodynamicResult copy = new ThermodynamicResult(
                r.temperature, r.composition, g, r.enthalpy, s,
                r.stdEnthalpy, r.heatCapacity, r.avgCFs, r.stdCFs, r.requestedProp);
        if (r.sro != null) copy.withSro(r.sro);
        if (r.tetrahedronSro != null) copy.withTetrahedronSro(r.tetrahedronSro);
        if (r.b2Lro != null) copy.withB2Lro(r.b2Lro);
        if (r.clusterDistributions != null) copy.withClusterDistributions(r.clusterDistributions);
        if (r.finalConfig != null) copy.withFinalConfig(r.finalConfig);
        return copy;
    }
}
