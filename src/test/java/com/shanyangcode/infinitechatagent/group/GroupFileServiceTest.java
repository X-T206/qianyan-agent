package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.service.*;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

class GroupFileServiceTest {

    @TempDir
    Path directory;

    GroupServiceTest fixture;
    GroupFileService files;

    @BeforeEach
    void setUp() {
        fixture = new GroupServiceTest();
        fixture.setUp();
        files = new GroupFileService();
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(model.embed(anyString())).thenReturn(Response.from(Embedding.from(new float[] { 1, 0, 0 })));
        when(model.embedAll(anyList())).thenAnswer(call -> {
            List<?> items = call.getArgument(0);
            return Response.from(
                items
                    .stream()
                    .map(item -> Embedding.from(new float[] { 1, 0, 0 }))
                    .toList()
            );
        });
        ReflectionTestUtils.setField(files, "groupService", fixture.groups);
        ReflectionTestUtils.setField(files, "groupRepository", fixture.repository);
        ReflectionTestUtils.setField(files, "groupAuthService", mock(GroupAuthService.class));
        ReflectionTestUtils.setField(files, "groupEventHub", mock(GroupEventHub.class));
        ReflectionTestUtils.setField(files, "groupDocumentParser", new GroupDocumentParser());
        ReflectionTestUtils.setField(files, "embeddingModel", model);
        ReflectionTestUtils.setField(files, "groupEmbeddingStore", new InMemoryEmbeddingStore<TextSegment>());
        ReflectionTestUtils.setField(files, "filesPath", directory.toString());
        ReflectionTestUtils.setField(files, "executor", (Executor) Runnable::run);
    }

    MockMultipartFile upload(String filename, String content) {
        return new MockMultipartFile("file", filename, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void searchIsFilteredByGroupBeforeReturningVectorMatches() {
        String groupId = fixture.groupWithMember();
        String other = fixture.groups.create(fixture.owner, "另一个群").getId();
        GroupFile first = files.upload(groupId, fixture.owner, upload("部署.md", "本群使用 10010 端口"));
        files.upload(other, fixture.owner, upload("私有.md", "其他群的私有资料"));
        assertThat(files.search(groupId, fixture.member.getId(), "端口"))
            .extracting(Source::getId)
            .containsOnly(first.getId());
        assertThat(files.search(groupId, fixture.member.getId(), "端口").get(0).getExcerpt()).doesNotContain("其他群");
        assertThatThrownBy(() -> files.search(other, fixture.member.getId(), "资料")).isInstanceOf(
            BusinessException.class
        );
        assertThatThrownBy(() -> files.downloadPath(other, fixture.owner.getId(), first.getId())).isInstanceOf(
            BusinessException.class
        );
    }

    @Test
    void replacementInvalidatesOldVersionAndDeletionInvalidatesSearchAndDownload() {
        String groupId = fixture.groupWithMember();
        GroupFile file = files.upload(groupId, fixture.owner, upload("文档.md", "旧版本使用端口 8000"));
        Path old = files.downloadPath(groupId, fixture.owner.getId(), file.getId());
        files.replace(groupId, fixture.owner, file.getId(), upload("文档.md", "新版本使用端口 10010"));
        assertThat(files.requireFile(groupId, fixture.owner.getId(), file.getId()).getVersion()).isEqualTo(2);
        assertThat(files.search(groupId, fixture.member.getId(), "端口")).allSatisfy(source -> {
            assertThat(source.getVersion()).isEqualTo(2);
            assertThat(source.getExcerpt()).contains("10010").doesNotContain("8000");
        });
        assertThat(old).doesNotExist();
        files.delete(groupId, fixture.owner.getId(), file.getId());
        assertThat(files.search(groupId, fixture.member.getId(), "端口")).isEmpty();
        assertThatThrownBy(() -> files.downloadPath(groupId, fixture.owner.getId(), file.getId())).isInstanceOf(
            BusinessException.class
        );
    }

    @Test
    void failedParsingDoesNotMakeAFileSearchableAndStoragePathsIgnoreClientPaths() {
        String groupId = fixture.groupWithMember();
        GroupFile file = files.upload(groupId, fixture.owner, upload("../../broken.pdf", "not a PDF"));
        GroupFile stored = files.requireFile(groupId, fixture.owner.getId(), file.getId());
        assertThat(stored.getName()).isEqualTo("broken.pdf");
        assertThat(stored.getStatus()).isEqualTo("FAILED");
        assertThat(files.downloadPath(groupId, fixture.member.getId(), file.getId()).getParent()).isEqualTo(directory);
        assertThat(files.search(groupId, fixture.member.getId(), "任何内容")).isEmpty();
        assertThatThrownBy(() -> files.delete(groupId, fixture.member.getId(), file.getId())).isInstanceOf(
            BusinessException.class
        );
    }
}
