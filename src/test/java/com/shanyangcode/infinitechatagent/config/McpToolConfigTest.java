package com.shanyangcode.infinitechatagent.config;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.mcp.client.McpClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class McpToolConfigTest {

    @Test
    void discoveryFailureMustNotSilentlyRemoveSearchTools() {
        var client = mock(McpClient.class);
        var failure = new IllegalStateException("MCP discovery unavailable");
        when(client.listTools()).thenThrow(failure);
        var provider = new McpToolConfig().mcpToolProvider(client);

        assertThatThrownBy(() -> provider.provideTools(null))
                .hasMessage("Failed to retrieve tools from MCP server")
                .hasCause(failure);
    }

    @Test
    void discoveredToolsUseTheNormalizingExecutor() {
        var client = mock(McpClient.class);
        var specification = ToolSpecification.builder().name("webSearchPro").build();
        var request = ToolExecutionRequest.builder().name("webSearchPro").arguments("{}").build();
        when(client.listTools()).thenReturn(List.of(specification));
        when(client.executeTool(request)).thenReturn("\"[]\"");

        var tools = new McpToolConfig().mcpToolProvider(client).provideTools(null).tools();

        assertThat(tools).containsOnlyKeys(specification);
        assertThat(tools.get(specification).execute(request, 7L)).contains("\"status\":\"empty\"");
        verify(client).executeTool(request);
    }
}
