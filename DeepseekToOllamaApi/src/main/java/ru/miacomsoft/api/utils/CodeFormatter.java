package ru.miacomsoft.api.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Консервативная постобработка кода LLM.
 * Строгое соблюдение BARS CODESTYLE для JS и Select.md для SQL.
 */
public final class CodeFormatter {

    private static final Pattern FUNC_CALL_PATTERN = Pattern.compile(
            "^(\\s*)([A-Z][A-Z0-9_]*\\.[A-Z][A-Z0-9_]*)\\(([^\\n)]*=>[^\\n)]*)\\);?\\s*$");

    private static final Pattern ACTION_VAR_START = Pattern.compile(
            "<(?:cmpActionVar\\b|component\\b[^>]*\\bcmptype\\s*=\\s*['\"]ActionVar['\"])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DATASET_VAR_START = Pattern.compile(
            "<(?:cmpDataSetVar\\b|component\\b[^>]*\\bcmptype\\s*=\\s*['\"]DataSetVar['\"])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COMPONENT_VAR_TAG = Pattern.compile(
            "<component\\b[^>]*\\bcmptype\\s*=\\s*['\"](?:ActionVar|DataSetVar)['\"]",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SCRIPT_COMPONENT_PATTERN = Pattern.compile(
            "(<component\\b[^>]*\\bcmptype\\s*=\\s*['\"]Script['\"][^>]*>)"
                    + "(\\s*<!\\[CDATA\\[)([\\s\\S]*?)(\\]\\]>)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CMP_SCRIPT_PATTERN = Pattern.compile(
            "(<cmpScript\\b[^>]*>)(\\s*<!\\[CDATA\\[)([\\s\\S]*?)(\\]\\]>)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SQL_ACTION_COMPONENT = Pattern.compile(
            "(<component\\b[^>]*\\bcmptype\\s*=\\s*['\"](?:Action|DataSet)['\"][^>]*>)"
                    + "(\\s*<!\\[CDATA\\[)([\\s\\S]*?)(\\]\\]>)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SQL_CMP_ACTION = Pattern.compile(
            "(<(?:cmpAction|cmpDataSet)\\b[^>]*>)"
                    + "(\\s*<!\\[CDATA\\[)([\\s\\S]*?)(\\]\\]>)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern FORM_FUNC_ASSIGN = Pattern.compile(
            "\\bForm\\.\\w+\\s*=\\s*function\\s*\\([^)]*\\)\\s*\\{");

    private CodeFormatter() {}

    public static String format(String text) {
        return format(text, null);
    }

    public static String format(String text, String fileName) {
        if (text == null || text.isEmpty()) return text;

        // Определяем, является ли файл FRM
        boolean isFrm = fileName != null && fileName.toLowerCase().endsWith(".frm");

        String r = text;
        r = reindentXml(r);
        r = addMissingCdata(r);
        r = formatJsInCdata(r);
        r = formatSqlInCdata(r);
        r = formatXmlTags(r, isFrm);
        r = fixPlSqlCalls(r);
        return r;
    }

    // ============================================================
    //  0. REINDENT XML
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
            if (trimmed.isEmpty()) { if (!last) out.append("\n"); continue; }
            if (inCdata) {
                if (trimmed.startsWith("]]>")) {
                    inCdata = false;
                    out.append(" ".repeat(Math.max(0, depth - 1) * 4)).append("]]>");
                    if (!last) out.append("\n");
                    continue;
                }
                out.append(line); if (!last) out.append("\n"); continue;
            }
            if (trimmed.startsWith("<![CDATA[")) {
                out.append(" ".repeat(depth * 4)).append(trimmed);
                if (!last) out.append("\n");
                if (trimmed.indexOf("]]>", 9) < 0) inCdata = true;
                continue;
            }
            if (trimmed.startsWith("<")) {
                boolean closing = trimmed.startsWith("</");
                boolean self = trimmed.endsWith("/>") || trimmed.endsWith("-->")
                        || trimmed.startsWith("<!--") || trimmed.startsWith("<?");
                if (closing) depth = Math.max(0, depth - 1);
                out.append(" ".repeat(depth * 4)).append(trimmed);
                if (!last) out.append("\n");
                if (!closing && !self && hasUnclosedOpenTag(trimmed)) depth++;
            } else {
                out.append(line); if (!last) out.append("\n");
            }
        }
        return out.toString();
    }

    private static boolean hasUnclosedOpenTag(String line) {
        int lt = line.indexOf('<');
        if (lt < 0 || lt + 1 >= line.length()) return false;
        if (line.charAt(lt + 1) == '/') return false;
        if (line.startsWith("<!--", lt)) return false;
        int s = lt + 1, e = s;
        while (e < line.length()) {
            char c = line.charAt(e);
            if (Character.isWhitespace(c) || c == '>' || c == '/') break;
            e++;
        }
        if (e == s) return false;
        String tn = line.substring(s, e);
        int gt = line.indexOf('>', e);
        if (gt < 0) return true;
        if (gt > 0 && line.charAt(gt - 1) == '/') return false;
        return !line.contains("</" + tn);
    }

    // ============================================================
    //  1. ADD CDATA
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

    private static String addCdataForTag(String text, String tag, Pattern vp) {
        Pattern p = Pattern.compile("(<" + tag + "\\b[^>]*>)([\\s\\S]*?)(</" + tag + ">)",
                Pattern.CASE_INSENSITIVE);
        return addCdataImpl(text, p, vp);
    }

    private static String addCdataForComponent(String text, String ct, Pattern vp) {
        Pattern p = Pattern.compile(
                "(<component\\b[^>]*\\bcmptype\\s*=\\s*['\"]" + ct + "['\"][^>]*>)"
                        + "([\\s\\S]*?)(</component>)", Pattern.CASE_INSENSITIVE);
        return addCdataImpl(text, p, vp);
    }

    private static String addCdataImpl(String text, Pattern p, Pattern vp) {
        Matcher m = p.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String open = m.group(1), content = m.group(2), close = m.group(3);
            if (content.contains("<![CDATA[")) {
                m.appendReplacement(sb, Matcher.quoteReplacement(open + content + close));
                continue;
            }
            int pos = m.start();
            while (pos > 0 && text.charAt(pos - 1) != '\n') pos--;
            int openIndent = 0;
            while (pos < text.length() && text.charAt(pos) == ' ') { openIndent++; pos++; }

            int varIdx = -1;
            if (vp != null) {
                Matcher vm = vp.matcher(content);
                if (vm.find()) {
                    int b = vm.start();
                    while (b > 0 && content.charAt(b - 1) != '\n') b--;
                    varIdx = b;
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

            StringBuilder nc = new StringBuilder();
            nc.append("\n").append(" ".repeat(cdataIndent)).append("<![CDATA[\n");
            for (String s : codeLines) {
                if (s.trim().isEmpty()) { nc.append("\n"); continue; }
                int lead = 0;
                while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                String stripped = s.substring(lead);
                int newLead = Math.max(cdataIndent, lead + adjust);
                nc.append(" ".repeat(newLead)).append(stripped).append("\n");
            }
            nc.append(" ".repeat(cdataIndent)).append("]]>");

            if (!varsPart.isEmpty()) {
                String[] vl = varsPart.split("\\r?\\n", -1);
                int vm2 = Integer.MAX_VALUE;
                for (String s : vl) {
                    if (s.trim().isEmpty()) continue;
                    int lead = 0;
                    while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                    vm2 = Math.min(vm2, lead);
                }
                if (vm2 == Integer.MAX_VALUE) vm2 = 0;
                int va = cdataIndent - vm2;
                for (String s : vl) {
                    if (s.trim().isEmpty()) continue;
                    int lead = 0;
                    while (lead < s.length() && s.charAt(lead) == ' ') lead++;
                    String stripped = s.substring(lead);
                    int newLead = Math.max(cdataIndent, lead + va);
                    nc.append("\n").append(" ".repeat(newLead)).append(stripped);
                }
            }
            nc.append("\n").append(" ".repeat(openIndent));
            m.appendReplacement(sb, Matcher.quoteReplacement(open + nc.toString() + close));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ============================================================
    //  2. JS FORMATTING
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
            int cdataLocalPos = m.group(2).indexOf("<![CDATA[");
            int cdataStartInText = m.start(2) + cdataLocalPos;
            int lineStart = text.lastIndexOf('\n', cdataStartInText - 1) + 1;
            int cdataIndent = cdataStartInText - lineStart;

            String formatted = formatJs(m.group(3), cdataIndent);
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    m.group(1) + "\n" +
                            " ".repeat(cdataIndent) + "<![CDATA[\n" +
                            formatted + "\n" +
                            " ".repeat(cdataIndent) + "]]>"
            ));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String formatJs(String code, int baseIndent) {
        if (code == null || code.isEmpty()) return code;
        code = convertJsQuotes(code);
        code = addCommaSpaces(code);
        code = code.replaceAll("\\b(if|while|for|switch)\\(", "$1 (");
        code = code.replaceAll("(?<![=!<>])\\s*==\\s*(?!=)", " === ");
        code = code.replaceAll("(?<![=!<>])\\s*!=\\s*(?!=)", " !== ");
        code = code.replaceAll(
                "(?<![+\\w])((?:getVar|parseInt|parseFloat)\\s*\\([^)]*\\))"
                        + "\\s*===\\s*(\\d+(?:\\.\\d+)?)\\b", "+$1 === $2");

        code = mergeJsBraces(code);
        code = reindentJsBlocks(code, baseIndent);
        code = addSemicolonAfterFunctions(code);
        return code;
    }

    private static String mergeJsBraces(String code) {
        String[] lines = code.split("\n", -1);
        List<String> res = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.strip();

            if (trimmed.equals("{")) {
                if (!res.isEmpty()) {
                    String prev = res.get(res.size() - 1).strip();
                    if (prev.endsWith(")") || prev.endsWith("else") || prev.endsWith("do") || prev.endsWith("try") || prev.endsWith("finally")) {
                        res.set(res.size() - 1, res.get(res.size() - 1).stripTrailing() + " {");
                        continue;
                    }
                }
            }

            if (trimmed.equals("else") || trimmed.equals("else {")) {
                if (!res.isEmpty()) {
                    String prev = res.get(res.size() - 1).strip();
                    if (prev.equals("}")) {
                        String merged = res.get(res.size() - 1).stripTrailing() + " " + trimmed;
                        if (trimmed.equals("else") && i + 1 < lines.length && lines[i + 1].strip().equals("{")) {
                            merged += " {";
                            i++;
                        }
                        res.set(res.size() - 1, merged);
                        continue;
                    }
                }
            }

            if (trimmed.startsWith("else")) {
                if (!res.isEmpty() && res.get(res.size() - 1).strip().equals("}")) {
                    res.set(res.size() - 1, res.get(res.size() - 1).stripTrailing() + " " + trimmed);
                    continue;
                }
            }

            res.add(line);
        }
        return String.join("\n", res);
    }

    private static String reindentJsBlocks(String code, int baseIndent) {
        String[] lines = code.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                sb.append("\n");
                continue;
            }
            if (trimmed.startsWith("}")) {
                depth = Math.max(0, depth - 1);
            }
            sb.append(" ".repeat(baseIndent + depth * 4)).append(trimmed).append("\n");
            if (trimmed.endsWith("{")) {
                depth++;
            }
        }
        if (sb.length() > 0) sb.setLength(sb.length() - 1);
        return sb.toString();
    }

    private static String convertJsQuotes(String code) {
        StringBuilder out = new StringBuilder(code.length() + 16);
        int i = 0, n = code.length();
        while (i < n) {
            char c = code.charAt(i);
            if (c == '\'') {
                out.append(c); i++;
                while (i < n) {
                    char ch = code.charAt(i);
                    out.append(ch); i++;
                    if (ch == '\\' && i < n) { out.append(code.charAt(i)); i++; continue; }
                    if (ch == '\'') break;
                }
            } else if (c == '`') {
                out.append(c); i++;
                while (i < n) {
                    char ch = code.charAt(i);
                    out.append(ch); i++;
                    if (ch == '\\' && i < n) { out.append(code.charAt(i)); i++; continue; }
                    if (ch == '`') break;
                }
            } else if (c == '"') {
                int start = i; i++;
                StringBuilder cont = new StringBuilder();
                boolean ok = true;
                while (i < n) {
                    char ch = code.charAt(i);
                    if (ch == '\\' && i + 1 < n) {
                        char nx = code.charAt(i + 1);
                        if (nx == '"') cont.append('"');
                        else if (nx == '\\') cont.append('\\');
                        else cont.append('\\').append(nx);
                        i += 2; continue;
                    }
                    if (ch == '"') { i++; break; }
                    if (ch == '{' || ch == '}' || ch == '[' || ch == ']') ok = false;
                    cont.append(ch); i++;
                }
                if (!ok) out.append(code, start, i);
                else {
                    String s = cont.toString().replace("\\'", "'");
                    s = s.replace("'", "\\'");
                    out.append('\'').append(s).append('\'');
                }
            } else { out.append(c); i++; }
        }
        return out.toString();
    }

    private static String addCommaSpaces(String code) {
        StringBuilder out = new StringBuilder(code.length() + 16);
        boolean inStr = false; char sc = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (inStr) {
                out.append(c);
                if (c == sc && (i == 0 || code.charAt(i - 1) != '\\')) inStr = false;
            } else if (c == '\'' || c == '"') {
                inStr = true; sc = c; out.append(c);
            } else if (c == ',') {
                out.append(c);
                if (i + 1 < code.length()) {
                    char nx = code.charAt(i + 1);
                    if (!Character.isWhitespace(nx) && nx != ')' && nx != ']' && nx != '}') out.append(' ');
                }
            } else out.append(c);
        }
        return out.toString();
    }

    private static String addSemicolonAfterFunctions(String code) {
        String[] lines = code.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int depth = 0; boolean inFn = false; int startDepth = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (!inFn && FORM_FUNC_ASSIGN.matcher(trimmed).find()) { inFn = true; startDepth = depth; }
            int[] d = {depth}; countBraces(trimmed, d); depth = d[0];
            if (inFn && depth == startDepth && trimmed.startsWith("}")
                    && !trimmed.startsWith("};") && !trimmed.startsWith("} else")) {
                int bp = line.lastIndexOf('}');
                if (bp >= 0) line = line.substring(0, bp + 1) + ";" + line.substring(bp + 1);
                inFn = false;
            }
            sb.append(line);
            if (i < lines.length - 1) sb.append("\n");
        }
        return sb.toString();
    }

    private static void countBraces(String line, int[] depth) {
        boolean inStr = false; char sc = 0;
        for (int j = 0; j < line.length(); j++) {
            char c = line.charAt(j);
            if (inStr) {
                if (c == sc && (j == 0 || line.charAt(j - 1) != '\\')) inStr = false;
                continue;
            }
            if (c == '\'' || c == '"') { inStr = true; sc = c; continue; }
            if (c == '{') depth[0]++;
            else if (c == '}') depth[0]--;
        }
    }

    // ============================================================
    //  3. SQL FORMATTING
    // ============================================================
    private static String formatSqlInCdata(String text) {
        text = formatSqlInBlocks(text, SQL_ACTION_COMPONENT);
        text = formatSqlInBlocks(text, SQL_CMP_ACTION);
        return text;
    }

    private static String formatSqlInBlocks(String text, Pattern p) {
        Matcher m = p.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int cdataLocalPos = m.group(2).indexOf("<![CDATA[");
            int cdataStartInText = m.start(2) + cdataLocalPos;
            int lineStart = text.lastIndexOf('\n', cdataStartInText - 1) + 1;
            int cdataIndent = cdataStartInText - lineStart;

            String formatted = formatSqlCode(m.group(3), cdataIndent);
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    m.group(1) + "\n" +
                            " ".repeat(cdataIndent) + "<![CDATA[\n" +
                            formatted + "\n" +
                            " ".repeat(cdataIndent) + "]]>"
            ));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String formatSqlCode(String code, int baseIndent) {
        if (code == null || code.isEmpty()) return code;

        String[] raw = code.split("\n", -1);
        List<String> lines = new ArrayList<>();
        for (String l : raw) {
            l = l.replace("\t", "    ").strip();
            if (!l.isEmpty()) lines.add(l);
        }

        // Merge keyword with next line if it's alone
        for (int i = 0; i < lines.size() - 1; i++) {
            String t = lines.get(i).toLowerCase();
            if (t.equals("select") || t.equals("into") || t.equals("from") || t.equals("where") || t.equals("order by") || t.equals("group by") || t.equals("having")) {
                String next = lines.get(i + 1);
                String kw = detectSqlKeyword(next.toLowerCase());
                if (kw == null) {
                    lines.set(i, lines.get(i) + " " + next);
                    lines.remove(i + 1);
                    i--;
                }
            }
        }

        StringBuilder out = new StringBuilder();
        int nextAlignCol = baseIndent;

        for (String line : lines) {
            String lower = line.toLowerCase();
            String kw = detectSqlKeyword(lower);

            int indent;
            if (kw == null) {
                indent = nextAlignCol;
            } else {
                switch (kw) {
                    case "begin":
                    case "declare":
                    case "exception":
                    case "end":
                        indent = baseIndent;
                        nextAlignCol = baseIndent;
                        break;
                    case "select":
                    case "insert":
                    case "update":
                    case "delete":
                    case "merge":
                        indent = baseIndent + 2;
                        nextAlignCol = indent + kw.length() + 1;
                        break;
                    case "into":
                    case "from":
                        indent = baseIndent + 4;
                        nextAlignCol = indent + kw.length() + 1;
                        break;
                    case "where":
                    case "having":
                    case "union":
                        indent = baseIndent + 3;
                        nextAlignCol = indent + kw.length() + 1;
                        break;
                    case "order by":
                    case "group by":
                    case "and":
                    case "or":
                        indent = baseIndent + 3;
                        nextAlignCol = indent + kw.length() + 1;
                        break;
                    default:
                        indent = baseIndent;
                        nextAlignCol = baseIndent;
                }
            }
            out.append(" ".repeat(Math.max(0, indent))).append(line).append("\n");
        }
        if (out.length() > 0) out.setLength(out.length() - 1);
        return out.toString();
    }

    private static String detectSqlKeyword(String lower) {
        if (lower.startsWith("order by") || lower.equals("order by")) return "order by";
        if (lower.startsWith("group by") || lower.equals("group by")) return "group by";
        if (lower.startsWith("end if") || lower.startsWith("end loop") || lower.startsWith("end case")
                || lower.startsWith("end;") || lower.equals("end")) return "end";
        String[] one = {"begin","declare","exception","select","insert","update","delete","merge",
                "into","from","where","and","or","having","union",
                "if","loop","for","while"};
        for (String k : one) {
            if (lower.equals(k) || lower.startsWith(k + " ") || lower.startsWith(k + "\t")
                    || lower.startsWith(k + "(") || lower.startsWith(k + ";")) return k;
        }
        return null;
    }

    // ============================================================
    //  4. VAR-TAG ATTRIBUTE ALIGNMENT
    // ============================================================
    private static String formatXmlTags(String text, boolean isFrm) {
        String[] lines = text.split("\r?\n", -1);
        List<Integer> cmpIdx = new ArrayList<>();
        List<Integer> compIdx = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.startsWith("<cmpActionVar") || t.startsWith("<cmpDataSetVar")) cmpIdx.add(i);
            else if (t.startsWith("<component") && COMPONENT_VAR_TAG.matcher(t).find()) compIdx.add(i);
        }
        reformatGroup(lines, cmpIdx, true, isFrm);
        reformatGroup(lines, compIdx, false, isFrm);
        return String.join("\n", lines);
    }

    private static void reformatGroup(String[] lines, List<Integer> idx, boolean cmpForm, boolean isFrm) {
        if (idx.isEmpty()) return;
        int maxName = 0, maxSrc = 0, maxSrctype = 0, maxPut = 0;

        for (int i : idx) {
            String l = lines[i];
            maxName = Math.max(maxName, attrLen(l, "name"));
            maxSrc = Math.max(maxSrc, attrLen(l, "src"));
            maxSrctype = Math.max(maxSrctype, attrLen(l, "srctype"));
            if (hasAttr(l, "put")) {
                maxPut = Math.max(maxPut, 6); // put="" is length 6
            }
        }

        for (int i : idx) {
            String line = lines[i];
            String trimmed = line.stripLeading();
            String indent = line.substring(0, line.length() - trimmed.length());
            String prefix;
            if (cmpForm) prefix = trimmed.startsWith("<cmpActionVar") ? "<cmpActionVar " : "<cmpDataSetVar ";
            else prefix = "<component cmptype=\"" + extractAttr(trimmed, "cmptype") + "\" ";

            StringBuilder sb = new StringBuilder(indent).append(prefix);
            String nameAttr = "name=\"" + extractAttr(trimmed, "name") + "\"";
            sb.append(nameAttr).append(pad(maxName, nameAttr.length()));
            String srcAttr = "src=\"" + extractAttr(trimmed, "src") + "\"";
            sb.append(srcAttr).append(pad(maxSrc, srcAttr.length()));
            String stAttr = "srctype=\"" + extractAttr(trimmed, "srctype") + "\"";
            sb.append(stAttr);

            boolean hasPut = hasAttr(trimmed, "put");
            boolean hasLen = hasAttr(trimmed, "len");

            // Очищаем put, если это FRM файл
            String putAttr = "put=\"\"";

            if (hasPut) {
                sb.append(pad(maxSrctype, stAttr.length()));
                sb.append(putAttr);
                if (hasLen) {
                    sb.append(pad(maxPut, putAttr.length()));
                    sb.append("len=\"").append(extractAttr(trimmed, "len")).append("\"");
                }
            } else if (hasLen) {
                sb.append(pad(maxSrctype, stAttr.length()));
                sb.append("len=\"").append(extractAttr(trimmed, "len")).append("\"");
            }

            // Добавляем get только если это НЕ FRM файл
            if (!isFrm && hasAttr(trimmed, "get")) {
                sb.append(" get=\"").append(extractAttr(trimmed, "get")).append("\"");
            }

            sb.append("/>");
            lines[i] = sb.toString();
        }
    }

    private static int attrLen(String line, String attr) {
        return (attr + "=\"" + extractAttr(line, attr) + "\"").length();
    }
    private static boolean hasAttr(String line, String attr) {
        return Pattern.compile("\\b" + attr + "\\s*=").matcher(line).find();
    }
    private static String pad(int max, int actual) { return " ".repeat(Math.max(1, max - actual + 1)); }
    private static String extractAttr(String line, String attr) {
        Matcher m = Pattern.compile("\\b" + attr + "=\"([^\"]*)\"").matcher(line);
        return m.find() ? m.group(1) : "";
    }

    // ============================================================
    //  5. PL/SQL CALL BREAK
    // ============================================================
    private static String fixPlSqlCalls(String text) {
        String[] lines = text.split("\r?\n", -1);
        List<String> result = new ArrayList<>();
        for (String line : lines) {
            Matcher m = FUNC_CALL_PATTERN.matcher(line);
            if (!m.matches()) { result.add(line); continue; }
            String indent = m.group(1), fn = m.group(2), params = m.group(3);
            List<String> parts = splitParams(params);
            if (parts.size() < 2) { result.add(line); continue; }
            String[] keys = new String[parts.size()], vals = new String[parts.size()];
            int maxKey = 0; boolean valid = true;
            for (int i = 0; i < parts.size(); i++) {
                String p = parts.get(i).trim();
                int arrow = p.indexOf("=>");
                if (arrow < 0) { valid = false; break; }
                keys[i] = p.substring(0, arrow).trim();
                vals[i] = p.substring(arrow + 2).trim();
                maxKey = Math.max(maxKey, keys[i].length());
            }
            if (!valid) { result.add(line); continue; }
            String prefix = indent + fn + "(";
            String cont = " ".repeat(prefix.length());
            for (int i = 0; i < parts.size(); i++) {
                String p = " ".repeat(maxKey - keys[i].length() + 1);
                String end = (i < parts.size() - 1) ? "," : ");";
                if (i == 0) result.add(prefix + keys[i] + p + "=> " + vals[i] + end);
                else result.add(cont + keys[i] + p + "=> " + vals[i] + end);
            }
        }
        return String.join("\n", result);
    }

    private static List<String> splitParams(String params) {
        List<String> out = new ArrayList<>();
        int depth = 0; StringBuilder cur = new StringBuilder();
        boolean inStr = false; char sc = 0;
        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (inStr) { cur.append(c); if (c == sc) inStr = false; continue; }
            if (c == '\'' || c == '"') { inStr = true; sc = c; cur.append(c); }
            else if (c == '(') { depth++; cur.append(c); }
            else if (c == ')') { depth--; cur.append(c); }
            else if (c == ',' && depth == 0) { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}