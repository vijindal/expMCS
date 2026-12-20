package org.ce.model.hamiltonian;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CECEvaluatorExtrapolationTest {

    private static CECEntry entry(double a, double b) {
        CECEntry e = new CECEntry();
        CECEntry.CECTerm t = new CECEntry.CECTerm();
        t.name = "v21AB"; t.a = a; t.b = b;
        e.cecTerms = new CECEntry.CECTerm[]{t};
        return e;
    }

    @Test
    void staticHamiltonianNeverWarns() {
        assertFalse(CECEvaluator.linearExtrapolationLikely(entry(1000, 0), 5000));
    }

    @Test
    void warnsWhenBTermDominatesOrTooHot() {
        assertFalse(CECEvaluator.linearExtrapolationLikely(entry(1000, 0.1), 1000)); // |bT|=100 < |a|
        assertTrue(CECEvaluator.linearExtrapolationLikely(entry(1000, 2.0), 1000));  // |bT|=2000 > |a|
        assertTrue(CECEvaluator.linearExtrapolationLikely(entry(1.0e6, 0.1), 3500)); // above 3000 K
    }
}
