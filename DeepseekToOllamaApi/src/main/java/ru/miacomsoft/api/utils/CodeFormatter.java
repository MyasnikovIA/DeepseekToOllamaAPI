package ru.miacomsoft.api.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Консервативная постобработка кода LLM.
 *
 * Делает только:
 *   1. Автоматически добавляет <![CDATA[ ... ]]> в:
 *      - <cmpAction>, <cmpDataSet>, <cmpScript>
 *      - <component cmptype="Action">, <component cmptype="DataSet">, <component cmptype="Script">
 *      если их там нет.
 *   2. Выравнивает атрибуты в <cmpActionVar> / <cmpDataSetVar> по вертикали.
 *   3. Разбивает однострочные вызовы функций с => на многострочные с выравниванием.
 *
 * НЕ трогает:
 *   - структуру XML (отступы тегов),
 *   - JS/SQL внутри существующих CDATA,
 *   - длину строк.
 */
public final class CodeFormatter {

    private static final Pattern FUNC_CALL_PATTERN = Pattern.compile(
            "^(\\s*)([A-Z][A-Z0-9_]*\\.[A-Z][A-Z0-9_]*)\\(([^\\n)]*=>[^\\n)]*)\\);?\\s*$"
    );

    private CodeFormatter() {}

    public static String format(String text) {
        if (text == null || text.isEmpty()) return text;
        String result = text;
        result = addMissingCdata(result);
        result = formatXmlTags(result);
        result = fixPlSqlCalls(result);
        return result;
    }

    // ============================================================
    //  1. ДОБАВЛЕНИЕ CDATA В ТЕГИ, ГДЕ ЕЁ НЕТ
    // ============================================================
    private static String addMissingCdata(String text) {
        text = addCdataForTag(text, "cmpAction", "cmpActionVar");
        text = addCdataForTag(text, "cmpDataSet", "cmpDataSetVar");
        text = addCdataForTag(text, "cmpScript", null);
        text = addCdataForComponent(text, "Action",  "cmpActionVar");
        text = addCdataForComponent(text, "DataSet", "cmpDataSetVar");
        text = addCdataForComponent(text, "Script",  null);
        return text;
    }

    private static String addCdataForTag(String text, String tagName, String varTagName) {
        Pattern p = Pattern.compile(
                "(<" + tagName + "\\b[^>]*>)([\\s\\S]*?)(</" + tagName + ">)",
                Pattern.CASE_INSENSITIVE);
        return addCdataImpl(text, p, varTagName);
    }

    private static String addCdataForComponent(String text, String cmptype, String varTagName) {
        Pattern p = Pattern.compile(
                "(<component\\b[^>]*\\bcmptype\\s*=\\s*['\"]" + cmptype + "['\"][^>]*>)"
                        + "([\\s\\S]*?)(</component>)",
                Pattern.CASE_INSENSITIVE);
        return addCdataImpl(text, p, varTagName);
    }

    private static String addCdataImpl(String text, Pattern p, String varTagName) {
        Matcher m = p.matcher(text);
        StringBuffer sb = new StringBuffer();

        while (m.find()) {
            String open    = m.group(1);
            String content = m.group(2);
            String close   = m.group(3);

            if (content.contains("<![CDATA[")) {
                m.appendReplacement(sb, Matcher.quoteReplacement(open + content + close));
                continue;
            }

            int pos = m.start();
            while (pos > 0 && text.charAt(pos - 1) != '\n') pos--;
            int openIndent = 0;
            while (pos < text.length() && text.charAt(pos) == ' ') { openIndent++; pos++; }

            int varIdx = varTagName != null ? content.indexOf("<" + varTagName) : -1;
            String codePart = varIdx >= 0 ? content.substring(0, varIdx) : content;
            String varsPart = varIdx >= 0 ? content.substring(varIdx) : "";

            String trimmedCode = codePart.strip();
            if (trimmedCode.isEmpty()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(open + content + close));
                continue;
            }

            String[] codeLines = trimmedCode.split("\\r?\\n", -1);
            int minIndent = Integer.MAX_VALUE;
            for (String s : codeLines) {
                if (s.trim().isEmpty()) continue;
                int lead = 0;
                while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                minIndent = Math.min(minIndent, lead);
            }
            if (minIndent == Integer.MAX_VALUE) minIndent = 0;

            int cdataIndent = openIndent + 4;
            int adjust = cdataIndent - minIndent;

            StringBuilder newContent = new StringBuilder();
            newContent.append("\n").append(" ".repeat(cdataIndent)).append("<![CDATA[\n");

            for (String s : codeLines) {
                if (s.trim().isEmpty()) {
                    newContent.append("\n");
                } else {
                    int lead = 0;
                    while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                    String stripped = s.substring(lead);
                    int newLead = Math.max(cdataIndent, lead + adjust);
                    newContent.append(" ".repeat(newLead)).append(stripped).append("\n");
                }
            }

            newContent.append(" ".repeat(cdataIndent)).append("]]>");

            if (!varsPart.isEmpty()) {
                String varsTrimmed = varsPart.strip();
                if (!varsTrimmed.isEmpty()) {
                    String[] varLines = varsTrimmed.split("\\r?\\n", -1);
                    int varMinIndent = Integer.MAX_VALUE;
                    for (String s : varLines) {
                        if (s.trim().isEmpty()) continue;
                        int lead = 0;
                        while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                        varMinIndent = Math.min(varMinIndent, lead);
                    }
                    if (varMinIndent == Integer.MAX_VALUE) varMinIndent = 0;
                    int varAdjust = cdataIndent - varMinIndent;

                    for (String s : varLines) {
                        if (s.trim().isEmpty()) continue;
                        int lead = 0;
                        while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                        String stripped = s.substring(lead);
                        int newLead = Math.max(cdataIndent, lead + varAdjust);
                        newContent.append("\n").append(" ".repeat(newLead)).append(stripped);
                    }
                }
            }

            newContent.append("\n").append(" ".repeat(openIndent));

            m.appendReplacement(sb, Matcher.quoteReplacement(open + newContent.toString() + close));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ============================================================
    //  2. ВЫРАВНИВАНИЕ АТРИБУТОВ В <cmpActionVar> / <cmpDataSetVar>
    // ============================================================
    private static String formatXmlTags(String text) {
        String[] lines = text.split("\\r?\\n", -1);
        List<Integer> tagIndices = new ArrayList<>();

        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.startsWith("<cmpActionVar") || t.startsWith("<cmpDataSetVar")) {
                tagIndices.add(i);
            }
        }
        if (tagIndices.isEmpty()) return text;

