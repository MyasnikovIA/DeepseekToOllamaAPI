package ru.miacomsoft.api;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.commands.CommandRouter;

import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Оркестратор цикла «ответ LLM → [FETCH] директивы → дозагрузка контекста
 * → повторный ответ LLM».
 *
 * Изменения в части 9.3:
 *   - добавлен параметр preStarted: true означает, что handler уже вызвал
 *     sse.startMessage(...) и стримил вывод visible-экспандера (exec:/show:);
 *     оркестратор в этом случае НЕ вызывает startMessage повторно.
 *   - при исполнении директив используется tryExpandContext(..., sink=sse::textDelta),
 *     поэтому [FETCH] exec:/show: стримят в чат в реальном времени.
 *   - для директив, чей результат уже обёрнут в ===…START/END===, внешняя
 *     обёртка "=== directive ===" не добавляется (избегаем двойных заголовков).
 */
public final class FetchOrchestrator {

    public static final class Result {
        public final boolean completed;
        public final String error;
        public final int iterations;

        private Result(boolean completed, String error, int iterations) {
            this.completed = completed;
            this.error = error;
            this.iterations = iterations;
        }
    }

    private static final int MAX_REFINE_CONTENT_CHARS = 64000;

    private FetchOrchestrator() {}

    /** Обратная совместимость: preStarted=false. */
    public static Result run(
            JSONArray initialMessages,
            String ollamaModel,
            String displayModel,
            boolean think,
            SseWriter sse,
            BooleanSupplier isClosed
    ) {
        return run(initialMessages, ollamaModel, displayModel, think, sse, isClosed, false);
    }

    public static Result run(
            JSONArray initialMessages,
            String ollamaModel,
            String displayModel,
            boolean think,
            SseWriter sse,
            BooleanSupplier isClosed,
            boolean preStarted
    ) {
        AppConfig cfg = AppConfig.current();
        boolean allowFetch = cfg.allowLlmFetch;
        int maxIter = cfg.maxFetchIterations;

        long startToken = RuntimeState.getFetchCancelToken();

        JSONArray history = new JSONArray();
        for (int i = 0; i < initialMessages.length(); i++) {
            history.put(initialMessages.get(i));
        }

        if (!preStarted) {
            sse.startMessage(displayModel);
        }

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
                        public void onEnd() { }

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
                        // fromLlm=true → проверка allowedForLlm();
                        // sink=sse::textDelta → exec:/show: стримят вывод в чат.
                        String expanded = CommandRouter.tryExpandContext(
                                d.directive(), true, sse::textDelta);
                        if (expanded == null) {
                            throw new IOException("unknown directive: " + d.directive());
                        }
                        sse.textDelta("  ✅ Got " + expanded.length() + " chars\n");

                        // У exec:/show: блок уже оформлен в ===…START/END===;
                        // для read:/readdir:/curl: тоже (FILE/CURL). Внешняя
                        // обёртка "=== directive ===" была бы избыточной — пропускаем.
                        if (expanded.startsWith("===")) {
                            refineContent.append(expanded).append("\n\n");
                        } else {
                            refineContent.append("=== ").append(d.directive()).append(" ===\n")
                                    .append(expanded).append("\n\n");
                        }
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

                if (refineContent.length() > MAX_REFINE_CONTENT_CHARS) {
                    refineContent.setLength(MAX_REFINE_CONTENT_CHARS);
                    refineContent.append("\n… [refinement truncated to ")
                            .append(MAX_REFINE_CONTENT_CHARS).append(" chars]");
                }

                history.put(new JSONObject().put("role", "assistant").put("content", answer));
                history.put(new JSONObject().put("role", "user").put("content", refineContent.toString()));

                sse.textDelta("\n--- continuing with refinement ---\n\n");
            }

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