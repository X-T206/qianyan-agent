package com.shanyangcode.infinitechatagent.tools;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.service.GroupFileReadingService.ReadingSession;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Public tools accept database IDs only; raw filesystem MCP tools are never offered to the model. */
public class GroupFileReadingTools {

    private final ReadingSession session;

    public GroupFileReadingTools(ReadingSession session) {
        this.session = session;
    }

    @Tool(
        "列出本群文件的名称、文件ID、当前版本和状态。已知文件名时先用此工具查ID；keyword为空表示全部，offset从0开始，按nextOffset翻页。"
    )
    public String listGroupFiles(
        @P("文件名包含的关键词；列全部时传空字符串") String keyword,
        @P("从0开始的偏移量") int offset
    ) {
        return result(() -> session.listFiles(keyword, offset));
    }

    @Tool(
        "通过只读Filesystem MCP阅读本群已就绪文件的原文，支持TXT、MD、PDF和DOCX解析文本。startLine从1开始，lineCount为1到120。返回行号、PDF页码和nextLine；truncated为true时尚未读完，不能声称已阅读全文。"
    )
    public String readGroupFile(
        @P("listGroupFiles或searchGroupFiles返回的真实文件ID，不是文件名或路径") String fileId,
        @P("本次起始行，从1开始；继续阅读时传nextLine") int startLine,
        @P("本次读取行数，1到120") int lineCount
    ) {
        return result(() -> session.readFile(fileId, startLine, lineCount));
    }

    @Tool(
        "通过只读Filesystem MCP读取2到4份本群文件用于比较，返回每份当前版本的原文、行号及nextLine，不自动生成结论。先listGroupFiles查明所有ID，再调用本工具；长文按nextLine继续readGroupFile后才能给出全文比较，分别引用每份文件。"
    )
    public String compareGroupFiles(
        @P("2到4个不同的本群真实文件ID") List<String> fileIds,
        @P("每份文件从第几行开始，首次传1") int startLine,
        @P("每份文件读取行数，1到120") int lineCount
    ) {
        return result(() -> session.compareFiles(fileIds, startLine, lineCount));
    }

    private static String result(Supplier<Object> action) {
        try {
            return GroupJson.write(action.get());
        } catch (BusinessException e) {
            return GroupJson.write(
                Map.of(
                    "status",
                    "error",
                    "message",
                    e.getMessage(),
                    "instruction",
                    "本次工具没有返回可用原文，不得猜测文件内容或绕过权限；可澄清文件名称或使用语义检索。"
                )
            );
        }
    }
}
