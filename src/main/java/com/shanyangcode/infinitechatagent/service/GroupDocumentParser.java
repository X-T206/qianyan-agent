package com.shanyangcode.infinitechatagent.service;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class GroupDocumentParser {

    @Value("${group.max-document-chars:500000}")
    private int maxChars = 500_000;

    public record Page(int number, String text) {}

    public List<Page> parse(Path path, String filename) throws IOException {
        String extension = extension(filename);
        List<Page> pages = new ArrayList<>();
        int count = 0;
        if (extension.equals("pdf")) {
            try (var document = Loader.loadPDF(path.toFile())) {
                if (document.isEncrypted()) throw new IOException("暂不支持加密 PDF");
                if (document.getNumberOfPages() > 200) throw new IOException("PDF 最多支持 200 页");
                PDFTextStripper stripper = new PDFTextStripper();
                for (int page = 1; page <= document.getNumberOfPages(); page++) {
                    stripper.setStartPage(page);
                    stripper.setEndPage(page);
                    String text = stripper.getText(document);
                    count += text.length();
                    checkSize(count);
                    if (!text.isBlank()) pages.add(new Page(page, text));
                }
            }
        } else if (extension.equals("docx")) {
            try (var input = Files.newInputStream(path); var document = new XWPFDocument(input)) {
                StringBuilder text = new StringBuilder();
                for (var element : document.getBodyElements()) {
                    String part = element instanceof XWPFParagraph paragraph
                        ? paragraph.getText()
                        : element instanceof XWPFTable table
                            ? table.getText()
                            : "";
                    checkSize(text.length() + part.length());
                    text.append(part).append('\n');
                }
                if (!text.toString().isBlank()) pages.add(new Page(0, text.toString()));
            }
        } else {
            try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                StringBuilder text = new StringBuilder();
                char[] buffer = new char[4096];
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    checkSize(text.length() + read);
                    text.append(buffer, 0, read);
                }
                if (!text.toString().isBlank()) pages.add(new Page(0, text.toString()));
            }
        }
        if (pages.isEmpty()) throw new IOException("未提取到可检索文字；扫描 PDF 需先进行文字识别");
        return pages;
    }

    public static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        String extension = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!Set.of("txt", "md", "pdf", "docx").contains(extension)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "支持 TXT、Markdown、PDF 和 DOCX 文件");
        }
        return extension;
    }

    private void checkSize(int length) throws IOException {
        if (length > maxChars) throw new IOException("文档提取文字超过 " + maxChars + " 字符，请拆分后上传");
    }
}
