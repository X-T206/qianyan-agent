package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.config.GroupFilesystemMcpProperties;
import com.shanyangcode.infinitechatagent.mcp.ConfinedStdioMcpTransport;
import com.shanyangcode.infinitechatagent.mcp.FilesystemMcpClientFactory;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.service.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfSystemProperty(named = "filesystem.mcp.integration", matches = "true")
class FilesystemMcpIntegrationTest {

    @TempDir
    Path directory;

    @Test
    void realOfficialServerReadsUnicodeThroughOldClientRootsHandshakeAndRemainsConfined() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("allowed"));
        Path document = workspace.resolve("document.txt");
        Files.writeString(document, "第一行：部署端口 10010。\n第二行：周四评审。\n");
        Path outside = directory.resolve("outside.txt");
        Files.writeString(outside, "outside-secret");
        var factory = factory();
        var session = factory.open(workspace);
        try {
            assertThat(session.readText(document)).isEqualTo(Files.readString(document));
            assertThatThrownBy(() -> session.readText(outside)).isInstanceOf(IllegalArgumentException.class);
        } finally {
            session.close();
        }
        assertThatThrownBy(() -> session.readText(document)).isInstanceOf(IllegalStateException.class);
        session.close();
    }

    @Test
    void officialServerDoesNotAdvertiseWritesAndRejectsRawOutOfRootRequests() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("allowed"));
        Path outside = directory.resolve("outside.txt");
        Files.writeString(outside, "outside-secret");
        var properties = new GroupFilesystemMcpProperties();
        var transport = new ConfinedStdioMcpTransport(
            List.of(
                properties.getNodeCommand(),
                Path.of(properties.getServerScript()).toAbsolutePath().toString(),
                "--read-only",
                "--confine-roots",
                workspace.toString()
            )
        );
        try (
            var client = new DefaultMcpClient.Builder()
                .key("readonly-integration")
                .transport(transport)
                .protocolVersion("2025-06-18")
                .initializationTimeout(Duration.ofSeconds(10))
                .toolExecutionTimeout(Duration.ofSeconds(10))
                .build()
        ) {
            assertThat(client.listTools())
                .extracting(tool -> tool.name())
                .contains("read_text_file", "read_multiple_files")
                .doesNotContain("write_file", "edit_file", "move_file", "create_directory", "copy_file", "append_file");
            String denied = client.executeTool(
                ToolExecutionRequest.builder()
                    .name("read_text_file")
                    .arguments(GroupJson.write(Map.of("path", outside.toString())))
                    .build()
            );
            assertThat(denied).contains("There was an error executing the tool").doesNotContain("outside-secret");
            String write = client.executeTool(
                ToolExecutionRequest.builder()
                    .name("write_file")
                    .arguments(
                        GroupJson.write(
                            Map.of("path", workspace.resolve("injected.txt").toString(), "content", "must-not-write")
                        )
                    )
                    .build()
            );
            assertThat(write).contains("There was an error executing the tool");
            assertThat(workspace.resolve("injected.txt")).doesNotExist();
        }
    }

    private static FilesystemMcpClientFactory factory() {
        var factory = new FilesystemMcpClientFactory();
        ReflectionTestUtils.setField(factory, "groupFilesystemMcpProperties", new GroupFilesystemMcpProperties());
        return factory;
    }

    @Test
    void realMcpReadsParsedWordAndPdfWithProvenanceAndDeletesTaskProjections() throws Exception {
        Path word = directory.resolve("guide.docx");
        try (var document = new XWPFDocument(); var output = Files.newOutputStream(word)) {
            document.createParagraph().createRun().setText("Word 部署端口 10010");
            document.write(output);
        }
        Path pdf = directory.resolve("guide.pdf");
        try (var document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(30, 700);
                stream.showText("PDF deployment port 10012");
                stream.endText();
            }
            document.save(pdf.toFile());
        }
        GroupFile first = new GroupFile();
        first.setId("11111111-1111-1111-1111-111111111111");
        first.setName("指南.docx");
        first.setVersion(1);
        first.setStatus("READY");
        GroupFile second = new GroupFile();
        second.setId("22222222-2222-2222-2222-222222222222");
        second.setName("指南.pdf");
        second.setVersion(1);
        second.setStatus("READY");
        GroupFileService files = mock(GroupFileService.class);
        when(files.requireFile("group", "member", first.getId())).thenReturn(first);
        when(files.requireFile("group", "member", second.getId())).thenReturn(second);
        when(files.downloadPath("group", "member", first.getId())).thenReturn(word);
        when(files.downloadPath("group", "member", second.getId())).thenReturn(pdf);
        var service = new GroupFileReadingService();
        ReflectionTestUtils.setField(service, "groupFileService", files);
        ReflectionTestUtils.setField(service, "groupDocumentParser", new GroupDocumentParser());
        ReflectionTestUtils.setField(service, "filesystemMcpClientFactory", factory());
        ReflectionTestUtils.setField(service, "groupFilesystemMcpProperties", new GroupFilesystemMcpProperties());
        ReflectionTestUtils.setField(service, "filesPath", directory.toString());
        List<Source> sources = new java.util.ArrayList<>();
        try (var session = service.open("group", "member", sources)) {
            var comparison = session.compareFiles(List.of(first.getId(), second.getId()), 1, 100);
            assertThat(comparison.files().get(0).text()).contains("Word 部署端口 10010");
            assertThat(comparison.files().get(1).text()).contains("PDF deployment port 10012");
            assertThat(comparison.files().get(0).pages()).isEmpty();
            assertThat(comparison.files().get(1).pages()).containsExactly(1);
            assertThat(sources)
                .hasSize(2)
                .allSatisfy(source -> assertThat(source.getLineStart()).isEqualTo(1));
        }
        try (var temporary = Files.list(directory.resolve(".mcp-reading"))) {
            assertThat(temporary).isEmpty();
        }
    }
}
