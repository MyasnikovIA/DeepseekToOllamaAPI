package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.core.DirectoryRegistry;
import ru.miacomsoft.api.utils.AppConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Экспандер "delete:<path>" — удаляет файл или пустой каталог.
 */
public class DeleteCommand implements ContextExpander {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("delete:") || lower.startsWith("delete:");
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
            throw new IOException("usage: `delete:<path>`");
        }

        int nl = raw.indexOf('\n');
        if (nl >= 0) raw = raw.substring(0, nl).trim();

        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw = raw.substring(1, raw.length() - 1);
        }

        Path target;
        try {
            target = DirectoryRegistry.resolvePath(raw);
        } catch (IllegalArgumentException e) {
            throw new IOException("cannot resolve path: " + e.getMessage());
        }

        if (!Files.exists(target)) {
            throw new IOException("файл или каталог не найден: " + target);
        }

        if (Files.isDirectory(target)) {
            try (var stream = Files.list(target)) {
                if (stream.findAny().isPresent()) {
                    throw new IOException("каталог не пуст: " + target);
                }
            }
        }

        Files.delete(target);
        return "✅ Удалено: `" + target + "`";
    }

    @Override
    public String getName() {
        return "delete:<path>";
    }

    @Override
    public String getDescription() {
        return "Удалить файл или пустой каталог. Путь разрешается через workspaceDir или @named_dir.";
    }
}