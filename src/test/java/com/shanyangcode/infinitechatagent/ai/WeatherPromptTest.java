package com.shanyangcode.infinitechatagent.ai;

import dev.langchain4j.model.input.PromptTemplate;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class WeatherPromptTest {

    @Test
    void resolvesTheCurrentDateOnEveryInvocationInsteadOfUsingATrainingDate() throws Exception {
        try (var input = getClass().getResourceAsStream("/system-prompt/chat-bot.txt")) {
            assertThat(input).isNotNull();
            String template = new String(input.readAllBytes(), StandardCharsets.UTF_8);

            String prompt = PromptTemplate.from(template).apply(java.util.Map.of()).text();

            assertThat(prompt).contains("当前系统日期：" + LocalDate.now(), "getCurrentTimeInShanghai")
                    .doesNotContain("{{current_date}}", "如天气、问候");
            assertThat(prompt).contains("先调用", "核对目标日期", "至少换另一个联网搜索工具重试一次", "必须重新调用工具");
        }
    }
}
