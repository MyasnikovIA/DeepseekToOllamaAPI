package ru.miacomsoft.api;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.commands.CommandRouter;

import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Оркестратор цикла «ответ LLM → [FETCH] директивы → дозагрузка контекста
 * → повторный ответ LLM» для одного HTTP-сообщения пользователя.
 *
 * Видимость: каждая итерация и каждый fetch показываются клиенту через
 * SSE-события SseWriter.textDelta — поток тот же, что и у обычного ответа.
 *
 * Отменяемость:
 *   - isClosed (клиент отвалился) — проверяется перед каждой итерацией и
 *     перед каждой директивой;
 *   - RuntimeState.fetchCancelToken (команда `/cancel` в чате) — то же самое.
 *
 * Границы:
 *   - не более AppConfig.maxFetchIterations итераций уточнения (значение 0
 *     отключает дозагрузку — LLM получает один шанс ответить);
 *   - не более одной попытки fetch на директиву; ошибки fetch'ей попадают
 *     в контекст с пометкой [ERROR], но не прерывают цикл;
 *   - если все директивы итерации провалились — цикл останавливается,
 *     последний ответ считается финальным.
 *
 * Поведение без разрешения:
 *   - allow_llm_fetch=false → оркестратор выполняет одну итерацию и
 *     отдаёт ответ как есть, даже если в нём есть [FETCH]-строки.
 */
public final class FetchOrchestrator {

    /** Итог прогона — для логирования в handler. */
    public static final class Result {
        public final boolean completed;   // true — отработал до finish()
        public final String error;        // null если всё ок
        public final int iterations;      // сколько итераций LLM выполнено

        private Result(boolean completed, String error, int iterations) {
            this.completed = completed;
            this.error = error;
            this.iterations = iterations;
        }
    }

    /** Максимальный размер контекста, добавляемого историей уточнения. */
    private static final int MAX_REFINE_CONTENT_CHARS = 64000;

    private FetchOrchestrator() {}

