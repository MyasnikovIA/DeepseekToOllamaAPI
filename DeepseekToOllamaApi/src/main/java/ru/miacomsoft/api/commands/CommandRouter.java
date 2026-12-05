package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.util.List;

/**
 * Центральный реестр команд и точка перехвата.
 *
 * Порядок в списке важен для команд с потенциально перекрывающимися префиксами
 * (Help — первым, чтобы "help" не перехватили).
 *
 * Чтобы добавить новую команду — реализуйте {@link Command} и добавьте
 * её экземпляр сюда. HelpCommand автоматически увидит новую команду,
 * потому что генерирует таблицу из {@link #getCommands()}.
 */
public final class CommandRouter {

    private static final List<Command> COMMANDS = List.of(
            new HelpCommand(),
            new ShCommand(),
            new UrlCommand(),
            new ModelCommand()
    );

    private CommandRouter() {}

    /**
     * Если ввод — команда, выполняет её и возвращает true.
     * Иначе возвращает false (запрос должен идти в Ollama как обычный чат).
     */
    public static boolean tryExecute(HttpExchange ex, String lastUserText) throws IOException {
        if (lastUserText == null) return false;
        String trimmed = lastUserText.trim();
        if (trimmed.isEmpty()) return false;
        for (Command cmd : COMMANDS) {
            if (cmd.matches(trimmed)) {
                cmd.execute(ex, trimmed);
                return true;
            }
        }
        return false;
    }

    /** Список всех зарегистрированных команд — используется HelpCommand. */
    public static List<Command> getCommands() {
        return COMMANDS;
    }
}