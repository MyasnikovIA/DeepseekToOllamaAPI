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

        if (pathStr.length() >= 2 && pathStr.startsWith("\"") && pathStr.endsWith("\"")) {
            pathStr = pathStr.substring(1, pathStr.length() - 1);
        }

        if (pathStr.isEmpty()) {
            throw new IOException("empty path in write: command");
        }

        // --- ПРИМЕНЕНИЕ ФОРМАТТЕРА ---
        String originalLen = String.valueOf(content.length());
        // Передаем pathStr, чтобы CodeFormatter понял, что это .frm файл
        content = CodeFormatter.format(content, pathStr);
        Log.info(LogSubsystem.CMD, "WriteCommand: formatted content, length " + originalLen + " -> " + content.length());

        Path target;
        try {
            target = DirectoryRegistry.resolvePath(pathStr);
        } catch (IllegalArgumentException e) {
            throw new IOException("cannot resolve path: " + e.getMessage());
        }

        Path parent = target.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }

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