    /**
     * Запускает цикл. Открытие сообщения (sse.startMessage) делается здесь же,
     * поэтому handler передаёт чистый SseWriter.
     */
    public static Result run(
            JSONArray initialMessages,
            String ollamaModel,
            String displayModel,
            boolean think,
            SseWriter sse,
            BooleanSupplier isClosed
    ) {
        AppConfig cfg = AppConfig.current();
        boolean allowFetch = cfg.allowLlmFetch;
        int maxIter = cfg.maxFetchIterations;

        long startToken = RuntimeState.getFetchCancelToken();

        // Копируем ссылки на сообщения (handler их больше не мутирует).
        JSONArray history = new JSONArray();
        for (int i = 0; i < initialMessages.length(); i++) {
            history.put(initialMessages.get(i));
        }

        sse.startMessage(displayModel);

        // Фоновый heartbeat — чтобы клиент не рвал соединение во время
        // загрузки модели Ollama на первой итерации или на последующих.
        final java.util.concurrent.atomic.AtomicBoolean stopHb =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        Thread heartbeat = new Thread(() -> {
            try {
                while (!stopHb.get() && !sse.isClosed()) {
                    Thread.sleep(2000);
                    if (!stopHb.get() && !sse.isClosed()) sse.ping();
                }
            } catch (InterruptedException ignored) {}
        });
        heartbeat.setDaemon(true);
        heartbeat.start();

        try {
            for (int iter = 0; iter <= maxIter; iter++) {
                if (sse.isClosed() || cancelled(startToken)) {
                    sse.textDelta("\n\n🛑 Cancelled by user.\n");
                    sse.finish("end_turn");
                    return new Result(false, "cancelled", iter);
                }

                Log.info(LogSubsystem.MSG, "fetch iteration " + (iter + 1)
                        + ": sending " + history.length() + " messages to Ollama");

                // ---------- Отправка запроса в Ollama ----------
                JSONObject ollamaReq = new JSONObject();
                ollamaReq.put("model", ollamaModel);
                ollamaReq.put("messages", history);
                ollamaReq.put("stream", true);
                ollamaReq.put("think", think);

                final StringBuilder answerSb = new StringBuilder();
                final String[] streamError = {null};

                try {
                    OllamaClient.chatStream(ollamaReq, new OllamaClient.StreamHandler() {
                        @Override
                        public void onLine(String line) {
                            try {
                                JSONObject chunk = new JSONObject(line);
                                if (chunk.has("error")) {
                                    streamError[0] = chunk.optString("error", "unknown error");
                                    Log.error(LogSubsystem.MSG, "Ollama error chunk: " + streamError[0]);
                                    sse.fail(streamError[0]);
                                    return;
                                }
                                JSONObject msg = chunk.optJSONObject("message");
                                if (msg != null) {
                                    String thinkingText = msg.optString("thinking", "");
                                    String content = msg.optString("content", "");
                                    if (!thinkingText.isEmpty()) sse.thinkingDelta(thinkingText);
                                    if (!content.isEmpty()) {
                                        answerSb.append(content);
                                        sse.textDelta(content);
                                    }
                                }
                            } catch (Exception e) {
                                Log.error(LogSubsystem.MSG, "parse chunk failed: " + e.getMessage());
                                streamError[0] = "parse failed: " + e.getMessage();
                                sse.fail(streamError[0]);
                            }
                        }

                        @Override
                        public void onEnd() { /* финализируем сами */ }

                        @Override
                        public void onError(Throwable t) {
                            streamError[0] = t.getMessage() == null ? t.toString() : t.getMessage();
                            Log.error(LogSubsystem.MSG, "Ollama stream error: " + streamError[0]);
                            sse.fail(streamError[0]);
                        }
                    }, isClosed);
                } catch (Exception e) {
                    streamError[0] = "send failed: " + e.getMessage();
                    sse.fail(streamError[0]);
                }

                if (streamError[0] != null) {
                    return new Result(false, streamError[0], iter + 1);
                }

                // ---------- Парсинг директив ----------
                String answer = answerSb.toString();
                List<LlmFetchDirective> directives = LlmFetchDirective.parse(answer);

                Log.info(LogSubsystem.MSG, "fetch iteration " + (iter + 1)
                        + ": answer=" + answer.length() + " chars, directives=" + directives.size()
                        + ", allowFetch=" + allowFetch + ", iter=" + iter + "/" + maxIter);

                if (directives.isEmpty() || !allowFetch || iter >= maxIter) {
                    sse.finish("end_turn");
                    return new Result(true, null, iter + 1);
                }

                if (sse.isClosed() || cancelled(startToken)) {
                    sse.textDelta("\n\n🛑 Cancelled before fetch.\n");
                    sse.finish("end_turn");
                    return new Result(false, "cancelled", iter + 1);
                }

                // ---------- Выполнение fetch'ей ----------
                sse.textDelta("\n\n⏳ Refinement " + (iter + 1) + "/" + maxIter
                        + ": " + directives.size() + " directive(s)…\n");

                StringBuilder refineContent = new StringBuilder();
                refineContent.append("[system: automatic refinement, iteration ")
                        .append(iter + 1).append("]\n\n");
                refineContent.append("The previous assistant answer contained [FETCH] directives. ")
                        .append("Their results are appended below. ")
                        .append("Continue the answer using this new context.\n\n");

                int okCount = 0;
                for (LlmFetchDirective d : directives) {
                    if (sse.isClosed() || cancelled(startToken)) {
                        sse.textDelta("\n🛑 Cancelled during fetch.\n");
                        sse.finish("end_turn");
                        return new Result(false, "cancelled", iter + 1);
                    }

                    sse.textDelta("  ⏳ " + d.directive() + "\n");

                    try {
                        String expanded = CommandRouter.tryExpandContext(d.directive());
                        if (expanded == null) {
                            throw new IOException("unknown directive: " + d.directive());
                        }
                        sse.textDelta("  ✅ Got " + expanded.length() + " chars\n");
                        refineContent.append("=== ").append(d.directive()).append(" ===\n")
                                .append(expanded).append("\n\n");
                        okCount++;
                    } catch (Exception e) {
                        String err = e.getMessage() == null ? e.toString() : e.getMessage();
                        sse.textDelta("  ❌ " + err + "\n");
                        refineContent.append("=== ").append(d.directive()).append(" (ERROR) ===\n")
                                .append(err).append("\n\n");
                    }
                }

                if (okCount == 0) {
                    sse.textDelta("\n⚠️ All fetches failed — final answer preserved.\n");
                    sse.finish("end_turn");
                    return new Result(true, null, iter + 1);
                }

                // ---------- Обрезка и запись в историю ----------
                if (refineContent.length() > MAX_REFINE_CONTENT_CHARS) {
                    refineContent.setLength(MAX_REFINE_CONTENT_CHARS);
                    refineContent.append("\n… [refinement truncated to ")
                            .append(MAX_REFINE_CONTENT_CHARS).append(" chars]");
                }

                history.put(new JSONObject().put("role", "assistant").put("content", answer));
                history.put(new JSONObject().put("role", "user").put("content", refineContent.toString()));

                sse.textDelta("\n--- continuing with refinement ---\n\n");
            }

            // Сюда не должны попасть (цикл всегда возвращает внутри),
            // но на всякий случай — финализируем.
            sse.finish("end_turn");
            return new Result(true, null, maxIter + 1);
        } finally {
            stopHb.set(true);
            heartbeat.interrupt();
        }
    }

    private static boolean cancelled(long startToken) {
        return RuntimeState.getFetchCancelToken() != startToken;
    }
}