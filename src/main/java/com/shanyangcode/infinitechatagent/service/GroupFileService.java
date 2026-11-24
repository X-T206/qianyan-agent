package com.shanyangcode.infinitechatagent.service;

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
@Slf4j
public class GroupFileService {

    @Resource
    private GroupService groupService;

    @Resource
    private GroupRepository groupRepository;

    @Resource
    private GroupDocumentParser groupDocumentParser;

    @Resource
    private GroupEventHub groupEventHub;

    @Resource
    private GroupAuthService groupAuthService;

    @Resource
    private EmbeddingModel embeddingModel;

    @Resource(name = "groupEmbeddingStore")
    private EmbeddingStore<TextSegment> groupEmbeddingStore;

    @Resource(name = "groupExecutor")
    private Executor executor;

    @Value("${group.files-path:./data/group-files}")
    private String filesPath;

    @Value("${group.max-file-bytes:20971520}")
    private long maxBytes = 20_971_520;

    public List<GroupFile> list(String groupId, String userId) {
        groupService.requireMember(groupId, userId);
        return groupRepository.files(groupId);
    }

    public GroupFile requireFile(String groupId, String userId, String fileId) {
        groupService.requireMember(groupId, userId);
        GroupFile file = groupRepository.file(groupId, fileId);
        if (file == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "文件不存在或已删除");
        return file;
    }

    public GroupFile upload(String groupId, User user, MultipartFile upload) {
        groupService.requireMember(groupId, user.getId());
        groupAuthService.throttle("upload:" + user.getId(), 10);
        GroupFile file = newFile(groupId, user.getId(), upload);
        store(upload, file);
        try {
            groupRepository.insertFile(file);
        } catch (RuntimeException e) {
            deletePhysical(file);
            throw e;
        }
        changed(groupId);
        scheduleIndex(groupId, file.getId());
        return file;
    }

