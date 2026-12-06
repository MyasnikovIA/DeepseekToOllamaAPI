package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.core.DirectoryRegistry;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.CodeFormatter;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Экспандер "write:<path>" — создаёт или перезаписывает файл.
 *
 * Формат ввода:
 * write:<path> \n <content>
 *
 * Путь разрешается через DirectoryRegistry (поддерживает @name/ и workspaceDir).
 * Если родительские каталоги не существуют, они создаются.
 *
 * Перед сохранением контент проходит через CodeFormatter (форматирование XML/PL/SQL).
 */
public class WriteCommand implements ContextExpander {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("write:") || lower.startsWith("write:");
    }

    @Override
    public boolean allowedForLlm() {
        return AppConfig.current().allowLlmWrite;
    }

    @Override
    public boolean visibleToUser() {
        return true;
    }

    @Override
    public String expand(String input) throws IOException {
        String raw = input.substring(input.indexOf(':') + 1).trim();
        if (raw.isEmpty()) {
            throw new IOException("usage: `write:<path> \\n <content>`");
        }

        int nl = raw.indexOf('\n');
        String pathStr;
        String content;
        if (nl >= 0) {
            pathStr = raw.substring(0, nl).trim();
            content = raw.substring(nl + 1);
        } else {
            pathStr = raw;
            content = "";
        }

        // Очистка пути от кавычек
        if (pathStr.length() >= 2 && pathStr.startsWith("\"") && pathStr.endsWith("\"")) {
            pathStr = pathStr.substring(1, pathStr.length() - 1);
        }

        if (pathStr.isEmpty()) {
            throw new IOException("empty path in write: command");
        }

        // --- ПРИМЕНЕНИЕ ФОРМАТТЕРА ---
        // Если контент содержит XML или PL/SQL, форматируем его
        String originalLen = String.valueOf(content.length());
        content = CodeFormatter.format(content);
        Log.info(LogSubsystem.CMD, "WriteCommand: formatted content, length " + originalLen + " -> " + content.length());

        Path target;
        try {
            target = DirectoryRegistry.resolvePath(pathStr);
        } catch (IllegalArgumentException e) {
            throw new IOException("cannot resolve path: " + e.getMessage());
        }

        // Создаём подкаталоги
        Path parent = target.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }

        // Записываем файл
        Files.writeString(target, content, StandardCharsets.UTF_8);

        return "✅ Файл успешно сохранён: `" + target + "` (" + content.length() + " символов)";
    }

    @Override
    public String getName() {
        return "write:<path> \\n <content>";
    }

    @Override
    public String getDescription() {
        return "Создать или перезаписать файл. Путь разрешается через workspaceDir или @named_dir. "
                + "Родительские каталоги создаются автоматически. "
                + "Контент автоматически форматируется по стандартам BARS CODESTYLE.";
    }
}