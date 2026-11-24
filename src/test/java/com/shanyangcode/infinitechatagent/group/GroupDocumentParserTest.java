package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.service.GroupDocumentParser;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class GroupDocumentParserTest {

    @TempDir
    Path directory;

    private final GroupDocumentParser parser = new GroupDocumentParser();

    @Test
    void readsUtf8MarkdownAndRejectsOversizedText() throws Exception {
        Path file = directory.resolve("部署.md");
        Files.writeString(file, "# 部署说明\n启动前检查配置。");
        assertThat(parser.parse(file, "部署.md").get(0).text()).contains("启动前检查配置");
        ReflectionTestUtils.setField(parser, "maxChars", 5);
        assertThatThrownBy(() -> parser.parse(file, "部署.md")).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void readsWordParagraphsAndTables() throws Exception {
        Path file = directory.resolve("说明.docx");
        try (var document = new XWPFDocument(); var output = Files.newOutputStream(file)) {
            document.createParagraph().createRun().setText("群组部署文档");
            document.createTable(1, 1).getRow(0).getCell(0).setText("先运行数据库迁移");
            document.write(output);
        }
        assertThat(parser.parse(file, "说明.docx").get(0).text()).contains("群组部署文档", "先运行数据库迁移");
    }

    @Test
    void preservesPdfPageNumbers() throws Exception {
        Path file = directory.resolve("manual.pdf");
        try (PDDocument document = new PDDocument()) {
            for (int i = 1; i <= 2; i++) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(50, 700);
                    content.showText("Page " + i + " deployment instructions");
                    content.endText();
                }
            }
            document.save(file.toFile());
        }
        var pages = parser.parse(file, "manual.pdf");
        assertThat(pages).extracting(GroupDocumentParser.Page::number).containsExactly(1, 2);
        assertThat(pages.get(1).text()).contains("Page 2");
    }

    @Test
    void rejectsUnknownTypesEmptyFilesAndDamagedPdf() throws Exception {
        Path empty = directory.resolve("empty.txt");
        Files.writeString(empty, " ");
        assertThatThrownBy(() -> parser.parse(empty, "payload.html")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> parser.parse(empty, "empty.txt")).isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(() -> parser.parse(empty, "broken.pdf")).isInstanceOf(java.io.IOException.class);
    }
}