    public GroupFile replace(String groupId, User user, String fileId, MultipartFile upload) {
        GroupFile previous = requireFile(groupId, user.getId(), fileId);
        requireManage(previous, user.getId());
        groupAuthService.throttle("upload:" + user.getId(), 10);
        GroupFile next = newFile(groupId, previous.getUploadedBy(), upload);
        next.setId(previous.getId());
        next.setVersion(previous.getVersion() + 1);
        next.setCreatedAt(previous.getCreatedAt());
        store(upload, next);
        if (!groupRepository.replaceFile(next, previous.getVersion())) {
            deletePhysical(next);
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "文件正在处理或已更新，请刷新后重试");
        }
        deletePhysical(previous);
        changed(groupId);
        scheduleIndex(groupId, next.getId());
        return next;
    }

    public void retry(String groupId, String userId, String fileId) {
        GroupFile file = requireFile(groupId, userId, fileId);
        requireManage(file, userId);
        if (groupRepository.retryFile(groupId, fileId)) {
            changed(groupId);
            scheduleIndex(groupId, fileId);
        }
    }

    public Path downloadPath(String groupId, String userId, String fileId) {
        GroupFile file = requireFile(groupId, userId, fileId);
        Path path = path(file);
        if (!Files.isRegularFile(path)) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "文件内容不存在");
        return path;
    }

    public void delete(String groupId, String userId, String fileId) {
        GroupFile file = requireFile(groupId, userId, fileId);
        requireManage(file, userId);
        groupRepository.deleteFile(groupId, fileId);
        changed(groupId);
        try {
            executor.execute(() -> cleanup(file));
        } catch (RejectedExecutionException e) {
            log.warn("Group file cleanup deferred | fileId={}", fileId);
        }
    }

    public List<Source> search(String groupId, String userId, String query) {
        groupService.requireMember(groupId, userId);
        groupAuthService.throttle("file-search:" + userId, 30);
        String text = GroupService.text(query, "搜索词", 1000);
        List<String> activeIds = groupRepository
            .files(groupId)
            .stream()
            .filter(file -> "READY".equals(file.getStatus()))
            .map(GroupFile::getId)
            .toList();
        if (activeIds.isEmpty()) return List.of();
        var embedding = embeddingModel.embed(text).content();
        var filter = metadataKey("group_id").isEqualTo(groupId).and(metadataKey("file_id").isIn(activeIds));
        var matches = groupEmbeddingStore
            .search(
                EmbeddingSearchRequest.builder()
                    .queryEmbedding(embedding)
                    .filter(filter)
                    .minScore(0.55)
                    .maxResults(6)
                    .build()
            )
            .matches();
        List<Source> sources = new ArrayList<>();
        for (var match : matches) {
            TextSegment segment = match.embedded();
            String fileId = segment.metadata().getString("file_id");
            GroupFile file = groupRepository.file(groupId, fileId);
            if (
                file == null ||
                !"READY".equals(file.getStatus()) ||
                file.getVersion() != segment.metadata().getInteger("version")
            ) continue;
            Source source = new Source();
            source.setType("FILE");
            source.setId(fileId);
            source.setTitle(file.getName());
            source.setPage(segment.metadata().getInteger("page"));
            source.setVersion(file.getVersion());
            source.setExcerpt(segment.text().substring(0, Math.min(1400, segment.text().length())));
            sources.add(source);
        }
        groupService.requireMember(groupId, userId);
        return sources;
    }

    public void recoverInterruptedFiles() {
        for (GroupFile file : groupRepository.interruptedFiles()) {
            if (file.getDeletedAt() != null) {
                try {
                    executor.execute(() -> cleanup(file));
                } catch (RejectedExecutionException ignored) {}
            } else {
                groupRepository.fileStatus(file.getGroupId(), file.getId(), "FAILED", "处理期间服务重启，请点击重试");
            }
        }
    }

    private void scheduleIndex(String groupId, String fileId) {
        try {
            executor.execute(() -> index(groupId, fileId));
        } catch (RejectedExecutionException e) {
            groupRepository.fileStatus(groupId, fileId, "FAILED", "处理队列已满，请稍后重试");
            changed(groupId);
        }
    }

    void index(String groupId, String fileId) {
        if (!groupRepository.claimFile(groupId, fileId)) return;
        GroupFile file = groupRepository.file(groupId, fileId);
        if (file == null) return;
        changed(groupId);
        try {
            var pages = groupDocumentParser.parse(path(file), file.getName());
            List<TextSegment> segments = new ArrayList<>();
            for (var page : pages) {
                Metadata metadata = Metadata.from(
                    Map.of("group_id", groupId, "file_id", fileId, "version", file.getVersion(), "page", page.number())
                );
                for (TextSegment segment : DocumentSplitters.recursive(1000, 150).split(
                    Document.from(page.text(), metadata)
                )) {
                    segments.add(TextSegment.from(file.getName() + "\n" + segment.text(), segment.metadata()));
                }
            }
            groupEmbeddingStore.removeAll(metadataKey("file_id").isEqualTo(fileId));
            for (int start = 0; start < segments.size(); start += 16) {
                if (groupRepository.file(groupId, fileId) == null) return;
                List<TextSegment> batch = segments.subList(start, Math.min(start + 16, segments.size()));
                var embeddings = embeddingModel.embedAll(batch).content();
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < batch.size(); i++) {
                    ids.add(
                        UUID.nameUUIDFromBytes(
                            (fileId + ":" + file.getVersion() + ":" + (start + i)).getBytes(StandardCharsets.UTF_8)
                        ).toString()
                    );
                }
                groupEmbeddingStore.addAll(ids, embeddings, batch);
            }
            groupRepository.fileStatus(groupId, fileId, "READY", null);
        } catch (Exception e) {
            String message = e instanceof IOException
                ? "文档解析失败：" + safeMessage(e)
                : "索引失败，请检查模型服务后重试";
            groupRepository.fileStatus(groupId, fileId, "FAILED", message);
            log.warn("Group indexing failed | fileId={} | errorType={}", fileId, e.getClass().getSimpleName());
        } finally {
            if (groupRepository.file(groupId, fileId) == null) cleanup(file);
            changed(groupId);
        }
    }

    private GroupFile newFile(String groupId, String userId, MultipartFile upload) {
        if (upload == null || upload.isEmpty() || upload.getSize() > maxBytes) throw new BusinessException(
            ErrorCode.PARAMS_ERROR,
            "文件不能为空且不能超过 20MB"
        );
        String name = upload.getOriginalFilename() == null ? "" : upload.getOriginalFilename().replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").trim();
        name = GroupService.text(name, "文件名", 200);
        String extension = GroupDocumentParser.extension(name);
        GroupFile file = new GroupFile();
        file.setId(GroupService.id());
        file.setGroupId(groupId);
        file.setUploadedBy(userId);
        file.setName(name);
        file.setStorageName(GroupService.id() + "." + extension);
        file.setVersion(1);
        file.setSizeBytes(upload.getSize());
        file.setContentType(
            switch (extension) {
                case "pdf" -> "application/pdf";
                case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
                default -> "text/plain; charset=UTF-8";
            }
        );
        file.setStatus("QUEUED");
        file.setCreatedAt(Instant.now());
        return file;
    }

    private void store(MultipartFile upload, GroupFile file) {
        try {
            Files.createDirectories(root());
            try (var input = upload.getInputStream()) {
                Files.copy(input, path(file));
            }
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "文件保存失败，请检查存储目录");
        }
    }

    private void requireManage(GroupFile file, String userId) {
        ChatGroup group = groupService.requireMember(file.getGroupId(), userId);
        if (!userId.equals(file.getUploadedBy()) && !userId.equals(group.getOwnerId())) throw new BusinessException(
            ErrorCode.NO_AUTH_ERROR,
            "仅上传者或群主可以管理该文件"
        );
    }

    private Path root() {
        return Path.of(filesPath).toAbsolutePath().normalize();
    }

    private Path path(GroupFile file) {
        Path path = root().resolve(file.getStorageName()).normalize();
        if (!path.startsWith(root())) throw new IllegalStateException("群文件路径无效");
        return path;
    }

    private void cleanup(GroupFile file) {
        try {
            groupEmbeddingStore.removeAll(metadataKey("file_id").isEqualTo(file.getId()));
            deletePhysical(file);
        } catch (RuntimeException e) {
            log.warn("Group file cleanup deferred | fileId={}", file.getId());
        }
    }

    private void deletePhysical(GroupFile file) {
        try {
            Files.deleteIfExists(path(file));
        } catch (IOException e) {
            log.warn("Group file removal deferred | fileId={}", file.getId());
        }
    }

    private void changed(String groupId) {
        groupEventHub.publish(groupId, "files.updated", Map.of("groupId", groupId));
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        return message != null && message.length() < 150 && !message.contains(":\\") && !message.contains("/")
            ? message
            : "文件格式损坏或内容无法读取";
    }
}
