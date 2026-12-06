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
     * завершается (LLM не вызывается). Результат сохраняется в истории на клиенте
     * и будет передан LLM при следующем запросе.
     */
    default boolean isTerminal() {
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