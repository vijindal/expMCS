package org.ce.calculation.workflow.thermo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Statistics on synthetic series with a known answer. */
class MCSStatisticsProcessorTest {

    private static final double R = 8.314462618;

    /** AR(1) series with stationary std {@code sd}, autocorrelation {@code phi}. */
    private static double[] ar1(int n, double mean, double sd, double phi, long seed) {
        Random rng = new Random(seed);
        double[] x = new double[n];
        double innov = sd * Math.sqrt(1 - phi * phi);
        double v = 0;
        for (int i = 0; i < n; i++) {
            v = phi * v + innov * rng.nextGaussian();
            x[i] = mean + v;
        }
        return x;
    }

    @Test
    void cvUsesRawSampleVarianceNotBlockMeanVariance() {
        int N = 100;
        double T = 300, sd = 50;
        double[] h = ar1(6000, 1.0e5, sd, 0.9, 11L);
        var p = new MCSStatisticsProcessor(N, R, T, h, h, null);
        p.computeStatistics();

        double expected = sd * sd / (N * R * T * T);     // fluctuation-dissipation
        assertEquals(expected, p.getCvJackknife(), 0.3 * expected,
                "Cv must come from the raw variance of H (block means would be ~10x too small)");
        assertTrue(p.getCvStdErr() > 0 && p.getCvStdErr() < expected,
                "jackknife error should be positive and smaller than the value");
    }

    @Test
    void sigmaOfMeanReflectsAutocorrelation() {
        int N = 100;
        double sd = 50, phi = 0.9;
        int n = 6000;
        double[] h = ar1(n, 0, sd, phi, 5L);
        var p = new MCSStatisticsProcessor(N, R, 300, h, h, null);
        p.computeStatistics();
        // true SEM of the mean of an AR(1): sd * sqrt((1+phi)/(1-phi)) / sqrt(n); stored per site
        double expected = sd * Math.sqrt((1 + phi) / (1 - phi) / n) / N;
        assertEquals(expected, p.getStdHmixPerSite(), 0.5 * expected);
    }
}
