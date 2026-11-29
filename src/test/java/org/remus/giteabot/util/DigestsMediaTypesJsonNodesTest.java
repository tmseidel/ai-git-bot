package org.remus.giteabot.util;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class DigestsMediaTypesJsonNodesTest {

    private static final String SHA256_OF_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test
    void digests_hexEncodeTheSha256OfTextAndBytes() {
        assertThat(Digests.sha256Hex("abc")).isEqualTo(SHA256_OF_ABC);
        assertThat(Digests.sha256Hex("abc".getBytes(StandardCharsets.UTF_8))).isEqualTo(SHA256_OF_ABC);
        assertThat(Digests.newSha256().getAlgorithm()).isEqualTo("SHA-256");
    }

    @Test
    void mediaTypes_fallBackToOctetStream() {
        assertThat(MediaTypes.parseOrOctetStream("image/png")).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(MediaTypes.parseOrOctetStream("text/plain; charset=utf-8").getSubtype()).isEqualTo("plain");
        assertThat(MediaTypes.parseOrOctetStream(null)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
        assertThat(MediaTypes.parseOrOctetStream(" ")).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
        assertThat(MediaTypes.parseOrOctetStream("not a type")).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
    }

    @Test
    void jsonNodes_readFieldsWithoutThrowing() {
        JsonNode node = new ObjectMapper().readTree("""
                {"s":" hi ","n":5,"b":true,"z":null,"blank":"  ","o":{"x":1},"d":3.5}""");

        assertThat(JsonNodes.textOrNull(node, "s")).isEqualTo(" hi ");
        assertThat(JsonNodes.textOrNull(node, "n")).isEqualTo("5");
        assertThat(JsonNodes.textOrNull(node, "b")).isEqualTo("true");
        assertThat(JsonNodes.textOrNull(node, "o")).isEmpty();
        assertThat(JsonNodes.textOrNull(node, "z")).isNull();
        assertThat(JsonNodes.textOrNull(node, "missing")).isNull();
        assertThat(JsonNodes.textOrNull(null, "s")).isNull();

        assertThat(JsonNodes.strippedTextOrNull(node, "s")).isEqualTo("hi");
        assertThat(JsonNodes.strippedTextOrNull(node, "blank")).isNull();
        assertThat(JsonNodes.strippedTextOrNull(node, "o")).isNull();

        assertThat(JsonNodes.intOr(node, "n", -1)).isEqualTo(5);
        assertThat(JsonNodes.intOr(node, "s", -1)).isEqualTo(-1);
        assertThat(JsonNodes.intOr(node, "z", -1)).isEqualTo(-1);
        assertThat(JsonNodes.intOr(null, "n", -1)).isEqualTo(-1);
    }
}
