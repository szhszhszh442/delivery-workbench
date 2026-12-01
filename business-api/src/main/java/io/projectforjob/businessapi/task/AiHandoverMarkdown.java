package io.projectforjob.businessapi.task;

import java.util.List;
import java.util.Map;
import java.util.Set;

import io.projectforjob.businessapi.task.AiData.NoteContent;
import io.projectforjob.businessapi.task.AiData.SourceRow;

final class AiHandoverMarkdown {

    private static final Map<String, String> SECTION_TITLES = Map.of(
            "GOAL", "任务目标", "DECISIONS", "已知决定", "PROGRESS", "当前进展", "BLOCKERS", "阻碍", "QUESTIONS", "待确认事项");
    private static final Map<String, String> BASIS_LABELS = Map.of(
            "RECORD", "正式记录", "STATEMENT", "成员陈述", "INFERENCE", "推断");

    private AiHandoverMarkdown() {}

    static String render(NoteContent note, List<SourceRow> sources) {
        var markdown = new StringBuilder("# ").append(inline(note.title())).append('\n');
        for (var section : note.sections()) {
            markdown.append("\n## ").append(SECTION_TITLES.get(section.type())).append("\n\n");
            if (section.points().isEmpty()) {
                markdown.append("暂无可核对的材料。\n");
            }
            for (var point : section.points()) {
                markdown.append("- 【").append(BASIS_LABELS.get(point.basis())).append("】").append(inline(point.text()));
                if (!point.sourceRefs().isEmpty()) {
                    markdown.append(" 〔").append(String.join("、", point.sourceRefs())).append("〕");
                }
                markdown.append('\n');
            }
        }
        var references = Set.copyOf(note.sourceRefs());
        if (!references.isEmpty()) {
            markdown.append("\n## 来源索引\n\n");
            for (var source : sources) {
                if (!references.contains(source.ref())) {
                    continue;
                }
                var label = switch (source.type()) {
                    case "TASK" -> "任务版本";
                    case "COMMENT" -> "评论修订";
                    case "ACTIVITY" -> "任务活动";
                    default -> "文档修订";
                };
                markdown.append("- 〔").append(source.ref()).append("〕").append(inline(source.title()))
                        .append("（").append(label).append(' ').append(source.version()).append("）\n");
            }
        }
        return markdown.toString();
    }

    private static String inline(String text) {
        return text.replaceAll("[\\r\\n\\u2028\\u2029]+", " ")
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\\", "\\\\").replace("`", "\\`").replace("[", "\\[").replace("]", "\\]");
    }
}
