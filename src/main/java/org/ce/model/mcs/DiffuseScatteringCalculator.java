package org.ce.model.mcs;

import org.ce.model.cluster.ClusterPrimitives.Vector3D;

import java.util.List;

/**
 * Reciprocal-space chemical short-range order / diffuse-scattering calculator.
 *
 * <p>Computes the partial concentration-wave structure factor
 * {@code S_αβ(q) = (1/N) Re[c_hat_α(q) c_hat_β*(q)]} with
 * {@code c_hat_α(q) = Σ_i (δ_{σ_i,α} - x_α) exp(-i 2π q·r_i)},
 * weighted X-ray/neutron/electron diffuse intensity
 * {@code I_SRO(q) = Σ_{α,β} f_α f_β S_αβ(q)}, 2-D reciprocal-space plane slices,
 * and the isotropic Warren-Cowley powder Debye curve.</p>
 *
 * <p>Wavevector {@code q = (h, k, l)} is given in reciprocal lattice units ({@code 2π / a_0})
 * matching {@link MCSGeometry#positions} (fractional conventional-cell coordinates).</p>
 */
public final class DiffuseScatteringCalculator {

    private DiffuseScatteringCalculator() {}

    /**
     * Computes the symmetric real part of the {@code K×K} partial chemical structure
     * factor matrix {@code S_αβ(q)} at reciprocal lattice vector {@code (h, k, l)}.
     */
    public static double[][] partialStructureFactor(
            List<Vector3D> positions, LatticeConfig config, double h, double k, double l) {
        int N = config.getN();
        int K = config.getNumComp();
        int[] occ = config.getRawOcc();
        double[] x = config.composition();

        double[] re = new double[K];
        double[] im = new double[K];
        double sumCos = 0.0;
        double sumSin = 0.0;
        double twoPi = 2.0 * Math.PI;

        for (int i = 0; i < N; i++) {
            Vector3D p = positions.get(i);
            double phase = twoPi * (h * p.getX() + k * p.getY() + l * p.getZ());
            double c = Math.cos(phase);
            double s = -Math.sin(phase);
            int sp = occ[i];
            re[sp] += c;
            im[sp] += s;
            sumCos += c;
            sumSin += s;
        }
        for (int a = 0; a < K; a++) {
            re[a] -= x[a] * sumCos;
            im[a] -= x[a] * sumSin;
        }

        double invN = 1.0 / N;
        double[][] S = new double[K][K];
        for (int a = 0; a < K; a++) {
            for (int b = a; b < K; b++) {
                double val = (re[a] * re[b] + im[a] * im[b]) * invN;
                S[a][b] = val;
                S[b][a] = val;
            }
        }
        return S;
    }

    /**
     * Computes weighted chemical diffuse-scattering intensity
     * {@code I(q) = Σ_{α,β} f_α f_β S_αβ(q)} at {@code (h, k, l)}.
     */
    public static double diffuseIntensity(
            List<Vector3D> positions, LatticeConfig config,
            double h, double k, double l, double[] scatteringFactors) {
        int N = config.getN();
        int K = config.getNumComp();
        int[] occ = config.getRawOcc();
        double[] x = config.composition();
        double fBar = 0.0;
        for (int a = 0; a < K; a++) fBar += x[a] * scatteringFactors[a];

        double re = 0.0;
        double im = 0.0;
        double twoPi = 2.0 * Math.PI;
        for (int i = 0; i < N; i++) {
            Vector3D p = positions.get(i);
            double df = scatteringFactors[occ[i]] - fBar;
            double phase = twoPi * (h * p.getX() + k * p.getY() + l * p.getZ());
            re += df * Math.cos(phase);
            im -= df * Math.sin(phase);
        }
        return (re * re + im * im) / N;
    }

    /**
     * Evaluates a 2-D reciprocal-space slice {@code I(origin + u*vecU + v*vecV)}
     * for {@code u ∈ [-1, 1]} ({@code nU} points) and {@code v ∈ [-1, 1]} ({@code nV} points).
     */
    public static double[][] slice2D(
            List<Vector3D> positions, LatticeConfig config, double[] scatteringFactors,
            double[] origin, double[] vecU, double[] vecV, int nU, int nV) {
        double[][] grid = new double[nU][nV];
        for (int iu = 0; iu < nU; iu++) {
            double u = (nU == 1) ? 0.0 : -1.0 + 2.0 * iu / (nU - 1);
            for (int iv = 0; iv < nV; iv++) {
                double v = (nV == 1) ? 0.0 : -1.0 + 2.0 * iv / (nV - 1);
                double h = origin[0] + u * vecU[0] + v * vecV[0];
                double k = origin[1] + u * vecU[1] + v * vecV[1];
                double l = origin[2] + u * vecU[2] + v * vecV[2];
                grid[iu][iv] = diffuseIntensity(positions, config, h, k, l, scatteringFactors);
            }
        }
        return grid;
    }

    /**
     * Isotropic powder-averaged Warren-Cowley diffuse-scattering intensity (Debye form):
     * {@code I(q) = Σ_{i<j} x_i x_j (f_i - f_j)^2 [1 + Σ_n z_n α_{ij}^{(n)} sin(q r_n) / (q r_n)]}.
     * At {@code α = 0}, returns the exact Laue monotonic scattering background.
     */
    public static double[] powderIntensity(
            double[] qValues, double[] x, double[] f,
            double[] shellRadii, int[] shellCoords, double[][][] alphaByShell) {
        int K = x.length;
        int nShells = shellRadii.length;
        double[] out = new double[qValues.length];
        for (int qi = 0; qi < qValues.length; qi++) {
            double q = qValues[qi];
            double total = 0.0;
            for (int i = 0; i < K; i++) {
                for (int j = i + 1; j < K; j++) {
                    double df = f[i] - f[j];
                    double laue = x[i] * x[j] * df * df;
                    double mod = 1.0;
                    for (int n = 0; n < nShells; n++) {
                        double qr = q * shellRadii[n];
                        double sinc = (Math.abs(qr) < 1e-12) ? 1.0 : Math.sin(qr) / qr;
                        mod += shellCoords[n] * alphaByShell[n][i][j] * sinc;
                    }
                    total += laue * mod;
                }
            }
            out[qi] = total;
        }
        return out;
    }
}
