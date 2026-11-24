package com.shanyangcode.infinitechatagent.mcp;

import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.config.GroupFilesystemMcpProperties;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class FilesystemMcpClientFactory {

    private static final Set<String> READ_ONLY_TOOLS = Set.of(
        "read_file",
        "read_text_file",
        "read_media_file",
        "read_multiple_files",
        "list_directory",
        "list_directory_with_sizes",
        "directory_tree",
        "search_files",
        "get_file_info",
        "list_allowed_directories"
    );

    @Resource
    private GroupFilesystemMcpProperties groupFilesystemMcpProperties;

    public FilesystemMcpSession open(Path workspace) {
        if (!groupFilesystemMcpProperties.isEnabled()) throw new IllegalStateException("Filesystem MCP is disabled");
        Path script = Path.of(groupFilesystemMcpProperties.getServerScript()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(script)) throw new IllegalStateException("Filesystem MCP runtime is not installed");
        Path root;
        try {
            root = workspace.toRealPath();
        } catch (IOException e) {
            throw new IllegalStateException("Filesystem MCP workspace is unavailable", e);
        }
        var transport = new ConfinedStdioMcpTransport(
            List.of(
                groupFilesystemMcpProperties.getNodeCommand(),
                script.toString(),
                "--read-only",
                "--confine-roots",
                root.toString()
            )
        );
        McpClient client;
        try {
            client = new DefaultMcpClient.Builder()
                .key("GroupFilesystem-" + UUID.randomUUID())
                .transport(transport)
                .protocolVersion("2025-06-18")
                .initializationTimeout(Duration.ofSeconds(groupFilesystemMcpProperties.getTimeoutSeconds()))
                .toolExecutionTimeout(Duration.ofSeconds(groupFilesystemMcpProperties.getTimeoutSeconds()))
                .toolExecutionTimeoutErrorMessage("GROUP_FILESYSTEM_MCP_TIMEOUT")
                .build();
        } catch (RuntimeException e) {
            if (transport.getProcess() != null) transport.close();
            throw e;
        }
        try {
            Set<String> tools = client
                .listTools()
                .stream()
                .map(tool -> tool.name())
                .collect(java.util.stream.Collectors.toSet());
            if (!tools.contains("read_text_file") || !READ_ONLY_TOOLS.containsAll(tools)) {
                throw new IllegalStateException("Filesystem MCP did not provide the expected read-only tools");
            }
            log.info(
                "Group filesystem MCP connected | serverVersion=2.4.0 | readOnly=true | toolCount={}",
                tools.size()
            );
        } catch (RuntimeException e) {
            closeClient(client, transport);
            throw e;
        }
        return new FilesystemMcpSession() {
            private boolean closed;

            @Override
            public synchronized String readText(Path path) {
                if (closed) throw new IllegalStateException("Filesystem MCP session is closed");
                Path target;
                try {
                    target = path.toRealPath();
                } catch (IOException e) {
                    throw new IllegalStateException("Projected document is unavailable", e);
                }
                if (!target.startsWith(root) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("Path is outside the MCP workspace");
                }
                String result = client.executeTool(
                    ToolExecutionRequest.builder()
                        .id(UUID.randomUUID().toString())
                        .name("read_text_file")
                        .arguments(GroupJson.write(Map.of("path", target.toString())))
                        .build()
                );
                if (
                    result == null ||
                    result.equals("GROUP_FILESYSTEM_MCP_TIMEOUT") ||
                    result.startsWith("There was an error executing the tool")
                ) {
                    throw new IllegalStateException("Filesystem MCP read failed");
                }
                log.info("Group filesystem MCP read completed | chars={}", result.length());
                return result;
            }

            @Override
            public synchronized void close() {
                if (!closed) {
                    closed = true;
                    closeClient(client, transport);
                }
            }
        };
    }

    private static void closeClient(McpClient client, ConfinedStdioMcpTransport transport) {
        try {
            client.close();
        } catch (Exception e) {
            log.warn("Group filesystem MCP close failed | errorType={}", e.getClass().getSimpleName());
        }
        Process process = transport.getProcess();
        if (process != null) {
            try {
                if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }
}
