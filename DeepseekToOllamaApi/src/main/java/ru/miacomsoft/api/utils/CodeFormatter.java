package ru.miacomsoft.api.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Консервативная постобработка кода LLM.
 *
 * Порядок применения:
 *   0. reindentXml       — переиндексация XML-структуры вне CDATA.
 *   1. addMissingCdata   — оборачивает код в <![CDATA[ … ]]>; дочерние Var-теги
 *                          остаются снаружи.
 *   2. formatJsInCdata   — применяет JS-правила к содержимому
 *                          <component cmptype="Script"> и <cmpScript>.
 *   3. formatXmlTags     — выравнивает атрибуты Var-тегов по колонкам.
 *   4. fixPlSqlCalls     — разбивает многострочные вызовы PL/SQL по `=>`.
 */
public final class CodeFormatter {

    private static final Pattern FUNC_CALL_PATTERN = Pattern.compile(
            "^(\\s*)([A-Z][A-Z0-9_]*\\.[A-Z][A-Z0-9_]*)\\(([^\\n)]*=>[^\\n)]*)\\);?\\s*$"
    );

    private static final Pattern ACTION_VAR_START = Pattern.compile(
            "<(?:cmpActionVar\\b|component\\b[^>]*\\bcmptype\\s*=\\s*['\"]ActionVar['\"])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DATASET_VAR_START = Pattern.compile(
            "<(?:cmpDataSetVar\\b|component\\b[^>]*\\bcmptype\\s*=\\s*['\"]DataSetVar['\"])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COMPONENT_VAR_TAG = Pattern.compile(
            "<component\\b[^>]*\\bcmptype\\s*=\\s*['\"](?:ActionVar|DataSetVar)['\"]",
            Pattern.CASE_INSENSITIVE);

    /** <component cmptype="Script"> … <![CDATA[ … ]]> … </component> */
    private static final Pattern SCRIPT_COMPONENT_PATTERN = Pattern.compile(
            "(<component\\b[^>]*\\bcmptype\\s*=\\s*['\"]Script['\"][^>]*>)"
                    + "(\\s*<!\\[CDATA\\[)([\\s\\S]*?)(\\]\\]>\\s*</component>)",
            Pattern.CASE_INSENSITIVE);

    /** <cmpScript> … <![CDATA[ … ]]> … </cmpScript> */
    private static final Pattern CMP_SCRIPT_PATTERN = Pattern.compile(
            "(<cmpScript\\b[^>]*>)"
                    + "(\\s*<!\\[CDATA\\[)([\\s\\S]*?)(\\]\\]>\\s*</cmpScript>)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern IF_NO_BRACE_PATTERN = Pattern.compile(
            "(?m)^([ \\t]*)if\\s*\\((.+)\\)[ \\t]*(?!\\{)([^{;\\n]+);[ \\t]*$");

    private static final Pattern FORM_FUNC_ASSIGN = Pattern.compile(
            "\\bForm\\.\\w+\\s*=\\s*function\\s*\\([^)]*\\)\\s*\\{");

    private CodeFormatter() {}

    public static String format(String text) {
        if (text == null || text.isEmpty()) return text;
        String result = text;
        result = reindentXml(result);
        result = addMissingCdata(result);
        result = formatJsInCdata(result);
        result = formatXmlTags(result);
        result = fixPlSqlCalls(result);
        return result;
    }

