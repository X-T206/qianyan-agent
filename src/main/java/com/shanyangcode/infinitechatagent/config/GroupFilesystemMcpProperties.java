package com.shanyangcode.infinitechatagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "group.filesystem-mcp")
public class GroupFilesystemMcpProperties {

    private boolean enabled = true;
    private String nodeCommand = "node";
    private String serverScript =
        "./runtime/filesystem-mcp/node_modules/@modelcontextprotocol/server-filesystem/dist/index.js";
    private int timeoutSeconds = 15;
    private int maxLines = 120;
    private int maxChars = 10_000;
}
