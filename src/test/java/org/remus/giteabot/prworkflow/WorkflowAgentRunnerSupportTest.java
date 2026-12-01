package org.remus.giteabot.prworkflow;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.loop.ToolingMode;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.ToolDescriptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowAgentRunnerSupportTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    @Test
    void resolveMode_isNativeOnlyWithANativeClientAndAtLeastOneTool() {
        AiClient nativeClient = mock(AiClient.class);
        when(nativeClient.supportsNativeTools()).thenReturn(true);
        AiClient legacyClient = mock(AiClient.class);
        List<ToolDescriptor> tools = List.of(new ToolDescriptor("t", "d", json("{}")));

        assertThat(WorkflowAgentRunnerSupport.resolveMode(nativeClient, tools)).isEqualTo(ToolingMode.NATIVE);
        assertThat(WorkflowAgentRunnerSupport.resolveMode(nativeClient, List.of())).isEqualTo(ToolingMode.LEGACY);
        assertThat(WorkflowAgentRunnerSupport.resolveMode(legacyClient, tools)).isEqualTo(ToolingMode.LEGACY);
        assertThat(WorkflowAgentRunnerSupport.resolveMode(null, tools)).isEqualTo(ToolingMode.LEGACY);
    }

    @Test
    void buildArgOrderIndex_putsRequiredPropertiesFirstThenTheRestInSchemaOrder() {
        List<ToolDescriptor> tools = List.of(
                new ToolDescriptor("write", "d", json("""
                        {"type":"object",
                         "properties":{"mode":{},"path":{},"content":{}},
                         "required":["path","content","unknown","path"]}""")),
                new ToolDescriptor("noProps", "d", json("{\"type\":\"object\"}")),
                new ToolDescriptor("noSchema", "d", null));

        Map<String, List<String>> index = WorkflowAgentRunnerSupport.buildArgOrderIndex(tools);

        assertThat(index).containsOnlyKeys("write", "noProps");
        assertThat(index.get("write")).containsExactly("path", "content", "mode");
        assertThat(index.get("noProps")).isEmpty();
    }

    @Test
    void extractArgs_convertsScalarsAndArraysAndKeepsObjectsAsJson() {
        Map<String, Object> args = WorkflowAgentRunnerSupport.extractArgs(json("""
                {"s":"x","i":3,"d":1.5,"b":true,"n":null,"a":["p",2],"o":{"k":"v"}}"""));

        assertThat(args)
                .containsEntry("s", "x")
                .containsEntry("i", 3L)
                .containsEntry("d", 1.5)
                .containsEntry("b", true)
                .containsEntry("n", null)
                .containsEntry("a", List.of("p", 2L))
                .containsEntry("o", "{\"k\":\"v\"}");
    }

    @Test
    void jsonToJava_convertsNestedArraysAndKeepsNestedObjectsAsJson() {
        assertThat(WorkflowAgentRunnerSupport.jsonToJava(json("[[1,\"a\"],{\"k\":[true]},null]")))
                .isEqualTo(Arrays.asList(List.of(1L, "a"), "{\"k\":[true]}", null));
    }

    @Test
    void extractArgs_returnsAnEmptyMapForAMissingOrNonObjectRoot() {
        assertThat(WorkflowAgentRunnerSupport.extractArgs(null)).isEmpty();
        assertThat(WorkflowAgentRunnerSupport.extractArgs(json("null"))).isEmpty();
        assertThat(WorkflowAgentRunnerSupport.extractArgs(json("[1,2]"))).isEmpty();
    }
}
