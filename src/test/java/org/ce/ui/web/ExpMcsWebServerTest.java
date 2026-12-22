package org.ce.ui.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end HTTP/JSON smoke test for {@link ExpMcsWebServer}. */
class ExpMcsWebServerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void servesStaticUiAndRunsCvcfAndVijEndpoints() throws Exception {
        ExpMcsWebServer server = new ExpMcsWebServer(0);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient client = HttpClient.newHttpClient();
        try {
            // 1. Static UI assets
            for (String path : new String[]{"/", "/style.css", "/app.js"}) {
                var res = client.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, res.statusCode(), "GET " + path);
                assertTrue(res.body().length() > 100, "Empty asset " + path);
            }

            // 2. GET /api/systems
            var sysRes = client.send(HttpRequest.newBuilder(URI.create(base + "/api/systems")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, sysRes.statusCode());
            JsonNode sysJson = MAPPER.readTree(sysRes.body());
            assertTrue(sysJson.get("cvcfSystems").size() >= 11, "Expected every Nb-Ti-V-Zr subsystem");
            JsonNode db = sysJson.get("databases").get(0);
            assertEquals("Nb-Ti-V-Zr_BCC_A2_T_CVCF", db.get("id").asText());
            assertEquals(4, db.get("elements").size());

            // 2b. GET /api/cec: a subsystem's CECs, extracted from the database
            var cecRes = client.send(HttpRequest.newBuilder(URI.create(base + "/api/cec?elements=Nb-Zr")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, cecRes.statusCode(), cecRes.body());
            JsonNode cec = MAPPER.readTree(cecRes.body());
            assertTrue(cec.get("extracted").asBoolean());
            assertEquals("Nb-Ti-V-Zr_BCC_A2_T_CVCF[Nb-Zr]", cec.get("source").asText());
            assertEquals(4, cec.get("terms").size());
            assertTrue(cec.get("hasTempTerms").asBoolean());
            var badOrder = client.send(HttpRequest.newBuilder(URI.create(base + "/api/cec?elements=Zr-Nb")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertNotEquals(200, badOrder.statusCode(), "Out-of-order elements must be rejected");

            // 3. POST /api/run/cvcf (Nb-Ti binary named by elements, fast L=4)
            String cvcfBody = MAPPER.writeValueAsString(Map.of(
                    "elements", "Nb-Ti",
                    "mode", "cmc",
                    "L", 4, "T", 1000.0, "nEquil", 20, "nAvg", 40, "seed", 42));
            var runRes = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/run/cvcf"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(cvcfBody)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, runRes.statusCode(), runRes.body());
            JsonNode runJson = MAPPER.readTree(runRes.body());
            assertTrue(runJson.get("supercell").get("atoms").size() == 128);
            assertTrue(runJson.get("sro").has("1NN"));
            assertTrue(runJson.get("multipointSro").size() > 0);
            assertTrue(runJson.get("diffraction").has("h0lNeutron"));
            assertTrue(runJson.get("xyz").asText().startsWith("128\n"));

            // 4. POST /api/run/vij (Woodgate 2025 AlTiVNb if present locally)
            Path vijPath = Path.of(
                    "C:\\Users\\admin\\OneDrive - IIT BHU\\proj\\Refrences\\woodgate2025\\b2_rsas\\05_wang-landau\\AlTiVNb\\AlTiVNb_V_ijs.txt");
            if (Files.exists(vijPath)) {
                String vijBody = MAPPER.writeValueAsString(Map.of(
                        "vijText", Files.readString(vijPath),
                        "elements", new String[]{"Al", "Ti", "V", "Nb"},
                        "numComp", 4, "nShells", 6,
                        "L", 6, "T", 800.0, "nEquil", 600, "nAvg", 200, "seed", 2025));
                var vijRes = client.send(
                        HttpRequest.newBuilder(URI.create(base + "/api/run/vij"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(vijBody)).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, vijRes.statusCode(), vijRes.body());
                JsonNode vj = MAPPER.readTree(vijRes.body());
                double iNeutH = vj.get("diffraction").get("iNeutH").asDouble();
                double iNeutOff = vj.get("diffraction").get("iNeutOff").asDouble();
                assertTrue(iNeutH > 50.0 * iNeutOff, "Expected strong B2 neutron H=(0,0,1) peak");
                System.out.printf("[WebServer Smoke] /api/run/vij AlTiVNb 800K: E=%.1f J/mol, I_n(H)=%.1f vs %.2f%n",
                        vj.get("kpi").get("enthalpy").asDouble(), iNeutH, iNeutOff);
            }
        } finally {
            server.stop();
        }
    }
}
