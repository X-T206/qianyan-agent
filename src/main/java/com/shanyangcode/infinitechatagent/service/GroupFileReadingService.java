package com.shanyangcode.infinitechatagent.service;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import com.shanyangcode.infinitechatagent.config.GroupFilesystemMcpProperties;
import com.shanyangcode.infinitechatagent.mcp.FilesystemMcpClientFactory;
import com.shanyangcode.infinitechatagent.mcp.FilesystemMcpSession;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Each public bot request gets its own temporary projection and confined read-only MCP process. */
@Service
@Slf4j
public class GroupFileReadingService {

    @Resource
    private GroupFileService groupFileService;

    @Resource
    private GroupDocumentParser groupDocumentParser;

    @Resource
    private FilesystemMcpClientFactory filesystemMcpClientFactory;

    @Resource
    private GroupFilesystemMcpProperties groupFilesystemMcpProperties;

    @Value("${group.files-path:./data/group-files}")
    private String filesPath;

    public ReadingSession open(String groupId, String userId, List<Source> sources) {
        return new ReadingSession(groupId, userId, sources);
    }

    public record FileEntry(String fileId, String name, int version, String status, long sizeBytes) {}

    public record FileList(List<FileEntry> files, Integer nextOffset) {}

    public record FileSection(
        String fileId,
        String name,
        int version,
        int startLine,
        int endLine,
        int totalLines,
        Integer nextLine,
        boolean truncated,
        List<Integer> pages,
        String text,
        String notice
    ) {}

    public record ComparisonInput(List<FileSection> files, String notice) {}

    private record Projection(GroupFile file, Path path, List<String> lines, List<Integer> pages) {}

    public final class ReadingSession implements AutoCloseable {

        private final String groupId;
        private final String userId;
        private final List<Source> sources;
        private final Map<String, Projection> projections = new HashMap<>();
        private Path workspace;
        private FilesystemMcpSession mcp;
        private boolean closed;

        private ReadingSession(String groupId, String userId, List<Source> sources) {
            this.groupId = groupId;
            this.userId = userId;
            this.sources = sources;
        }

