package com.shanyangcode.infinitechatagent.mcp;

import java.nio.file.Path;

public interface FilesystemMcpSession extends AutoCloseable {
    String readText(Path path);

    @Override
    void close();
}
