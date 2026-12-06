package ru.miacomsoft.api.form;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Извлекает зависимости формы (SubForm, JS формы, модули, отчёты)
 */
public class FormDependencyExtractor {

    // ==================== ПАТТЕРНЫ ДЛЯ SUBFORM ====================

    private static final Pattern SUBFORM_D3_PATTERN = Pattern.compile(
            "<cmpSubForm\\s+[^>]*?path\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern SUBFORM_M2_PATTERN = Pattern.compile(
            "<component\\s+[^>]*?cmptype\\s*=\\s*['\"]SubForm['\"][^>]*?path\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern SUBFORM_M2_REVERSE_PATTERN = Pattern.compile(
            "<component\\s+[^>]*?path\\s*=\\s*['\"]([^'\"]+)['\"][^>]*?cmptype\\s*=\\s*['\"]SubForm['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    // ==================== ПАТТЕРНЫ ДЛЯ JS ФОРМ ====================

    private static final Pattern OPEN_WINDOW_PATTERN = Pattern.compile(
            "openWindow\\s*\\(\\s*['\"]([^'\"]+\\.frm)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern OPEN_D3FORM_PATTERN = Pattern.compile(
            "openD3Form\\s*\\(\\s*['\"]([^'\"]+\\.frm)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern SHOW_MODAL_PATTERN = Pattern.compile(
            "Form\\.showModal\\s*\\(\\s*['\"]([^'\"]+\\.frm)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern OPEN_FORM_PATTERN = Pattern.compile(
            "openForm\\s*\\(\\s*['\"]([^'\"]+\\.frm)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern ANY_FORM_PATTERN = Pattern.compile(
            "['\"]([A-Za-z0-9_/]+\\.frm)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    // ==================== ПАТТЕРНЫ ДЛЯ МОДУЛЕЙ И ОТЧЁТОВ ====================

    private static final Pattern EXECUTE_MODULE_PATTERN = Pattern.compile(
            "executeModule\\s*\\(\\s*['\"]([^'\"]+)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern PRINT_REPORT_PATTERN = Pattern.compile(
            "printReportByCode\\s*\\(\\s*['\"]([^'\"]+)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern REPORTS_PATH_PATTERN = Pattern.compile(
            "['\"]Reports/([^'\"]+\\.frm)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern CDATA_PATTERN = Pattern.compile(
            "<!\\[CDATA\\[(.*?)\\]\\]>", Pattern.DOTALL);

    private static final Set<String> EXCLUDED_PATHS = Set.of(
            "UniversalComposition/UniversalComposition",
            "UniversalEditForm/UniversalEditForm",
            "System/composition"
    );

    public void extractObjects(String content, ExtractionResult result) {
        if (content == null || content.isEmpty()) return;

        Matcher cdataMatcher = CDATA_PATTERN.matcher(content);
        while (cdataMatcher.find()) {
            String cdataContent = cdataMatcher.group(1);
            if (cdataContent != null && !cdataContent.trim().isEmpty()) {
                extractFromContent(cdataContent, result);
            }
        }
        extractFromContent(content, result);
    }

    private void extractFromContent(String content, ExtractionResult result) {
        if (content == null || content.isEmpty()) return;

        extractSubForms(content, result);
        extractJsForms(content, result);
        extractModules(content, result);
        extractReports(content, result);
        extractAnyForms(content, result);
    }

    private void extractSubForms(String content, ExtractionResult result) {
        Set<String> found = new LinkedHashSet<>();

        Matcher m1 = SUBFORM_D3_PATTERN.matcher(content);
        while (m1.find()) addIfValid(m1.group(1), found);

        Matcher m2 = SUBFORM_M2_PATTERN.matcher(content);
        while (m2.find()) addIfValid(m2.group(1), found);

        Matcher m3 = SUBFORM_M2_REVERSE_PATTERN.matcher(content);
        while (m3.find()) addIfValid(m3.group(1), found);

        for (String path : found) {
            if (!isUniversalForm(path)) {
                result.addSubFormInfo(new FormObjectInfo(path, DatabaseObjectType.SUBFORM, "SubForm"));
            }
        }
    }

    private void extractJsForms(String content, ExtractionResult result) {
        Set<String> found = new LinkedHashSet<>();

        Matcher m1 = OPEN_WINDOW_PATTERN.matcher(content);
        while (m1.find()) addIfValid(m1.group(1), found);

        Matcher m2 = OPEN_D3FORM_PATTERN.matcher(content);
        while (m2.find()) addIfValid(m2.group(1), found);

        Matcher m3 = SHOW_MODAL_PATTERN.matcher(content);
        while (m3.find()) addIfValid(m3.group(1), found);

        Matcher m4 = OPEN_FORM_PATTERN.matcher(content);
        while (m4.find()) addIfValid(m4.group(1), found);

        for (String path : found) {
            if (!isUniversalForm(path)) {
                result.addJsFormInfo(new FormObjectInfo(path, DatabaseObjectType.JS_FORM, "JS"));
            }
        }
    }

    private void extractModules(String content, ExtractionResult result) {
        Set<String> found = new LinkedHashSet<>();
        Matcher m1 = EXECUTE_MODULE_PATTERN.matcher(content);
        while (m1.find()) {
            String mod = m1.group(1);
            if (mod != null && !mod.isEmpty() && !isSystemCall(mod)) found.add(mod);
        }
        for (String mod : found) {
            result.addModuleInfo(new FormObjectInfo(mod, DatabaseObjectType.MODULE, "Module"));
        }
    }

    private void extractReports(String content, ExtractionResult result) {
        Set<String> found = new LinkedHashSet<>();

        Matcher m1 = PRINT_REPORT_PATTERN.matcher(content);
        while (m1.find()) {
            String rep = cleanPath(m1.group(1));
            if (rep != null && !rep.isEmpty()) found.add(rep);
        }

        Matcher m2 = REPORTS_PATH_PATTERN.matcher(content);
        while (m2.find()) {
            String path = m2.group(1);
            if (path != null && !path.isEmpty()) {
                String normalized = normalizeFormPath("Reports/" + path);
                if (isValidFormPath(normalized)) found.add(normalized);
            }
        }

        for (String rep : found) {
            result.addReportInfo(new FormObjectInfo(rep, DatabaseObjectType.REPORT, "Report"));
        }
    }

    private void extractAnyForms(String content, ExtractionResult result) {
        Set<String> existing = new LinkedHashSet<>();
        for (FormObjectInfo info : result.getSubFormInfos()) existing.add(info.getName());
        for (FormObjectInfo info : result.getJsFormInfos()) existing.add(info.getName());
        for (FormObjectInfo info : result.getReportInfos()) existing.add(info.getName());

        Matcher matcher = ANY_FORM_PATTERN.matcher(content);
        while (matcher.find()) {
            String normalized = normalizeFormPath(cleanPath(matcher.group(1)));
            if (isValidFormPath(normalized) && !isUniversalForm(normalized) && !existing.contains(normalized)) {
                result.addJsFormInfo(new FormObjectInfo(normalized, DatabaseObjectType.JS_FORM, "any"));
            }
        }
    }

    // ==================== ВСПОМОГАТЕЛЬНЫЕ ====================

    private void addIfValid(String path, Set<String> found) {
        String norm = normalizeFormPath(path);
        if (isValidFormPath(norm)) found.add(norm);
    }

    private String normalizeFormPath(String formPath) {
        if (formPath == null || formPath.isEmpty()) return null;
        String normalized = formPath.trim().replace('\\', '/');
        if (normalized.startsWith("/")) normalized = normalized.substring(1);

        int queryIdx = normalized.indexOf('?');
        if (queryIdx > 0) normalized = normalized.substring(0, queryIdx);

        if (!normalized.endsWith(".frm") && !normalized.endsWith(".dfrm") && !normalized.contains(".")) {
            normalized = normalized + ".frm";
        }
        if (!normalized.startsWith("UserForms") && !normalized.startsWith("Forms/") && !normalized.startsWith("Reports/")) {
            normalized = "Forms/" + normalized;
        }
        return normalized;
    }

    private String cleanPath(String path) {
        if (path == null) return null;
        return path.trim().replaceAll("^['\"]|['\"]$", "").replaceAll("\\+.*$", "");
    }

    private boolean isValidFormPath(String path) {
        if (path == null || path.isEmpty()) return false;
        String lower = path.toLowerCase();
        if (lower.contains("function") || lower.contains("getvar") || lower.contains("undefined") ||
                lower.contains("null") || lower.contains("true") || lower.contains("false")) return false;
        return path.matches("^[A-Za-z0-9_/\\-\\.]+$");
    }

    private boolean isUniversalForm(String path) {
        String lower = path.toLowerCase();
        for (String excluded : EXCLUDED_PATHS) {
            if (lower.contains(excluded.toLowerCase())) return true;
        }
        return false;
    }

    private boolean isSystemCall(String call) {
        String lower = call.toLowerCase();
        return lower.contains("function") || lower.contains("getvar") || lower.contains("setvar") || lower.contains("undefined");
    }
}