package org.ce.ui.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end JSON-RPC 2.0 stdio protocol test for {@link ExpMcsMcpServer}. */
class ExpMcsMcpServerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void handlesInitializeListAndToolCallsCleanly() throws Exception {
        String requests = String.join("\n",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"list_systems\",\"arguments\":{}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"view_hamiltonian\",\"arguments\":{\"systemId\":\"Nb-Ti-V-Zr_BCC_A2_T_CVCF\"}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"identify_clusters\",\"arguments\":{\"structure\":\"BCC_A2\",\"model\":\"T\",\"numComp\":2}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"run_cvcf_mc\",\"arguments\":{\"systemId\":\"Nb-Ti_BCC_A2_T_CVCF\",\"mode\":\"cmc\",\"L\":4,\"T\":1000,\"nEquil\":20,\"nAvg\":40}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"analyze_cluster_percolation\",\"arguments\":{\"systemId\":\"Nb-Ti-V-Zr_BCC_A2_T_CVCF\",\"speciesGroup\":[\"Nb\",\"V\"],\"L\":4,\"T\":1273,\"nEquil\":10,\"nAvg\":10}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\",\"params\":{\"name\":\"unknown_tool\",\"arguments\":{}}}"
        ) + "\n";

        ByteArrayInputStream in = new ByteArrayInputStream(requests.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new ExpMcsMcpServer().serve(in, out);

        String[] lines = out.toString(StandardCharsets.UTF_8).trim().split("\\R");
        assertEquals(8, lines.length, "Expected 8 responses (notification produces no reply)");

        JsonNode init = MAPPER.readTree(lines[0]);
        assertEquals("2024-11-05", init.get("result").get("protocolVersion").asText());
        assertEquals("expmcs", init.get("result").get("serverInfo").get("name").asText());
        assertTrue(init.get("result").get("instructions").asText().contains("list_systems"));

        JsonNode tools = MAPPER.readTree(lines[1]).get("result").get("tools");
        assertEquals(8, tools.size(), "Expected 8 exposed MCP tools");
        for (JsonNode t : tools) {
            assertTrue(t.get("annotations").get("readOnlyHint").asBoolean());
            assertFalse(t.get("inputSchema").get("additionalProperties").asBoolean());
        }
        assertTrue(tools.get(3).get("inputSchema").get("properties").get("mode").has("enum"));

        JsonNode sysResp = MAPPER.readTree(lines[2]).get("result");
        assertFalse(sysResp.get("isError").asBoolean());
        JsonNode sysPayload = MAPPER.readTree(sysResp.get("content").get(0).get("text").asText());
        assertTrue(sysPayload.get("cvcfSystems").size() >= 4);

        JsonNode viewResp = MAPPER.readTree(lines[3]).get("result");
        assertFalse(viewResp.get("isError").asBoolean());
        JsonNode viewPayload = MAPPER.readTree(viewResp.get("content").get(0).get("text").asText());
        assertTrue(viewPayload.get("hasTempTerms").asBoolean());
        assertTrue(viewPayload.get("termCount").asInt() > 40);

        JsonNode idResp = MAPPER.readTree(lines[4]).get("result");
        assertFalse(idResp.get("isError").asBoolean());
        JsonNode idPayload = MAPPER.readTree(idResp.get("content").get(0).get("text").asText());
        assertTrue(idPayload.get("cvcfSupported").asBoolean());
        assertEquals(4, idPayload.get("ncf").asInt());

        JsonNode mcResp = MAPPER.readTree(lines[5]).get("result");
        assertFalse(mcResp.get("isError").asBoolean());
        JsonNode mcPayload = MAPPER.readTree(mcResp.get("content").get(0).get("text").asText());
        assertTrue(mcPayload.get("sro").has("1NN"));
        assertTrue(mcPayload.get("multipointSroSample").size() > 0);
        assertTrue(mcPayload.get("diffractionH001").has("iNeutronH"));

        JsonNode percResp = MAPPER.readTree(lines[6]).get("result");
        assertFalse(percResp.get("isError").asBoolean());
        JsonNode percPayload = MAPPER.readTree(percResp.get("content").get(0).get("text").asText());
        assertTrue(percPayload.has("percolates"));
        assertTrue(percPayload.get("weightAvgClusterSize").asDouble() >= 1.0);

        JsonNode errResp = MAPPER.readTree(lines[7]).get("result");
        assertTrue(errResp.get("isError").asBoolean(), "Unknown tool should return isError=true");
    }
}