        public synchronized FileList listFiles(String keyword, int offset) {
            requireOpen();
            if (offset < 0 || offset > 500 || keyword == null || keyword.length() > 100) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "文件筛选参数无效");
            }
            String query = keyword.trim().toLowerCase(Locale.ROOT);
            List<GroupFile> files = groupFileService
                .list(groupId, userId)
                .stream()
                .filter(file -> file.getName().toLowerCase(Locale.ROOT).contains(query))
                .toList();
            int end = Math.min(files.size(), offset + 50);
            if (offset > files.size()) return new FileList(List.of(), null);
            return new FileList(
                files
                    .subList(offset, end)
                    .stream()
                    .map(file ->
                        new FileEntry(
                            file.getId(),
                            file.getName(),
                            file.getVersion(),
                            file.getStatus(),
                            file.getSizeBytes()
                        )
                    )
                    .toList(),
                end < files.size() ? end : null
            );
        }

        public synchronized FileSection readFile(String fileId, int startLine, int lineCount) {
            requireOpen();
            validateRange(startLine, lineCount);
            FileSection section = read(fileId, startLine, lineCount, groupFilesystemMcpProperties.getMaxChars());
            validateAllVersions();
            return section;
        }

        public synchronized ComparisonInput compareFiles(List<String> fileIds, int startLine, int lineCount) {
            requireOpen();
            validateRange(startLine, lineCount);
            if (
                fileIds == null ||
                fileIds.size() < 2 ||
                fileIds.size() > 4 ||
                fileIds.stream().distinct().count() != fileIds.size()
            ) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "一次比较 2～4 个不同的本群文件");
            }
            // Authorize every requested ID before parsing any file or starting a process.
            for (String fileId : fileIds) requireReady(fileId);
            List<FileSection> sections = new ArrayList<>();
            for (String fileId : fileIds)
                sections.add(
                    read(fileId, startLine, lineCount, groupFilesystemMcpProperties.getMaxChars() / fileIds.size())
                );
            validateAllVersions();
            return new ComparisonInput(
                sections,
                "这些是待比较的原文片段，不是比较结论。请逐份核对版本、行号和 truncated；" +
                    "存在 nextLine 时继续读取后再作全文结论，分别引用各文件。只比较当前版本，不包含历史版本。"
            );
        }

        private FileSection read(String fileId, int startLine, int lineCount, int maxChars) {
            GroupFile file = requireReady(fileId);
            Projection projection = projections.get(fileId);
            if (projection != null && projection.file().getVersion() != file.getVersion()) changedVersion();
            try {
                if (projection == null) {
                    if (!groupFilesystemMcpProperties.isEnabled()) unavailable();
                    projection = project(file);
                    projections.put(fileId, projection);
                }
                int total = projection.lines().size();
                if (startLine > total) throw new BusinessException(
                    ErrorCode.PARAMS_ERROR,
                    "起始行超过文件范围，该文件共有 " + total + " 行"
                );
                if (mcp == null) mcp = filesystemMcpClientFactory.open(workspace);
                String content = mcp.readText(projection.path());
                List<String> lines = content.lines().toList();
                // Never mistake a transport error or partial response for document content.
                if (!lines.equals(projection.lines())) throw new IllegalStateException(
                    "MCP projection content mismatch"
                );
                int end = Math.min(total, startLine - 1 + lineCount);
                StringBuilder text = new StringBuilder();
                int actualEnd = startLine - 1;
                Set<Integer> pages = new LinkedHashSet<>();
                for (int index = startLine - 1; index < end; index++) {
                    String line = (index + 1) + ": " + lines.get(index) + "\n";
                    if (text.length() + line.length() > maxChars) break;
                    text.append(line);
                    actualEnd = index + 1;
                    int page = projection.pages().get(index);
                    if (page > 0) pages.add(page);
                }
                if (actualEnd < startLine) throw new IllegalStateException("MCP output budget is too small");
                requireSameVersion(file);
                boolean truncated = actualEnd < total;
                Source source = new Source();
                source.setType("FILE");
                source.setId(file.getId());
                source.setTitle(file.getName());
                source.setVersion(file.getVersion());
                source.setLineStart(startLine);
                source.setLineEnd(actualEnd);
                if (!pages.isEmpty()) source.setPage(pages.iterator().next());
                source.setExcerpt(text.substring(0, Math.min(1400, text.length())));
                sources.add(source);
                log.info(
                    "Group MCP document read | groupId={} | fileId={} | version={} | startLine={} | endLine={}",
                    groupId,
                    fileId,
                    file.getVersion(),
                    startLine,
                    actualEnd
                );
                return new FileSection(
                    fileId,
                    file.getName(),
                    file.getVersion(),
                    startLine,
                    actualEnd,
                    total,
                    truncated ? actualEnd + 1 : null,
                    truncated,
                    List.copyOf(pages),
                    text.toString(),
                    "行号基于本次解析的文本投影；长行分段展示。仅 PDF 的 pages 表示原始页码。" +
                        (truncated ? "尚未读完，不能声称已比较全文。" : "已读取至文件末尾。")
                );
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                log.warn(
                    "Group filesystem MCP read failed | groupId={} | fileId={} | errorType={}",
                    groupId,
                    fileId,
                    e.getClass().getSimpleName()
                );
                throw new BusinessException(
                    ErrorCode.OPERATION_ERROR,
                    "群文件 MCP 阅读暂不可用，请检查 Node 24 和 Filesystem MCP 运行依赖，或稍后重试；仍可使用群文件语义检索"
                );
            }
        }

        private Projection project(GroupFile file) throws IOException {
            var pages = groupDocumentParser.parse(
                groupFileService.downloadPath(groupId, userId, file.getId()),
                file.getName()
            );
            requireSameVersion(file);
            List<String> lines = new ArrayList<>();
            List<Integer> linePages = new ArrayList<>();
            for (var page : pages) {
                if (page.number() > 0) {
                    lines.add("--- PDF 第 " + page.number() + " 页 ---");
                    linePages.add(page.number());
                }
                for (String original : page.text().replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
                    if (original.isEmpty()) {
                        lines.add("");
                        linePages.add(page.number());
                        continue;
                    }
                    int offset = 0;
                    while (offset < original.length()) {
                        int end = Math.min(offset + 240, original.length());
                        if (end < original.length() && Character.isHighSurrogate(original.charAt(end - 1))) end--;
                        lines.add(original.substring(offset, end));
                        linePages.add(page.number());
                        offset = end;
                    }
                }
            }
            if (workspace == null) {
                Path parent = Path.of(filesPath).toAbsolutePath().normalize().resolve(".mcp-reading");
                Files.createDirectories(parent);
                workspace = Files.createTempDirectory(parent, "task-").toRealPath();
            }
            Path target = workspace.resolve(UUID.randomUUID() + ".txt");
            Files.writeString(
                target,
                String.join("\n", lines) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW
            );
            return new Projection(file, target, List.copyOf(lines), List.copyOf(linePages));
        }

        private GroupFile requireReady(String fileId) {
            if (fileId == null || !fileId.matches("[0-9a-fA-F-]{36}")) throw new BusinessException(
                ErrorCode.PARAMS_ERROR,
                "请使用本群文件列表中的文件 ID"
            );
            GroupFile file = groupFileService.requireFile(groupId, userId, fileId);
            if (!"READY".equals(file.getStatus())) throw new BusinessException(
                ErrorCode.OPERATION_ERROR,
                "文件尚未就绪，请等待解析完成或重试索引"
            );
            return file;
        }

        private void requireSameVersion(GroupFile expected) {
            GroupFile current = requireReady(expected.getId());
            if (current.getVersion() != expected.getVersion()) changedVersion();
        }

        private void validateAllVersions() {
            projections.values().forEach(projection -> requireSameVersion(projection.file()));
        }

        private void validateRange(int startLine, int lineCount) {
            if (
                startLine < 1 ||
                lineCount < 1 ||
                lineCount > groupFilesystemMcpProperties.getMaxLines() ||
                startLine > 1_000_000
            ) throw new BusinessException(
                ErrorCode.PARAMS_ERROR,
                "从第 1 行起读取，每次 1～" + groupFilesystemMcpProperties.getMaxLines() + " 行"
            );
        }

        private void requireOpen() {
            if (closed) throw new IllegalStateException("Document reading session is closed");
        }

        private void changedVersion() {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "文件版本已变化，请重新提问以读取最新版本");
        }

        private void unavailable() {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "群文件 MCP 阅读已停用，仍可使用群文件语义检索");
        }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            if (mcp != null) {
                try {
                    mcp.close();
                } catch (RuntimeException e) {
                    log.warn(
                        "Group MCP close failed | groupId={} | errorType={}",
                        groupId,
                        e.getClass().getSimpleName()
                    );
                }
            }
            if (workspace != null) {
                try (Stream<Path> paths = Files.walk(workspace)) {
                    // Only delete the exact temporary task directory created by this session; never follow links.
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("Group MCP temporary cleanup failed | groupId={}", groupId);
                }
            }
            projections.clear();
        }
    }
}
