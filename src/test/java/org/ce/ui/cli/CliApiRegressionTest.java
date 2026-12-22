package org.ce.ui.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.ce.ExpMcsContext;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for CLI and JSON API engine validation and model-identifier handling.
 */
class CliApiRegressionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode runApi(String jsonRequest, int expectedExit) throws Exception {
        ExpMcsContext ctx = new ExpMcsContext();
        PrintStream origOut = System.out;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
        int exit;
        try {
            System.setOut(capture);
            exit = ApiCommand.run(ctx, new ByteArrayInputStream(jsonRequest.getBytes(StandardCharsets.UTF_8)));
        } finally {
            System.setOut(origOut);
        }
        assertEquals(expectedExit, exit, "Unexpected exit code for request: " + jsonRequest);
        return MAPPER.readTree(outBuf.toString(StandardCharsets.UTF_8));
    }

    @Test
    void describeMcsSucceeds() throws Exception {
        JsonNode resp = runApi(
                "{\"describe\":{\"elements\":\"Nb-Ti\",\"structure\":\"BCC_A2\",\"model\":\"T\",\"engine\":\"MCS\"}}",
                0);
        assertTrue(resp.get("ok").asBoolean());
        assertEquals("MCS", resp.get("system").get("engine").asText());
        assertTrue(resp.get("supported").asBoolean());
        assertEquals(4, resp.get("ncf").asInt());
        assertEquals("v4AB", resp.get("expectedEciNames").get(0).asText());
        assertTrue(resp.get("calculations").toString().contains("ENTHALPY"));
    }

    @Test
    void describeWithoutEngineDefaultsToMcs() throws Exception {
        JsonNode resp = runApi(
                "{\"describe\":{\"elements\":\"Nb-Ti\",\"structure\":\"BCC_A2\",\"model\":\"T\"}}",
                0);
        assertTrue(resp.get("ok").asBoolean());
        assertEquals("MCS", resp.get("system").get("engine").asText());
        assertTrue(resp.get("supported").asBoolean());
    }

    @Test
    void describeCvmReturnsAccurateUnsupportedMessage() throws Exception {
        JsonNode resp = runApi(
                "{\"describe\":{\"elements\":\"Nb-Ti\",\"structure\":\"BCC_A2\",\"model\":\"T\",\"engine\":\"CVM\"}}",
                1);
        assertFalse(resp.get("ok").asBoolean());
        assertEquals("INVALID_SYSTEM", resp.get("error").asText());
        String msg = resp.get("message").asText();
        assertTrue(msg.contains("'MCS'"), "Error message should specify MCS: " + msg);
        assertFalse(msg.contains("must be 'CVM' or 'MCS'"),
                "Error message must not claim CVM is accepted: " + msg);
    }

    @Test
    void calcMinWithBareModelSucceedsAndUsesStoredCvcfHamiltonian() {
        PrintStream origOut = System.out;
        PrintStream origErr = System.err;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(outBuf, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(errBuf, true, StandardCharsets.UTF_8));
            Main.main(new String[]{
                    "calc_min", "Nb-Ti", "BCC_A2", "T", "1000", "Ti=0.5", "L=4", "nEquil=20", "nAvg=40"
            });
        } finally {
            System.setOut(origOut);
            System.setErr(origErr);
        }
        String stdout = outBuf.toString(StandardCharsets.UTF_8);
        String stderr = errBuf.toString(StandardCharsets.UTF_8);
        assertEquals("", stderr, "Expected no stderr output, got: " + stderr);
        assertTrue(stdout.contains("Nb-Ti / BCC_A2 / T [MCS]"), "Unexpected stdout: " + stdout);
    }

    @Test
    void calcMinRejectsCvcfSuffixWithConsistentMessage() {
        PrintStream origOut = System.out;
        PrintStream origErr = System.err;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(outBuf, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(errBuf, true, StandardCharsets.UTF_8));
            Main.main(new String[]{
                    "calc_min", "Nb-Ti", "BCC_A2", "T_CVCF", "1000", "Ti=0.5"
            });
        } finally {
            System.setOut(origOut);
            System.setErr(origErr);
        }
        String stderr = errBuf.toString(StandardCharsets.UTF_8);
        assertTrue(stderr.contains("bare model name"), "Expected bare model name guidance, got: " + stderr);
    }

    @Test
    void viewShowsCecsExtractedFromDatabase() {
        PrintStream origOut = System.out;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(outBuf, true, StandardCharsets.UTF_8));
            Main.main(new String[]{"view", "Nb-Ti", "BCC_A2", "T_CVCF"});
        } finally {
            System.setOut(origOut);
        }
        String stdout = outBuf.toString(StandardCharsets.UTF_8);
        assertTrue(stdout.contains("HAMILTONIAN: Nb-Ti_BCC_A2_T_CVCF"));
        // Nb-Ti has no file of its own: its CECs are extracted from the Nb-Ti-V-Zr database.
        assertTrue(stdout.contains("Extracted from CEC database: Nb-Ti-V-Zr_BCC_A2_T_CVCF"), stdout);
        assertTrue(stdout.contains("v22AB") && stdout.contains("3120.000000"), stdout);
        assertTrue(stdout.contains("v21AB") && stdout.contains("6240.000000"), stdout);
    }

    @Test
    void cliHelpUsesBareModelForCalcMin() {
        PrintStream origOut = System.out;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(outBuf, true, StandardCharsets.UTF_8));
            Main.main(new String[]{"--help"});
            Main.main(new String[]{"calc_min", "--help"});
        } finally {
            System.setOut(origOut);
        }
        String stdout = outBuf.toString(StandardCharsets.UTF_8);
        assertTrue(stdout.contains("calc_min Nb-Ti BCC_A2 T 1000 Ti=0.5"));
        assertFalse(stdout.contains("calc_min Nb-Ti BCC_A2 T_CVCF"));
        assertFalse(stdout.contains("calc_min Nb-Ti-V-Zr BCC_A2 T_CVCF"));
    }
}