    // ============================================================
    //  0. REINDENT XML STRUCTURE
    // ============================================================
    private static String reindentXml(String text) {
        String[] lines = text.split("\r?\n", -1);
        StringBuilder out = new StringBuilder();
        int depth = 0;
        boolean inCdata = false;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.strip();
            boolean last = (i == lines.length - 1);

            if (trimmed.isEmpty()) {
                if (!last) out.append("\n");
                continue;
            }
            if (inCdata) {
                if (trimmed.startsWith("]]>")) {
                    inCdata = false;
                    out.append(" ".repeat(Math.max(0, depth - 1) * 4)).append("]]>");
                    if (!last) out.append("\n");
                    continue;
                }
                out.append(line);
                if (!last) out.append("\n");
                continue;
            }
            if (trimmed.startsWith("<![CDATA[")) {
                out.append(" ".repeat(depth * 4)).append(trimmed);
                if (!last) out.append("\n");
                if (trimmed.indexOf("]]>", 9) < 0) inCdata = true;
                continue;
            }
            if (trimmed.startsWith("<")) {
                boolean closing     = trimmed.startsWith("</");
                boolean selfClosing = trimmed.endsWith("/>")
                        || trimmed.endsWith("-->")
                        || trimmed.startsWith("<!--")
                        || trimmed.startsWith("<?");

                if (closing) depth = Math.max(0, depth - 1);
                out.append(" ".repeat(depth * 4)).append(trimmed);
                if (!last) out.append("\n");
                if (!closing && !selfClosing && hasUnclosedOpenTag(trimmed)) depth++;
            } else {
                out.append(line);
                if (!last) out.append("\n");
            }
        }
        return out.toString();
    }

    private static boolean hasUnclosedOpenTag(String line) {
        int lt = line.indexOf('<');
        if (lt < 0) return false;
        if (lt + 1 >= line.length()) return false;
        if (line.charAt(lt + 1) == '/') return false;
        if (line.startsWith("<!--", lt)) return false;

        int nameStart = lt + 1;
        int nameEnd = nameStart;
        while (nameEnd < line.length()) {
            char c = line.charAt(nameEnd);
            if (Character.isWhitespace(c) || c == '>' || c == '/') break;
            nameEnd++;
        }
        if (nameEnd == nameStart) return false;
        String tagName = line.substring(nameStart, nameEnd);

        int gt = line.indexOf('>', nameEnd);
        if (gt < 0) return true;
        if (gt > 0 && line.charAt(gt - 1) == '/') return false;

        return !line.contains("</" + tagName);
    }

    // ============================================================
    //  1. ДОБАВЛЕНИЕ CDATA
    // ============================================================
    private static String addMissingCdata(String text) {
        text = addCdataForTag(text, "cmpAction",  ACTION_VAR_START);
        text = addCdataForTag(text, "cmpDataSet", DATASET_VAR_START);
        text = addCdataForTag(text, "cmpScript",  null);
        text = addCdataForComponent(text, "Action",  ACTION_VAR_START);
        text = addCdataForComponent(text, "DataSet", DATASET_VAR_START);
        text = addCdataForComponent(text, "Script",  null);
        return text;
    }

    private static String addCdataForTag(String text, String tagName, Pattern varTagPattern) {
        Pattern p = Pattern.compile(
                "(<" + tagName + "\\b[^>]*>)([\\s\\S]*?)(</" + tagName + ">)",
                Pattern.CASE_INSENSITIVE);
        return addCdataImpl(text, p, varTagPattern);
    }

    private static String addCdataForComponent(String text, String cmptype, Pattern varTagPattern) {
        Pattern p = Pattern.compile(
                "(<component\\b[^>]*\\bcmptype\\s*=\\s*['\"]" + cmptype + "['\"][^>]*>)"
                        + "([\\s\\S]*?)(</component>)",
                Pattern.CASE_INSENSITIVE);
        return addCdataImpl(text, p, varTagPattern);
    }

    private static String addCdataImpl(String text, Pattern p, Pattern varTagPattern) {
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

            int varIdx = -1;
            if (varTagPattern != null) {
                Matcher vm = varTagPattern.matcher(content);
                if (vm.find()) {
                    int back = vm.start();
                    while (back > 0 && content.charAt(back - 1) != '\n') back--;
                    varIdx = back;
                }
            }
            String codePart = varIdx >= 0 ? content.substring(0, varIdx) : content;
            String varsPart = varIdx >= 0 ? content.substring(varIdx) : "";

            boolean hasCode = false;
            for (String s : codePart.split("\\r?\\n", -1)) {
                if (!s.trim().isEmpty()) { hasCode = true; break; }
            }
            if (!hasCode) {
                m.appendReplacement(sb, Matcher.quoteReplacement(open + content + close));
                continue;
            }

            int cdataIndent = openIndent + 4;

            String[] codeLines = codePart.split("\\r?\\n", -1);
            int minIndent = Integer.MAX_VALUE;
            for (String s : codeLines) {
                if (s.trim().isEmpty()) continue;
                int lead = 0;
                while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                minIndent = Math.min(minIndent, lead);
            }
            if (minIndent == Integer.MAX_VALUE) minIndent = 0;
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
            newContent.append(" ".repeat(openIndent)).append("]]>");

            if (!varsPart.isEmpty()) {
                String[] varLines = varsPart.split("\\r?\\n", -1);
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

            newContent.append("\n").append(" ".repeat(openIndent));

            m.appendReplacement(sb, Matcher.quoteReplacement(open + newContent.toString() + close));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ============================================================
    //  2. JS FORMATTING ВНУТРИ SCRIPT-CDATA
    // ============================================================
    private static String formatJsInCdata(String text) {
        text = formatJsInBlocks(text, SCRIPT_COMPONENT_PATTERN);
        text = formatJsInBlocks(text, CMP_SCRIPT_PATTERN);
        return text;
    }

    private static String formatJsInBlocks(String text, Pattern p) {
        Matcher m = p.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String formatted = formatJs(m.group(3));
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    m.group(1) + m.group(2) + formatted + m.group(4)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String formatJs(String code) {
        if (code == null || code.isEmpty()) return code;

        // 1. function(...)\n{  →  function(...) {
        code = code.replaceAll(
                "(?m)(function\\s*\\([^)]*\\))\\s*\\n[ \\t]*\\{", "$1 {");

        // 2. if( while( for( switch(  →  if ( ...
        code = code.replaceAll("\\b(if|while|for|switch)\\(", "$1 (");

        // 3. Пробел после запятой (вне строк)
        code = addCommaSpaces(code);

        // 4. Строгое сравнение: == → ===, != → !==
        code = code.replaceAll("(?<![=!<>])\\s*==\\s*(?!=)", " === ");
        code = code.replaceAll("(?<![=!<>])\\s*!=\\s*(?!=)", " !== ");

        // 5. + (унарный) для числового сравнения функций
        code = code.replaceAll(
                "(?<![+\\w])((?:getVar|parseInt|parseFloat)\\s*\\([^)]*\\))"
                        + "\\s*===\\s*(\\d+(?:\\.\\d+)?)\\b",
                "+$1 === $2");

        // 6. Обернуть однострочный if без { } в блок
        code = wrapSingleStatementIf(code);

        // 7. ; после закрывающей } тела Form.X = function () { … }
        code = addSemicolonAfterFunctions(code);

        return code;
    }

    private static String addCommaSpaces(String code) {
        StringBuilder out = new StringBuilder(code.length() + 16);
        boolean inStr = false;
        char strChar = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (inStr) {
                out.append(c);
                if (c == strChar && (i == 0 || code.charAt(i - 1) != '\\')) inStr = false;
            } else if (c == '\'' || c == '"') {
                inStr = true;
                strChar = c;
                out.append(c);
            } else if (c == ',') {
                out.append(c);
                if (i + 1 < code.length()) {
                    char n = code.charAt(i + 1);
                    if (!Character.isWhitespace(n) && n != ')' && n != ']' && n != '}') {
                        out.append(' ');
                    }
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String wrapSingleStatementIf(String code) {
        String[] lines = code.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            sb.append(tryWrapIf(lines[i]));
            if (i < lines.length - 1) sb.append("\n");
        }
        return sb.toString();
    }

    private static String tryWrapIf(String line) {
        String trimmed = line.stripLeading();
        String indent  = line.substring(0, line.length() - trimmed.length());

        if (!trimmed.startsWith("if ") && !trimmed.startsWith("if(")) return line;

        int ifIdx = trimmed.indexOf("if");
        int parenStart = trimmed.indexOf('(', ifIdx);
        if (parenStart < 0) return line;

        int depth = 0;
        int parenEnd = -1;
        boolean inStr = false;
        char strChar = 0;
        for (int i = parenStart; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (inStr) {
                if (c == strChar && (i == 0 || trimmed.charAt(i - 1) != '\\')) inStr = false;
                continue;
            }
            if (c == '\'' || c == '"') { inStr = true; strChar = c; continue; }
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) { parenEnd = i; break; }
            }
        }
        if (parenEnd < 0) return line;

        String cond  = trimmed.substring(parenStart + 1, parenEnd);
        String after = trimmed.substring(parenEnd + 1).trim();
        if (after.isEmpty() || after.startsWith("{")) return line;
        if (!after.endsWith(";")) return line;

        String stmt = after.substring(0, after.length() - 1).trim();
        if (stmt.isEmpty()) return line;

        String innerIndent = indent + "    ";
        return indent + "if (" + cond + ") {\n"
                + innerIndent + stmt + ";\n"
                + indent + "}";
    }

    private static String addSemicolonAfterFunctions(String code) {
        String[] lines = code.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        boolean inFn = false;
        int fnStartDepth = 0;

        for (int i = 0; i < lines.length; i++) {
            String line    = lines[i];
            String trimmed = line.trim();

            if (!inFn && FORM_FUNC_ASSIGN.matcher(trimmed).find()) {
                inFn = true;
                fnStartDepth = depth;
            }

            int[] d = new int[] { depth };
            countBraces(trimmed, d);
            depth = d[0];

            if (inFn && depth == fnStartDepth
                    && trimmed.startsWith("}")
                    && !trimmed.startsWith("};")) {
                int bracePos = line.lastIndexOf('}');
                if (bracePos >= 0) {
                    line = line.substring(0, bracePos + 1) + ";" + line.substring(bracePos + 1);
                }
                inFn = false;
            }

            sb.append(line);
            if (i < lines.length - 1) sb.append("\n");
        }
        return sb.toString();
    }

    private static void countBraces(String line, int[] depth) {
        boolean inStr = false;
        char strChar = 0;
        for (int j = 0; j < line.length(); j++) {
            char c = line.charAt(j);
            if (inStr) {
                if (c == strChar && (j == 0 || line.charAt(j - 1) != '\\')) inStr = false;
                continue;
            }
            if (c == '\'' || c == '"') { inStr = true; strChar = c; continue; }
            if (c == '{') depth[0]++;
            else if (c == '}') depth[0]--;
        }
    }

    // ============================================================
    //  3. ВЫРАВНИВАНИЕ АТРИБУТОВ В VAR-ТЕГАХ
    // ============================================================
    private static String formatXmlTags(String text) {
        String[] lines = text.split("\r?\n", -1);

        List<Integer> cmpIdx  = new ArrayList<>();
        List<Integer> compIdx = new ArrayList<>();

        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.startsWith("<cmpActionVar") || t.startsWith("<cmpDataSetVar")) {
                cmpIdx.add(i);
            } else if (t.startsWith("<component") && COMPONENT_VAR_TAG.matcher(t).find()) {
                compIdx.add(i);
            }
        }

        reformatGroup(lines, cmpIdx, true);
        reformatGroup(lines, compIdx, false);

        return String.join("\n", lines);
    }

    private static void reformatGroup(String[] lines, List<Integer> indices, boolean cmpForm) {
        if (indices.isEmpty()) return;

        int maxName = 0, maxSrc = 0, maxSrctype = 0;
        int maxSrctypeWithPut = 0, maxPut = 0;

        for (int idx : indices) {
            String l = lines[idx];
            maxName    = Math.max(maxName,    attrLen(l, "name"));
            maxSrc     = Math.max(maxSrc,     attrLen(l, "src"));
            int stLen  = attrLen(l, "srctype");
            maxSrctype = Math.max(maxSrctype, stLen);
            if (hasAttr(l, "put")) {
                maxSrctypeWithPut = Math.max(maxSrctypeWithPut, stLen);
                maxPut = Math.max(maxPut, attrLen(l, "put"));
            }
        }

        for (int idx : indices) {
            String line     = lines[idx];
            String trimmed  = line.stripLeading();
            String indent   = line.substring(0, line.length() - trimmed.length());

            String prefix;
            if (cmpForm) {
                prefix = trimmed.startsWith("<cmpActionVar")
                        ? "<cmpActionVar " : "<cmpDataSetVar ";
            } else {
                String cmptype = extractAttr(trimmed, "cmptype");
                prefix = "<component cmptype=\"" + cmptype + "\" ";
            }

            StringBuilder sb = new StringBuilder(indent).append(prefix);

            String nameAttr = "name=\"" + extractAttr(trimmed, "name") + "\"";
            sb.append(nameAttr).append(pad(maxName, nameAttr.length()));

            String srcAttr = "src=\"" + extractAttr(trimmed, "src") + "\"";
            sb.append(srcAttr).append(pad(maxSrc, srcAttr.length()));

            String srctypeAttr = "srctype=\"" + extractAttr(trimmed, "srctype") + "\"";
            sb.append(srctypeAttr);

            boolean hasPut = hasAttr(trimmed, "put");
            boolean hasLen = hasAttr(trimmed, "len");
            boolean hasGet = hasAttr(trimmed, "get");

            if (hasPut) {
                int col = maxSrctypeWithPut > 0 ? maxSrctypeWithPut : maxSrctype;
                sb.append(pad(col, srctypeAttr.length()));
                String putAttr = "put=\"" + extractAttr(trimmed, "put") + "\"";
                sb.append(putAttr);
                if (hasLen) {
                    sb.append(pad(maxPut, putAttr.length()));
                    sb.append("len=\"").append(extractAttr(trimmed, "len")).append("\"");
                }
            } else if (hasLen) {
                sb.append(pad(maxSrctype, srctypeAttr.length()));
                sb.append("len=\"").append(extractAttr(trimmed, "len")).append("\"");
            }

            if (hasGet) {
                sb.append(" get=\"").append(extractAttr(trimmed, "get")).append("\"");
            }

            sb.append("/>");
            lines[idx] = sb.toString();
        }
    }

    private static int attrLen(String line, String attrName) {
        return (attrName + "=\"" + extractAttr(line, attrName) + "\"").length();
    }

    private static boolean hasAttr(String line, String attrName) {
        return Pattern.compile("\\b" + attrName + "\\s*=").matcher(line).find();
    }

    private static String pad(int max, int actual) {
        return " ".repeat(Math.max(1, max - actual + 1));
    }

    private static String extractAttr(String line, String attrName) {
        Matcher m = Pattern.compile("\\b" + attrName + "=\"([^\"]*)\"").matcher(line);
        return m.find() ? m.group(1) : "";
    }

    // ============================================================
    //  4. PL/SQL: РАЗБИЕНИЕ ВЫЗОВОВ С => НА МНОГОСТРОЧНЫЕ
    // ============================================================
    private static String fixPlSqlCalls(String text) {
        String[] lines = text.split("\r?\n", -1);
        List<String> result = new ArrayList<>();

        for (String line : lines) {
            Matcher m = FUNC_CALL_PATTERN.matcher(line);
            if (!m.matches()) { result.add(line); continue; }

            String indent   = m.group(1);
            String funcName = m.group(2);
            String params   = m.group(3);

            List<String> parts = splitParams(params);
            if (parts.size() < 2) { result.add(line); continue; }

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

            String prefix     = indent + funcName + "(";
            String contIndent = " ".repeat(prefix.length());

            for (int i = 0; i < parts.size(); i++) {
                String p = " ".repeat(maxKey - keys[i].length() + 1);
                String ending = (i < parts.size() - 1) ? "," : ");";
                if (i == 0) {
                    result.add(prefix + keys[i] + p + "=> " + vals[i] + ending);
                } else {
                    result.add(contIndent + keys[i] + p + "=> " + vals[i] + ending);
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
                inStr = true; strChar = c; cur.append(c);
            } else if (c == '(') {
                depth++; cur.append(c);
            } else if (c == ')') {
                depth--; cur.append(c);
            } else if (c == ',' && depth == 0) {
                out.add(cur.toString()); cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}