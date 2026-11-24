package com.shanyangcode.infinitechatagent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.shanyangcode.infinitechatagent.common.GroupJson;
import dev.langchain4j.mcp.client.protocol.InitializationNotification;
import dev.langchain4j.mcp.client.protocol.McpClientMessage;
import dev.langchain4j.mcp.client.protocol.McpInitializeRequest;
import dev.langchain4j.mcp.client.transport.McpOperationHandler;
import dev.langchain4j.mcp.client.transport.McpTransport;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** UTF-8 stdio plus the Roots response missing from beta7. No document traffic is logged. */
public class ConfinedStdioMcpTransport implements McpTransport {

    private final List<String> command;
    private final Set<CompletableFuture<JsonNode>> pending = ConcurrentHashMap.newKeySet();
    private volatile Process process;
    private BufferedWriter writer;
    private McpOperationHandler handler;
    private volatile boolean closed;

    public ConfinedStdioMcpTransport(List<String> command) {
        this.command = List.copyOf(command);
    }

    @Override
    public synchronized void start(McpOperationHandler handler) {
        if (process != null || closed) throw new IllegalStateException("MCP transport cannot be restarted");
        this.handler = handler;
        try {
            process = new ProcessBuilder(command).start();
            writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread responses = new Thread(this::readResponses, "group-filesystem-mcp-output");
            responses.setDaemon(true);
            responses.start();
            Thread errors = new Thread(
                () -> {
                    // Drain stderr without logging possible file paths or document contents.
                    try (InputStream stderr = process.getErrorStream()) {
                        stderr.transferTo(OutputStream.nullOutputStream());
                    } catch (IOException ignored) {}
                },
                "group-filesystem-mcp-stderr"
            );
            errors.setDaemon(true);
            errors.start();
        } catch (IOException e) {
            throw new IllegalStateException("Could not start filesystem MCP", e);
        }
    }

    private void readResponses() {
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                JsonNode message = GroupJson.MAPPER.readTree(line);
                if ("roots/list".equals(message.path("method").asText()) && message.path("id").isIntegralNumber()) {
                    send(
                        Map.of(
                            "jsonrpc",
                            "2.0",
                            "id",
                            message.get("id").longValue(),
                            "result",
                            Map.of("roots", List.of())
                        )
                    );
                } else {
                    handler.handle(message);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Fail callers without exposing raw protocol messages or file paths.
        } finally {
            pending.forEach(future ->
                future.completeExceptionally(new IllegalStateException("Filesystem MCP connection closed"))
            );
        }
    }

    @Override
    public CompletableFuture<JsonNode> initialize(McpInitializeRequest operation) {
        return executeOperationWithResponse(operation).thenApply(response -> {
            executeOperationWithoutResponse(new InitializationNotification());
            return response;
        });
    }

    @Override
    public CompletableFuture<JsonNode> executeOperationWithResponse(McpClientMessage operation) {
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.add(future);
        future.whenComplete((value, error) -> pending.remove(future));
        handler.startOperation(operation.getId(), future);
        try {
            send(operation);
        } catch (RuntimeException e) {
            future.completeExceptionally(e);
        }
        return future;
    }

    @Override
    public void executeOperationWithoutResponse(McpClientMessage operation) {
        send(operation);
    }

    private synchronized void send(Object message) {
        checkHealth();
        try {
            writer.write(GroupJson.write(message));
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            throw new IllegalStateException("Filesystem MCP request failed", e);
        }
    }

    @Override
    public void checkHealth() {
        if (closed || process == null || !process.isAlive()) throw new IllegalStateException(
            "Filesystem MCP process is unavailable"
        );
    }

    @Override
    public void onFailure(Runnable actionOnFailure) {
        /* Request-scoped processes are closed, never reconnected. */
    }

    public Process getProcess() {
        return process;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        pending.forEach(future ->
            future.completeExceptionally(new IllegalStateException("Filesystem MCP session closed"))
        );
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {}
        }
        if (process != null) process.destroy();
    }
}
