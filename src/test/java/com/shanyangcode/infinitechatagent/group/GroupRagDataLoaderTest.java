package com.shanyangcode.infinitechatagent.group;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shanyangcode.infinitechatagent.job.RagDataLoader;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import com.shanyangcode.infinitechatagent.service.GroupAuthService;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import dev.langchain4j.store.embedding.filter.Filter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class GroupRagDataLoaderTest {

    @TempDir
    Path directory;

    @Test
    @SuppressWarnings("unchecked")
    void unchangedDocumentsAreSkippedAndChangedDocumentsReplaceOnlyTheirOwnSegments() throws Exception {
        Files.writeString(directory.resolve("knowledge.md"), "知识库测试内容");
        var repository = mock(GroupRepository.class);
        var store = mock(EmbeddingStore.class);
        var ingestor = mock(EmbeddingStoreIngestor.class);
        var loader = new RagDataLoader();
        ReflectionTestUtils.setField(loader, "docsPath", directory.toString());
        ReflectionTestUtils.setField(loader, "groupRepository", repository);
        ReflectionTestUtils.setField(loader, "embeddingStore", store);
        ReflectionTestUtils.setField(loader, "embeddingStoreIngestor", ingestor);

        when(repository.ragDocumentHash(anyString())).thenReturn(GroupAuthService.digest("知识库测试内容"));
        loader.run();
        verifyNoInteractions(store, ingestor);

        when(repository.ragDocumentHash(anyString())).thenReturn("previous-content");
        loader.run();
        verify(store).removeAll(any(Filter.class));
        verify(ingestor).ingest(any(Document.class));
        verify(repository).recordRagDocument(anyString(), eq(GroupAuthService.digest("知识库测试内容")));
        verify(store, never()).removeAll();
    }
}
