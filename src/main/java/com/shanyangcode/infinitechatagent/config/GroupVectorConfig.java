package com.shanyangcode.infinitechatagent.config;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GroupVectorConfig {

    @Bean("groupEmbeddingStore")
    public EmbeddingStore<TextSegment> groupEmbeddingStore(
        @Qualifier("groupDataSource") DataSource dataSource,
        @Value("${group.embedding-dimension:1024}") int dimension
    ) {
        return PgVectorEmbeddingStore.datasourceBuilder()
            .datasource(dataSource)
            .table("ic_group_file_embedding")
            .dimension(dimension)
            .dropTableFirst(false)
            .createTable(true)
            .build();
    }
}
