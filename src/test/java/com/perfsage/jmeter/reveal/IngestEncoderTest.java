package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IngestEncoderTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void writesEveryProtocolFieldWithTheRightTypes() throws Exception {
        IngestRecord r = new IngestRecord(1_797_948_000_000L, 182, "GET /cart", false, "500",
                "Assertion failed: \"ok\" not found\n", 2048, 312, 25, "Thread Group 1-3", "inj-1", 120, 15);
        StringBuilder sb = new StringBuilder();
        IngestEncoder.append(sb, r);
        String line = sb.toString();
        assertTrue(line.endsWith("\n"));
        assertEquals(1, line.chars().filter(c -> c == '\n').count(), "one record per line");
        JsonNode n = JSON.readTree(line);
        assertEquals(1_797_948_000_000L, n.get("t").asLong());
        assertTrue(n.get("t").isIntegralNumber());
        assertEquals(182, n.get("e").asLong());
        assertEquals("GET /cart", n.get("l").asText());
        assertTrue(n.get("s").isBoolean());
        assertFalse(n.get("s").asBoolean());
        assertEquals("500", n.get("c").asText());
        assertEquals("Assertion failed: \"ok\" not found\n", n.get("m").asText());
        assertEquals(2048, n.get("b").asLong());
        assertEquals(312, n.get("sb").asLong());
        assertEquals(25, n.get("u").asInt());
        assertEquals("Thread Group 1-3", n.get("tid").asText());
        assertEquals("inj-1", n.get("g").asText());
        assertEquals(120, n.get("lat").asLong());
        assertEquals(15, n.get("con").asLong());
    }

    @Test
    void successOmitsMessageAndEmptyOptionalStrings() throws Exception {
        IngestRecord r = new IngestRecord(1L, 5, "x", true, "", "ignored on success", 0, 0, 1, "", "g", 0, 0);
        StringBuilder sb = new StringBuilder();
        IngestEncoder.append(sb, r);
        JsonNode n = JSON.readTree(sb.toString());
        assertFalse(n.has("m"));
        assertFalse(n.has("c"));
        assertFalse(n.has("tid"));
        assertTrue(n.get("s").asBoolean());
    }

    @Test
    void escapesControlCharactersAndKeepsUnicode() throws Exception {
        IngestRecord r = new IngestRecord(1L, 5, "naïve \u0001 \\ \t label ✓", true, null, null, 0, 0, 0, null, "g", 0, 0);
        StringBuilder sb = new StringBuilder();
        IngestEncoder.append(sb, r);
        assertEquals("naïve \u0001 \\ \t label ✓", JSON.readTree(sb.toString()).get("l").asText());
    }

    @Test
    void emptyLabelsAndNegativeTimesAreMadeValid() throws Exception {
        IngestRecord r = new IngestRecord(1L, -4, "", true, null, null, -1, -1, -1, null, "g", -2, -3);
        StringBuilder sb = new StringBuilder();
        IngestEncoder.append(sb, r);
        JsonNode n = JSON.readTree(sb.toString());
        assertEquals(IngestEncoder.EMPTY_LABEL, n.get("l").asText());
        assertEquals(0, n.get("e").asLong());
        assertFalse(n.has("b"));
        assertFalse(n.has("lat"));
        assertFalse(n.has("u"));
    }
}
