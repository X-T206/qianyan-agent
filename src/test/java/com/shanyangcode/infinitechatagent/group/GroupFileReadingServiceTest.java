package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.config.GroupFilesystemMcpProperties;
import com.shanyangcode.infinitechatagent.mcp.FilesystemMcpClientFactory;
import com.shanyangcode.infinitechatagent.mcp.FilesystemMcpSession;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.service.*;
import com.shanyangcode.infinitechatagent.tools.GroupFileReadingTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class GroupFileReadingServiceTest {

    @TempDir
    Path directory;

    private GroupFileReadingService reading;
    private GroupFileService files;
    private FilesystemMcpClientFactory factory;
    private FilesystemMcpSession mcp;
    private GroupFilesystemMcpProperties properties;
    private GroupFile first;
    private GroupFile second;
    private final List<Source> sources = new ArrayList<>();
    private Path allowedRoot;

    @BeforeEach
    void setUp() throws Exception {
        reading = new GroupFileReadingService();
        files = mock(GroupFileService.class);
        factory = mock(FilesystemMcpClientFactory.class);
        mcp = mock(FilesystemMcpSession.class);
        properties = new GroupFilesystemMcpProperties();
        ReflectionTestUtils.setField(reading, "groupFileService", files);
        ReflectionTestUtils.setField(reading, "groupDocumentParser", new GroupDocumentParser());
        ReflectionTestUtils.setField(reading, "filesystemMcpClientFactory", factory);
        ReflectionTestUtils.setField(reading, "groupFilesystemMcpProperties", properties);
        ReflectionTestUtils.setField(reading, "filesPath", directory.toString());
        first = file("11111111-1111-1111-1111-111111111111", "部署一.md", "原文第一行\n端口10010\n第三行");
        second = file("22222222-2222-2222-2222-222222222222", "部署二.md", "原文第一行\n端口10012\n第四行");
        when(files.list("group-one", "member-one")).thenReturn(List.of(first, second));
        when(factory.open(any())).thenAnswer(call -> {
            allowedRoot = call.getArgument(0);
            return mcp;
        });
        when(mcp.readText(any())).thenAnswer(call -> Files.readString(call.getArgument(0)));
    }

    private GroupFile file(String id, String name, String content) throws Exception {
        GroupFile file = new GroupFile();
        file.setId(id);
        file.setName(name);
        file.setGroupId("group-one");
        file.setStatus("READY");
        file.setVersion(1);
        file.setSizeBytes(content.length());
        Path raw = directory.resolve(id + ".md");
        Files.writeString(raw, content);
        when(files.requireFile("group-one", "member-one", id)).thenAnswer(call -> file);
        when(files.downloadPath("group-one", "member-one", id)).thenReturn(raw);
        return file;
    }

    @Test
    void catalogIsScopedAndDoesNotStartMcpUntilAReadIsRequested() {
        try (var session = reading.open("group-one", "member-one", sources)) {
            var list = session.listFiles("部署", 0);
            assertThat(list.files())
                .extracting(GroupFileReadingService.FileEntry::fileId)
                .containsExactly(first.getId(), second.getId());
            assertThat(list.files().toString()).doesNotContain(directory.toString());
            verifyNoInteractions(factory, mcp);
        }
    }

    @Test
    void readsContinueAtTheNextLineAndAddVersionedSourcesThenCleanUpTheWorkspace() {
        try (var session = reading.open("group-one", "member-one", sources)) {
            var section = session.readFile(first.getId(), 1, 2);
            assertThat(section.text()).isEqualTo("1: 原文第一行\n2: 端口10010\n");
            assertThat(section.truncated()).isTrue();
            assertThat(section.nextLine()).isEqualTo(3);
            var rest = session.readFile(first.getId(), section.nextLine(), 10);
            assertThat(rest.text()).isEqualTo("3: 第三行\n");
            assertThat(rest.truncated()).isFalse();
            assertThat(rest.nextLine()).isNull();
            assertThat(allowedRoot).isDirectory();
            assertThat(sources)
                .hasSize(2)
                .allSatisfy(source -> {
                    assertThat(source.getId()).isEqualTo(first.getId());
                    assertThat(source.getVersion()).isEqualTo(1);
                    assertThat(source.getPage()).isNull();
                });
            assertThat(sources.get(1).getLineStart()).isEqualTo(3);
        }
        verify(mcp).close();
        assertThat(allowedRoot).doesNotExist();
    }

    @Test
    void comparisonReadsEveryFileWithATotalOutputBudget() {
        properties.setMaxChars(1000);
        try (var session = reading.open("group-one", "member-one", sources)) {
            var comparison = session.compareFiles(List.of(first.getId(), second.getId()), 1, 100);
            assertThat(comparison.files()).hasSize(2);
            assertThat(comparison.files().get(0).text()).contains("10010");
            assertThat(comparison.files().get(1).text()).contains("10012");
            assertThat(sources).extracting(Source::getId).containsExactly(first.getId(), second.getId());
            verify(mcp, times(2)).readText(any());
        }
    }

    @Test
    void validatesEveryComparisonIdBeforeReadingAnythingAndRejectsRawPaths() {
        String forbidden = "33333333-3333-3333-3333-333333333333";
        when(files.requireFile("group-one", "member-one", forbidden)).thenThrow(new BusinessException(40101, "无权限"));
        try (var session = reading.open("group-one", "member-one", sources)) {
            assertThatThrownBy(() -> session.compareFiles(List.of(first.getId(), forbidden), 1, 10)).isInstanceOf(
                BusinessException.class
            );
            assertThatThrownBy(() -> session.readFile("../../application.yaml", 1, 10)).isInstanceOf(
                BusinessException.class
            );
            verifyNoInteractions(factory, mcp);
        }
    }

    @Test
    void membershipAndVersionAreRecheckedForEveryRead() {
        try (var session = reading.open("group-one", "member-one", sources)) {
            session.readFile(first.getId(), 1, 1);
            GroupFile replacement = new GroupFile();
            replacement.setId(first.getId());
            replacement.setStatus("READY");
            replacement.setVersion(2);
            when(files.requireFile("group-one", "member-one", first.getId())).thenReturn(replacement);
            assertThatThrownBy(() -> session.readFile(first.getId(), 2, 1)).isInstanceOf(BusinessException.class);
            verify(mcp, times(1)).readText(any());
        }
    }

    @Test
    void deletedFilesCannotBeReadEvenWhenTheirProjectionWasCreatedEarlier() {
        try (var session = reading.open("group-one", "member-one", sources)) {
            session.readFile(first.getId(), 1, 1);
            when(files.requireFile("group-one", "member-one", first.getId())).thenThrow(
                new BusinessException(40400, "已删除")
            );
            var tool = new GroupFileReadingTools(session);
            assertThat(tool.readGroupFile(first.getId(), 2, 1))
                .contains("\"status\":\"error\"", "已删除")
                .doesNotContain("10010");
            verify(mcp, times(1)).readText(any());
        }
    }

    @Test
    void mcpFailuresProduceAUsefulToolErrorWithoutExposingDiskPaths() {
        when(factory.open(any())).thenThrow(new IllegalStateException("secret-path C:/configuration"));
        try (var session = reading.open("group-one", "member-one", sources)) {
            var tool = new GroupFileReadingTools(session);
            assertThat(tool.readGroupFile(first.getId(), 1, 20))
                .contains("\"status\":\"error\"", "语义检索")
                .doesNotContain("C:/configuration", "secret-path", "原文第一行");
        }
        assertThat(allowedRoot).isNull();
        try (var dirs = Files.list(directory.resolve(".mcp-reading"))) {
            assertThat(dirs).isEmpty();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void temporaryDocumentsAreDeletedEvenIfTheMcpProcessFailsWhileClosing() {
        doThrow(new IllegalStateException("process already stopped")).when(mcp).close();
        try (var session = reading.open("group-one", "member-one", sources)) {
            session.readFile(first.getId(), 1, 2);
            assertThat(allowedRoot).isDirectory();
        }
        assertThat(allowedRoot).doesNotExist();
    }

    @Test
    void longLinesAreChunkedSoTheReaderCanMakeProgressWithoutReturningAnUnboundedDocument() throws Exception {
        Path raw = directory.resolve(first.getId() + ".md");
        Files.writeString(raw, "长".repeat(3000));
        properties.setMaxChars(1000);
        try (var session = reading.open("group-one", "member-one", sources)) {
            var section = session.readFile(first.getId(), 1, 100);
            assertThat(section.text().length()).isLessThanOrEqualTo(1000);
            assertThat(section.nextLine()).isGreaterThan(1);
            assertThat(section.truncated()).isTrue();
        }
    }
}
