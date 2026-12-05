package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.util.List;

/**
 * Центральный реестр команд и точка перехвата.
 *
 * Чтобы добавить новую команду:
 *   1) реализуйте {@link Command};
 *   2) добавьте её экземпляр в {@link #COMMANDS}.
 *
 * HelpCommand увидит новую команду автоматически — таблица помощи
 * генерируется из {@link #getCommands()}.
 */
public final class CommandRouter {

    private static final List<Command> COMMANDS = List.of(
            new HelpCommand(),
            new ShCommand(),
            new UrlCommand(),
            new ModelCommand(),
            new FileCommand(),
            new SysCommand(),
            new MacroCommand(),
            new LogCommand()        // ← новое
    );

    private CommandRouter() {}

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

    public static List<Command> getCommands() {
        return COMMANDS;
    }
}