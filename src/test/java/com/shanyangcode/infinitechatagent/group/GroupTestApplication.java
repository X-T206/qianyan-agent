package com.shanyangcode.infinitechatagent.group;

import com.fasterxml.jackson.databind.JsonNode;
import com.shanyangcode.infinitechatagent.Exception.GlobalExceptionHandler;
import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.config.*;
import com.shanyangcode.infinitechatagent.controller.*;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import com.shanyangcode.infinitechatagent.service.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.community.store.memory.chat.redis.RedisChatMemoryStore;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.message.*;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** 独立测试入口：真实 PostgreSQL/Redis，确定性模型仅存在于测试源码中。 */
@TestConfiguration
@EnableAutoConfiguration
@Import(
    {
        GroupModuleConfig.class,
        GroupVectorConfig.class,
        GroupSecurityConfig.class,
        FrontResourceConfig.class,
        GroupRepository.class,
        GroupService.class,
        GroupEventHub.class,
        GroupAuthService.class,
        RedisGroupSessionStore.class,
        PasswordHasher.class,
        GroupFileService.class,
        GroupFileReadingService.class,
        GroupFilesystemMcpProperties.class,
        com.shanyangcode.infinitechatagent.mcp.FilesystemMcpClientFactory.class,
        GroupDocumentParser.class,
        GroupAiService.class,
        GroupTodoService.class,
        GroupController.class,
        GroupAuthController.class,
        GroupFileController.class,
        GroupAgentController.class,
        GlobalExceptionHandler.class,
    }
)
public class GroupTestApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(GroupTestApplication.class);
        application.setDefaultProperties(defaults());
        application.run(args);
    }

    public static Map<String, Object> defaults() {
        return Map.ofEntries(
            Map.entry("server.port", "10011"),
            Map.entry("server.servlet.context-path", "/api"),
            Map.entry("pgvector.host", "localhost"),
            Map.entry("pgvector.port", "54329"),
            Map.entry("pgvector.database", "infinitechat_group_test"),
            Map.entry("pgvector.user", "group_test"),
            Map.entry("pgvector.password", "group_test_local_only"),
            Map.entry("spring.data.redis.host", "localhost"),
            Map.entry("spring.data.redis.port", "16380"),
            Map.entry("spring.data.redis.password", "group_test_local_only"),
            Map.entry("group.files-path", "./target/group-integration-files"),
            Map.entry("group.embedding-dimension", "1024"),
            Map.entry("spring.main.banner-mode", "off"),
            Map.entry("spring.config.location", "optional:classpath:group-integration.properties"),
            Map.entry(
                "spring.autoconfigure.exclude",
                "dev.langchain4j.community.dashscope.spring.AutoConfig,dev.langchain4j.community.store.embedding.redis.spring.RedisEmbeddingStoreAutoConfiguration,dev.langchain4j.community.store.memory.chat.redis.spring.RedisChatMemoryStoreAutoConfiguration"
            )
        );
    }

    @Bean
    public RedisChatMemoryStore redisChatMemoryStore() {
        return RedisChatMemoryStore.builder()
            .host("localhost")
            .port(16380)
            .user("default")
            .password("group_test_local_only")
            .ttl(3600L)
            .build();
    }

    @Bean
    public McpToolProvider mcpToolProvider() {
        return McpToolProvider.builder().mcpClients(List.of()).build();
    }

    @Bean
    public EmbeddingModel embeddingModel() {
        return segments ->
            Response.from(
                segments
                    .stream()
                    .map(segment -> {
                        float[] vector = new float[1024];
                        vector[0] = 1;
                        return Embedding.from(vector);
                    })
                    .toList()
            );
    }

    @Bean
    public ChatModel chatModel() {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                try {
                    JsonNode context = lastContext(request);
                    String operation = context.path("operation").asText();
                    String output;
                    if (operation.equals("EXTRACT_TODOS")) {
                        var drafts = new ArrayList<Map<String, Object>>();
                        for (var message : context.path("messages")) {
                            if (message.path("content").asText().contains("负责")) drafts.add(
                                Map.of(
                                    "title",
                                    "整理部署文档",
                                    "assigneeId",
                                    message.path("senderId").asText(),
                                    "sourceMessageIds",
                                    List.of(message.path("id").asText())
                                )
                            );
                        }
                        output = GroupJson.write(Map.of("drafts", drafts));
                    } else if (operation.equals("MERGE_SUMMARIES")) {
                        output = "讨论主题：部署安排。\n" + context.path("summaries").get(0).asText();
                    } else {
                        var messages = context.path("messages");
                        output = messages.isEmpty()
                            ? "没有新的讨论。"
                            : "讨论主题：部署安排。\n已确定的结论：请依据消息原文确认。\n" +
                            messages.get(0).path("content").asText() +
                            " [[M:" +
                            messages.get(0).path("id").asText() +
                            "]]";
                    }
                    return ChatResponse.builder().aiMessage(AiMessage.from(output)).build();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
    }

    @Bean
    public StreamingChatModel streamingChatModel() {
        return new StreamingChatModel() {
            @Override
            public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                try {
                    var last = request.messages().get(request.messages().size() - 1);
                    if (last instanceof ToolExecutionResultMessage result) {
                        JsonNode sources = GroupJson.MAPPER.readTree(result.text());
                        String output = sources.isArray() && !sources.isEmpty()
                            ? "群文件记载：" +
                            sources.get(0).path("excerpt").asText() +
                            " [[F:" +
                            sources.get(0).path("id").asText() +
                            "]]"
                            : "没有找到相关群文件。";
                        handler.onPartialResponse(output);
                        handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(output)).build());
                        return;
                    }
                    JsonNode context = lastContext(request);
                    String question = context.path("question").asText();
                    if (question.contains("文件") || question.contains("文档")) {
                        handler.onCompleteResponse(
                            ChatResponse.builder()
                                .aiMessage(
                                    AiMessage.from(
                                        ToolExecutionRequest.builder()
                                            .id(UUID.randomUUID().toString())
                                            .name("searchGroupFiles")
                                            .arguments("{\"query\":\"部署\"}")
                                            .build()
                                    )
                                )
                                .build()
                        );
                        return;
                    }
                    JsonNode messages = context.path("messages");
                    String output = messages.isEmpty()
                        ? "你好，我是本群的千言。可以帮你总结讨论、提取待办和检索群文件。"
                        : "根据本群消息：" +
                        messages.get(messages.size() - 1).path("content").asText() +
                        " [[M:" +
                        messages.get(messages.size() - 1).path("id").asText() +
                        "]]";
                    handler.onPartialResponse(output);
                    handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(output)).build());
                } catch (Exception e) {
                    handler.onError(e);
                }
            }
        };
    }

    private static JsonNode lastContext(ChatRequest request) throws Exception {
        for (int i = request.messages().size() - 1; i >= 0; i--) {
            if (request.messages().get(i) instanceof UserMessage user) return GroupJson.MAPPER.readTree(
                user.singleText()
            );
        }
        throw new IllegalStateException("Missing context");
    }
}
