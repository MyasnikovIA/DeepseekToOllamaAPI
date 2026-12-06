package ru.miacomsoft.api.commands;

import java.io.IOException;

public interface ContextExpander {

    boolean matches(String input);

    String expand(String input) throws IOException;

    String getName();

    String getDescription();

    default boolean allowedForLlm() {
        return true;
    }

    default boolean visibleToUser() {
        return false;
    }

    /**
     * Если true — результат экспандера отправляется в чат, и текущий запрос
     * завершается (LLM не вызывается).
     *
     * @param input строка, введенная пользователем (позволяет использовать
     *              модификаторы вроде `sql+:` для отключения этого флага).
     */
    default boolean isTerminal(String input) {
        return false;
    }

    default String expandAndDisplay(String input, CommandExecutor.OutputCallback sink) throws IOException {
        if (!visibleToUser() || sink == null) {
            return expand(input);
        }
        String result = expand(input);
        sink.onOutput(result);
        return result;
    }
}