        int maxName = 0, maxSrc = 0, maxSrctype = 0, maxPut = 0;
        for (int idx : tagIndices) {
            String l = lines[idx];
            maxName    = Math.max(maxName,    ("name=\""    + extractAttr(l, "name")    + "\"").length());
            maxSrc     = Math.max(maxSrc,     ("src=\""     + extractAttr(l, "src")     + "\"").length());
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
            sb.append(" ".repeat(Math.max(1, maxName - nameStr.length() + 2)));

            String srcStr = "src=\"" + extractAttr(line, "src") + "\"";
            sb.append(srcStr);
            sb.append(" ".repeat(Math.max(1, maxSrc - srcStr.length() + 2)));

            String srctypeStr = "srctype=\"" + extractAttr(line, "srctype") + "\"";
            sb.append(srctypeStr);

            String put = extractAttr(line, "put");
            String len = extractAttr(line, "len");

            if (!put.isEmpty()) {
                sb.append(" ".repeat(Math.max(1, maxSrctype - srctypeStr.length() + 2)));
                String putStr = "put=\"" + put + "\"";
                sb.append(putStr);
            }
            if (!len.isEmpty()) {
                if (put.isEmpty()) {
                    sb.append(" ".repeat(Math.max(1, maxSrctype - srctypeStr.length() + 2)));
                } else {
                    sb.append(" ".repeat(Math.max(1, maxPut - ("put=\"" + put + "\"").length() + 2)));
                }
                sb.append("len=\"").append(len).append("\"");
            }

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
    //  3. РАЗБИЕНИЕ ВЫЗОВОВ ФУНКЦИЙ С ИМЕНОВАННЫМИ ПАРАМЕТРАМИ
    // ============================================================
    private static String fixPlSqlCalls(String text) {
        String[] lines = text.split("\\r?\\n", -1);
        List<String> result = new ArrayList<>();

        for (String line : lines) {
            Matcher m = FUNC_CALL_PATTERN.matcher(line);
            if (!m.matches()) {
                result.add(line);
                continue;
            }

            String indent = m.group(1);
            String funcName = m.group(2);
            String params = m.group(3);

            List<String> parts = splitParams(params);
            if (parts.size() < 2) {
                result.add(line);
                continue;
            }

            String[] keys = new String[parts.size()];
            String[] vals = new String[parts.size()];
            int maxKey = 0;
            boolean valid = true;
            for (int i = 0; i < parts.size(); i++) {
                String p = parts.get(i).trim();
                int arrow = p.indexOf("=>");
                if (arrow < 0) { valid = false; break; }
                keys[i] = p.substring(0, arrow).trim();
                vals[i] = p.substring(arrow + 2).trim();
                maxKey = Math.max(maxKey, keys[i].length());
            }
            if (!valid) { result.add(line); continue; }

            String prefix = indent + funcName + "(";
            String contIndent = " ".repeat(prefix.length());

            for (int i = 0; i < parts.size(); i++) {
                String pad = " ".repeat(maxKey - keys[i].length() + 1);
                String ending = (i < parts.size() - 1) ? "," : ");";
                if (i == 0) {
                    result.add(prefix + keys[i] + pad + "=> " + vals[i] + ending);
                } else {
                    result.add(contIndent + keys[i] + pad + "=> " + vals[i] + ending);
                }
            }
        }
        return String.join("\n", result);
    }

    private static List<String> splitParams(String params) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        boolean inStr = false;
        char strChar = 0;

        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (inStr) {
                cur.append(c);
                if (c == strChar) inStr = false;
                continue;
            }
            if (c == '\'' || c == '"') {
                inStr = true;
                strChar = c;
                cur.append(c);
            } else if (c == '(') {
                depth++; cur.append(c);
            } else if (c == ')') {
                depth--; cur.append(c);
            } else if (c == ',' && depth == 0) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}