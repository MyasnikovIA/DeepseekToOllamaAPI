package ru.miacomsoft.api.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Утилита для постобработки кода, сгенерированного LLM.
 * Приводит SQL, PL/SQL и XML к стандартам BARS CODESTYLE.
 */
public final class CodeFormatter {

    // Паттерн для поиска объявлений числовых переменных: nID NUMBER := :nID; или nAGENT NUMBER := :pnAGENT;
    private static final Pattern DECLARE_NUM_PATTERN = Pattern.compile(
            "(?m)^(\\s*)(n[A-Z0-9_]+)\\s+([^:]+?)\\s*:=\\s*(:(?:pn|n)[A-Z0-9_]+);"
    );

    private CodeFormatter() {}

    /**
     * Главный метод форматирования.
     */
    public static String format(String text) {
        if (text == null || text.isEmpty()) return text;

        // 1. Применяем базовые отступы к XML-структуре
        String result = applyXmlIndentation(text);

        // 2. Выравниваем атрибуты в тегах cmpActionVar / cmpDataSetVar
        result = formatXmlTags(result);

        // 3. Форматируем содержимое CDATA
        Pattern cdataPattern = Pattern.compile("(?m)^([ \\t]*)(<!\\[CDATA\\[)([\\s\\S]*?)(\\]\\]>)");
        Matcher matcher = cdataPattern.matcher(result);
        StringBuffer sb = new StringBuffer();

        while (matcher.find()) {
            String indent = matcher.group(1);
            String open = matcher.group(2);
            String content = matcher.group(3);
            String close = matcher.group(4);

            int baseIndent = indent.length();
            String formattedContent = formatPlSql(content, baseIndent);

            if (formattedContent.isEmpty()) {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(indent + open + close));
            } else {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(indent + open + "\n" + formattedContent + "\n" + indent + close));
            }
        }
        matcher.appendTail(sb);

        return sb.toString();
    }

    // ============================================================
    //  XML INDENTATION
    // ============================================================
    private static String applyXmlIndentation(String text) {
        String[] lines = text.split("\\r?\\n", -1);
        List<String> formatted = new ArrayList<>();
        int depth = 0;
        boolean inCdata = false;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                formatted.add("");
                continue;
            }

            if (inCdata) {
                if (trimmed.equals("]]>")) {
                    inCdata = false;
                    formatted.add(" ".repeat(depth * 4) + trimmed);
                } else {
                    formatted.add(line);
                }
                continue;
            }

            if (trimmed.startsWith("</")) {
                depth = Math.max(0, depth - 1);
                formatted.add(" ".repeat(depth * 4) + trimmed);
            } else if (trimmed.startsWith("<![CDATA[")) {
                formatted.add(" ".repeat(depth * 4) + trimmed);
                inCdata = true;
            } else if (trimmed.startsWith("<") && !trimmed.endsWith("/>")) {
                formatted.add(" ".repeat(depth * 4) + trimmed);
                depth++;
            } else {
                formatted.add(" ".repeat(depth * 4) + trimmed);
            }
        }
        return String.join("\n", formatted);
    }

    // ============================================================
    //  XML TAGS FORMATTING
    // ============================================================
    private static String formatXmlTags(String text) {
        String[] lines = text.split("\\r?\\n", -1);
        List<Integer> tagIndices = new ArrayList<>();

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.startsWith("<cmpActionVar") || trimmed.startsWith("<cmpDataSetVar")) {
                tagIndices.add(i);
            }
        }

        if (tagIndices.isEmpty()) return text;

        int maxName = 0, maxSrc = 0, maxSrctype = 0, maxPut = 0;
        for (int idx : tagIndices) {
            String l = lines[idx];
            maxName = Math.max(maxName, ("name=\"" + extractAttr(l, "name") + "\"").length());
            maxSrc = Math.max(maxSrc, ("src=\"" + extractAttr(l, "src") + "\"").length());
            maxSrctype = Math.max(maxSrctype, ("srctype=\"" + extractAttr(l, "srctype") + "\"").length());
            String p = extractAttr(l, "put");
            if (!p.isEmpty()) maxPut = Math.max(maxPut, ("put=\"" + p + "\"").length());
        }

        for (int idx : tagIndices) {
            String line = lines[idx];
            String indent = line.substring(0, line.indexOf('<'));
            String tagName = line.trim().startsWith("<cmpActionVar") ? "cmpActionVar" : "cmpDataSetVar";

            StringBuilder sb = new StringBuilder();
            sb.append(indent).append("<").append(tagName).append(" ");

            String nameStr = "name=\"" + extractAttr(line, "name") + "\"";
            sb.append(nameStr);
            sb.append(" ".repeat(Math.max(1, maxName - nameStr.length() + 1)));

            String srcStr = "src=\"" + extractAttr(line, "src") + "\"";
            sb.append(srcStr);
            sb.append(" ".repeat(Math.max(1, maxSrc - srcStr.length() + 1)));

            String srctypeStr = "srctype=\"" + extractAttr(line, "srctype") + "\"";
            sb.append(srctypeStr);

            String put = extractAttr(line, "put");
            String len = extractAttr(line, "len");

            if (!put.isEmpty() || !len.isEmpty()) {
                sb.append(" ".repeat(Math.max(1, maxSrctype - srctypeStr.length() + 1)));
                if (!put.isEmpty()) {
                    String putStr = "put=\"" + put + "\"";
                    sb.append(putStr);
                    if (!len.isEmpty()) {
                        sb.append(" ".repeat(Math.max(1, maxPut - putStr.length() + 1)));
                    }
                }
            }

            if (!len.isEmpty()) {
                sb.append("len=\"").append(len).append("\"");
            }

            // Удаляем лишние пробелы перед закрывающим тегом
            while (sb.length() > 0 && sb.charAt(sb.length() - 1) == ' ') {
                sb.setLength(sb.length() - 1);
            }
            sb.append("/>");
            lines[idx] = sb.toString();
        }

        return String.join("\n", lines);
    }

    private static String extractAttr(String line, String attrName) {
        Matcher m = Pattern.compile(attrName + "=\"([^\"]*)\"").matcher(line);
        return m.find() ? m.group(1) : "";
    }

    // ============================================================
    //  PL/SQL FORMATTING
    // ============================================================
    private static String formatPlSql(String sql, int baseIndent) {
        if (sql == null || sql.trim().isEmpty()) return "";

        String result = sql.trim();

        // 1. Автоматическая обёртка в to_number()
        Matcher numMatcher = DECLARE_NUM_PATTERN.matcher(result);
        StringBuffer sb = new StringBuffer();
        while (numMatcher.find()) {
            String indent = numMatcher.group(1);
            String varName = numMatcher.group(2);
            String type = numMatcher.group(3);
            String param = numMatcher.group(4);

            // Проверяем, не обёрнуто ли уже
            if (!param.toLowerCase().contains("to_number")) {
                String replacement = indent + varName + " " + type + " := to_number(" + param + ");";
                numMatcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            } else {
                numMatcher.appendReplacement(sb, Matcher.quoteReplacement(numMatcher.group(0)));
            }
        }
        numMatcher.appendTail(sb);
        result = sb.toString();

        // 2. Переименование локальных переменных в declare (pnLPU -> nLPU)
        Pattern declareBlockPattern = Pattern.compile("(?s)(declare)(.*?)(begin)");
        Matcher declareMatcher = declareBlockPattern.matcher(result);
        sb = new StringBuffer();
        while (declareMatcher.find()) {
            String declareStr = declareMatcher.group(1);
            String body = declareMatcher.group(2);
            String beginStr = declareMatcher.group(3);

            body = body.replaceAll("\\bpn([A-Z0-9_]+)\\b", "n$1");
            body = body.replaceAll("\\bps([A-Z0-9_]+)\\b", "s$1");
            body = body.replaceAll("\\bpd([A-Z0-9_]+)\\b", "d$1");
            body = body.replaceAll("\\bpt([A-Z0-9_]+)\\b", "t$1");

            declareMatcher.appendReplacement(sb, Matcher.quoteReplacement(declareStr + body + beginStr));
        }
        declareMatcher.appendTail(sb);
        result = sb.toString();

        // 3. Базовые отступы
        result = applyBasicIndentation(result, baseIndent);

        return result;
    }

    private static String applyBasicIndentation(String text, int baseIndent) {
        String[] lines = text.split("\\r?\\n", -1);
        int indentLevel = 0;
        List<String> formatted = new ArrayList<>();

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                formatted.add("");
                continue;
            }

            String lower = trimmed.toLowerCase();

            if (lower.startsWith("end ") || lower.startsWith("end;") || lower.startsWith("exception")
                    || lower.startsWith("else") || lower.startsWith("when ")) {
                indentLevel = Math.max(0, indentLevel - 1);
            }

            int spaces = baseIndent + (indentLevel * 2);
            formatted.add(" ".repeat(spaces) + trimmed);

            if (lower.startsWith("begin") || lower.startsWith("declare")
                    || lower.startsWith("if ") || lower.startsWith("loop")
                    || lower.startsWith("exception") || lower.startsWith("else")
                    || lower.startsWith("when ")) {
                indentLevel++;
            }
            if (lower.endsWith(" then") || lower.endsWith(" loop") || lower.endsWith(" is")) {
                indentLevel++;
            }
        }
        return String.join("\n", formatted);
    }
}