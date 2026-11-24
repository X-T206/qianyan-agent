package com.shanyangcode.infinitechatagent.config;

import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.client.transport.http.HttpMcpTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import lombok.extern.slf4j.Slf4j;
import com.shanyangcode.infinitechatagent.tools.McpSearchToolExecutor;

import java.time.Duration;

@Slf4j
@Configuration
public class McpToolConfig {

    @Value("${bigmodel.api-key}")
    private String apiKey;

    @Bean(destroyMethod = "close")
    public McpClient searchMcpClient() throws Exception {

        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("bigmodel.api-key 不能为空");
        }

        McpTransport searchTransport = new HttpMcpTransport.Builder()
                .sseUrl("https://open.bigmodel.cn/api/mcp/web_search/sse?Authorization=" + apiKey.trim())
                .timeout(Duration.ofMinutes(5))
                .build();

        McpClient searchClient = new DefaultMcpClient.Builder()
                .key("BigModelSearchMcpClient")
                .transport(searchTransport)
                .build();

        try {
            var toolNames = searchClient.listTools().stream().map(tool -> tool.name()).toList();
            if (toolNames.isEmpty()) {
                throw new IllegalStateException("MCP 联网搜索服务未返回可用工具");
            }
            log.info("MCP 联网搜索服务已连接，发现工具: {}", toolNames);
            return searchClient;
        } catch (Exception e) {
            try {
                searchClient.close();
            } catch (Exception closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    @Bean
    public McpToolProvider mcpToolProvider(McpClient searchMcpClient) {
        return McpToolProvider.builder()
                .mcpClients(searchMcpClient)
                .failIfOneServerFails(true)
                .toolWrapper(McpSearchToolExecutor::new)
                .build();
    }
}
