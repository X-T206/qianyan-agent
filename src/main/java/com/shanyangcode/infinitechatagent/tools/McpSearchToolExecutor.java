package com.shanyangcode.infinitechatagent.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.service.tool.ToolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Observes MCP searches without logging credentials, arguments or search results. */
public final class McpSearchToolExecutor implements ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(McpSearchToolExecutor.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ToolExecutor delegate;

    public McpSearchToolExecutor(ToolExecutor delegate) {
        this.delegate = delegate;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        long started = System.nanoTime();
        log.info("MCP search started | tool={} | callId={}", request.name(), request.id());
        try {
            String result = normalize(delegate.execute(request, memoryId));
            log.info("MCP search completed | tool={} | callId={} | elapsedMs={} | resultChars={}",
                    request.name(), request.id(), elapsedMillis(started), result.length());
            return result;
        } catch (RuntimeException e) {
            // Exception messages can contain the authenticated SSE URL; log only the type.
            log.warn("MCP search failed | tool={} | callId={} | elapsedMs={} | errorType={}",
                    request.name(), request.id(), elapsedMillis(started), e.getClass().getSimpleName());
            throw e;
        }
    }

    static String normalize(String result) {
        if (result == null || result.isBlank()) {
            return emptyResult();
        }
        String normalized = result;
        // BigModel can return an escaped JSON array inside one or two JSON strings.
        // Decode only JSON string wrappers; preserve non-JSON tool messages as-is.
        for (int depth = 0; depth < 3; depth++) {
            try {
                JsonNode node = JSON.readTree(normalized);
                if (node == null || node.isNull() || (node.isArray() && node.isEmpty())) {
                    return emptyResult();
                }
                if (!node.isTextual()) {
                    return node.toString();
                }
                normalized = node.textValue();
                if (normalized.isBlank()) {
                    return emptyResult();
                }
            } catch (JsonProcessingException e) {
                return normalized;
            }
        }
        return normalized;
    }

    private static String emptyResult() {
        return "{\"status\":\"empty\",\"message\":\"本次搜索未返回结果。请更换搜索引擎、调整地区名称或放宽发布时间过滤后重试；不能据此判断网络故障或天气数据未更新。\"}";
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
