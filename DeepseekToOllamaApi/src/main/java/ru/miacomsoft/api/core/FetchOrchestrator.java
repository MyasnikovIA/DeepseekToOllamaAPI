package ru.miacomsoft.api.core;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.anthropic.LlmDirectiveExtractor;
import ru.miacomsoft.api.anthropic.LlmFetchDirective;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.commands.CommandRouter;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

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

    public static Result run(JSONArray initialMessages, JSONArray tools,
                             String ollamaModel, String displayModel,
                             boolean think, SseWriter sse,
                             BooleanSupplier isClosed, LlmDirectiveExtractor extractor) {
        return run(OllamaClient.resolveEndpoint(null), initialMessages, tools,
                ollamaModel, displayModel, think,
                AppConfig.current().temperature,
                sse, isClosed, false, extractor);
    }

    public static Result run(JSONArray initialMessages, JSONArray tools,
                             String ollamaModel, String displayModel,
                             boolean think, SseWriter sse,
                             BooleanSupplier isClosed, boolean preStarted,
                             LlmDirectiveExtractor extractor) {
        return run(OllamaClient.resolveEndpoint(null), initialMessages, tools,
                ollamaModel, displayModel, think,
                AppConfig.current().temperature,
                sse, isClosed, preStarted, extractor);
    }

    public static Result run(JSONArray initialMessages, JSONArray tools,
                             String ollamaModel, String displayModel,
                             boolean think, double temperature,
                             SseWriter sse,
                             BooleanSupplier isClosed, LlmDirectiveExtractor extractor) {
        return run(OllamaClient.resolveEndpoint(null), initialMessages, tools,
                ollamaModel, displayModel, think, temperature,
                sse, isClosed, false, extractor);
    }

    public static Result run(ApiEndpointInfo endpoint,
                             JSONArray initialMessages, JSONArray tools,
                             String ollamaModel, String displayModel,
                             boolean think, SseWriter sse,
                             BooleanSupplier isClosed, boolean preStarted,
                             LlmDirectiveExtractor extractor) {
        return run(endpoint, initialMessages, tools, ollamaModel, displayModel,
                think, AppConfig.current().temperature,
                sse, isClosed, preStarted, extractor);
    }

    /**
     * Основная перегрузка. temperature уже нормализована вызывающей стороной
     * (из тела запроса клиента либо из AppConfig).
     */
    public static Result run(ApiEndpointInfo endpoint,
                             JSONArray initialMessages, JSONArray tools,
                             String ollamaModel, String displayModel,
                             boolean think, double temperature,
                             SseWriter sse,
                             BooleanSupplier isClosed, boolean preStarted,
                             LlmDirectiveExtractor extractor) {
        AppConfig cfg = AppConfig.current();
        boolean allowFetch = cfg.allowLlmFetch;
        int maxIter = cfg.maxFetchIterations;

        // Нормализуем temperature на всякий случай (Ollama ждёт 0.0..2.0).
        double effectiveTemp = temperature;
        if (Double.isNaN(effectiveTemp) || effectiveTemp < 0.0 || effectiveTemp > 2.0) {
            effectiveTemp = AppConfig.DEFAULT_TEMPERATURE;
        }

        // Проверяем один раз за весь запрос: поддерживает ли модель thinking.
        boolean effectiveThink = think && OllamaClient.supportsThinking(endpoint, ollamaModel);
        if (think && !effectiveThink) {
            Log.info(LogSubsystem.MSG, "model " + ollamaModel
                    + " does not declare thinking capability — disabling think for this request");
        }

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

                JSONObject ollamaReq = new JSONObject();
                ollamaReq.put("model", ollamaModel);
                ollamaReq.put("messages", history);
                ollamaReq.put("stream", true);
                ollamaReq.put("think", effectiveThink);
                ollamaReq.put("temperature", effectiveTemp);
                if (tools != null && tools.length() > 0) {
                    ollamaReq.put("tools", tools);
                }

                // === [DEBUG] ИСХОДЯЩИЙ ЗАПРОС В LLM ===
                if (AppConfig.current().debug) {
                    System.out.println("\n================ [DEBUG] OUTGOING REQUEST TO LLM (Ollama) ================");
                    System.out.println("Iteration: " + (iter + 1) + " / " + (maxIter + 1));
                    System.out.println(ollamaReq.toString(2));
                    System.out.println("===========================================================================\n");
                }

                final StringBuilder answerSb = new StringBuilder();
                final StringBuilder thinkingSb = new StringBuilder();
                final JSONArray nativeToolCalls = new JSONArray();
                final String[] streamError = {null};

                try {
                    OllamaClient.chatStream(endpoint, ollamaReq, new OllamaClient.StreamHandler() {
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
                                    if (!thinkingText.isEmpty()) {
                                        thinkingSb.append(thinkingText);
                                        sse.thinkingDelta(thinkingText);
                                    }
                                    if (!content.isEmpty()) {
                                        answerSb.append(content);
                                        sse.textDelta(content);
                                    }
                                    JSONArray tcArr = msg.optJSONArray("tool_calls");
                                    if (tcArr != null) {
                                        for (int i = 0; i < tcArr.length(); i++) {
                                            nativeToolCalls.put(tcArr.get(i));
                                        }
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

                String thinking = thinkingSb.toString();
                List<LlmFetchDirective> directives = extractor.extract(answerSb, thinking, nativeToolCalls, sse);
                String answer = answerSb.toString();

                Log.info(LogSubsystem.MSG, "fetch iteration " + (iter + 1)
                        + " [endpoint=" + (endpoint == null ? "<active>" : endpoint.name)
                        + ", model=" + ollamaModel
                        + ", think=" + effectiveThink
                        + ", temperature=" + effectiveTemp + "]"
                        + ": answer=" + answer.length() + ", thinking=" + thinking.length()
                        + ", directives=" + directives.size());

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
                        String expanded = CommandRouter.tryExpandContext(
                                d.directive(), true, sse::textDelta);
                        if (expanded == null) {
                            throw new IOException("unknown directive: " + d.directive());
                        }
                        sse.textDelta("  ✅ Got " + expanded.length() + " chars\n");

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