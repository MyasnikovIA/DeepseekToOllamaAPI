package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.util.List;

public final class CommandRouter {

    private static final List<Command> COMMANDS = List.of(
            new HelpCommand(),
            new ShCommand(),
            new UrlCommand(),
            new ModelCommand(),
            new FileCommand(),
            new SysCommand()      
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