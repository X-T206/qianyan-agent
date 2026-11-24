package com.shanyangcode.infinitechatagent.job;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.loader.FileSystemDocumentLoader;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.data.segment.TextSegment;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import com.shanyangcode.infinitechatagent.service.GroupAuthService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.nio.file.Path;

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

@Component
@Slf4j
public class RagDataLoader implements CommandLineRunner {

    @Value("${rag.docs-path}")
    private String docsPath;

    @Resource
    private EmbeddingStoreIngestor embeddingStoreIngestor;

    @Resource
    private EmbeddingStore<TextSegment> embeddingStore;

    @Resource
    private GroupRepository groupRepository;

    @Override
    public void run(String... args) {
        log.info("RAG - 开始加载本地基础文档，路径: {}", docsPath);
        try {

            List<Document> documents = FileSystemDocumentLoader.loadDocuments(docsPath);

            if (!documents.isEmpty()) {
                int updated = 0;
                for (Document document : documents) {
                    String fileName = document.metadata().getString("file_name");
                    String directory = document.metadata().getString("absolute_directory_path");
                    String location = Path.of(directory == null ? docsPath : directory)
                            .resolve(fileName == null ? "unknown" : fileName).toAbsolutePath().normalize().toString();
                    String key = GroupAuthService.digest(location);
                    String hash = GroupAuthService.digest(document.text());
                    if (hash.equals(groupRepository.ragDocumentHash(key))) continue;
                    document.metadata().put("rag_document_id", key);
                    embeddingStore.removeAll(metadataKey("rag_document_id").isEqualTo(key));
                    embeddingStoreIngestor.ingest(document);
                    groupRepository.recordRagDocument(key, hash);
                    updated++;
                }
                log.info("RAG - 文档检查完成，共 {} 个，更新 {} 个，未变化文档跳过", documents.size(), updated);
            } else {
                log.warn("RAG - 指定路径下未发现文档");
            }
        } catch (Exception e) {
            log.error("RAG - 加载本地文档失败", e);
        }
    }
}
