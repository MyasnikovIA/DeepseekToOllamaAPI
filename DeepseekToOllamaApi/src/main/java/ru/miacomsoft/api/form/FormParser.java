package ru.miacomsoft.api.form;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Главный парсер формы, координирующий работу всех экстракторов
 */
public class FormParser {

    private static final Pattern FORM_NAME_PATTERN = Pattern.compile(
            "<div\\s+[^>]*?name\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private final SqlObjectExtractor sqlExtractor;
    private final FormDependencyExtractor dependencyExtractor;

    public FormParser() {
        this.sqlExtractor = new SqlObjectExtractor();
        this.dependencyExtractor = new FormDependencyExtractor();
    }

    /**
     * Парсит содержимое формы и извлекает все объекты
     */
    public ExtractionResult parseForm(String formContent) {
        ExtractionResult result = new ExtractionResult();

        if (formContent == null || formContent.trim().isEmpty()) {
            result.setError("Содержимое формы пусто");
            return result;
        }

        // Извлекаем метаданные (имя формы)
        Matcher nameMatcher = FORM_NAME_PATTERN.matcher(formContent);
        if (nameMatcher.find()) {
            result.setFormPath(nameMatcher.group(1));
        }

        // 1. SQL объекты
        sqlExtractor.extractObjects(formContent, result);

        // 2. Зависимости (SubForms, JS, Модули)
        dependencyExtractor.extractObjects(formContent, result);

        return result;
    }
}