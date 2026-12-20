package org.ce.ui.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class ConvergenceChecksTest {

    private static double[] ar1(int n, double sd, double phi, long seed, double driftPerStep) {
        Random rng = new Random(seed);
        double[] x = new double[n];
        double v = 0, innov = sd * Math.sqrt(1 - phi * phi);
        for (int i = 0; i < n; i++) {
            v = phi * v + innov * rng.nextGaussian();
            x[i] = v + driftPerStep * i;
        }
        return x;
    }

    @Test
    void stationarySeriesIsNotFlaggedAsDrifting() {
        int flagged = 0;
        for (long seed = 1; seed <= 40; seed++)
            if (ExpMcsWebServer.driftZ(ar1(600, 10, 0.8, seed, 0), 4.5) > ExpMcsWebServer.DRIFT_Z_LIMIT) flagged++;
        assertTrue(flagged <= 1, "false-positive rate too high: " + flagged + "/40");
    }

    @Test
    void relaxingSeriesIsFlagged() {
        // total drift of 3 standard deviations over the window
        double[] x = ar1(600, 10, 0.8, 7, 30.0 / 600);
        assertTrue(ExpMcsWebServer.driftZ(x, 4.5) > ExpMcsWebServer.DRIFT_Z_LIMIT);
    }

    @Test
    void degenerateInputsGiveZero() {
        assertEquals(0.0, ExpMcsWebServer.driftZ(new double[3], 1.0));
        assertEquals(0.0, ExpMcsWebServer.driftZ(new double[100], 1.0)); // constant series
    }

    @Test
    void seedMustBeWholeAndNonNegative() throws Exception {
        var m = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(42L, ExpMcsWebServer.readSeed(m.readTree("{}"), 42L));
        assertEquals(7L, ExpMcsWebServer.readSeed(m.readTree("{\"seed\":7}"), 42L));
        assertEquals(0L, ExpMcsWebServer.readSeed(m.readTree("{\"seed\":0}"), 42L));
        for (String bad : new String[]{"{\"seed\":4.5}", "{\"seed\":-3}", "{\"seed\":\"abc\"}"})
            assertThrows(IllegalArgumentException.class, () -> ExpMcsWebServer.readSeed(m.readTree(bad), 42L), bad);
    }

    @Test
    void duplicateTemperaturesAreRejected() {
        var e = assertThrows(IllegalArgumentException.class,
                () -> ExpMcsWebServer.validateTemperatures(new double[]{800, 1000, 800}));
        assertTrue(e.getMessage().contains("distinct"));
        ExpMcsWebServer.validateTemperatures(new double[]{800, 1000, 1200}); // no throw
    }
}
