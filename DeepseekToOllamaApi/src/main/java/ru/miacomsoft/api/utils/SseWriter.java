package ru.miacomsoft.api.utils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public class SseWriter {

    private final OutputStream os;
    private final Object lock = new Object();
    private volatile boolean closed = false;
    private int blockIndex = -1;
    private String blockType = null;
    private String currentModel = "unknown";
    private String chunkId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private long created = System.currentTimeMillis() / 1000L;

    // Флаг, чтобы SseWriter знал, в каком формате отвечать (OpenAI или Anthropic)
    private static final ThreadLocal<Boolean> isOpenAI = ThreadLocal.withInitial(() -> false);

    // Реальное имя модели для OpenAI-клиентов (ProxyAI)
    private static final ThreadLocal<String> openAIModel = ThreadLocal.withInitial(() -> "gpt-3.5-turbo");

    public static void setOpenAIMode(boolean openai) {
        setOpenAIMode(openai, null);
    }

    public static void setOpenAIMode(boolean openai, String modelName) {
        isOpenAI.set(openai);
        if (openai && modelName != null && !modelName.isEmpty()) {
            openAIModel.set(modelName);
        }
    }

    public static void clearOpenAIMode() {
        isOpenAI.remove();
        openAIModel.remove();
    }

    public static boolean isOpenAIMode() {
        return isOpenAI.get();
    }

    public SseWriter(OutputStream os) {
        this.os = os;
    }

    public boolean isClosed() {
        return closed;
    }

    public void event(JSONObject payload) {
        if (closed) return;
        synchronized (lock) {
            if (closed) return;
            try {
                if (isOpenAI.get()) {
                    os.write(("data: " + payload.toString() + "\n\n").getBytes(StandardCharsets.UTF_8));
                } else {
                    String type = payload.optString("type", "message");
                    os.write(("event: " + type + "\ndata: " + payload.toString() + "\n\n").getBytes(StandardCharsets.UTF_8));
                }
                os.flush();
            } catch (IOException e) {
                closed = true;
                try { os.close(); } catch (IOException ignored) {}
            }
        }
    }

    public void ping() {
        if (closed) return;
        synchronized (lock) {
            if (closed) return;
            try {
                if (isOpenAI.get()) {
                    os.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                } else {
                    os.write("event: ping\ndata: {\"type\":\"ping\"}\n\n".getBytes(StandardCharsets.UTF_8));
                }
                os.flush();
            } catch (IOException e) {
                closed = true;
                try { os.close(); } catch (IOException ignored) {}
            }
        }
    }

    public void startMessage(String modelName) {
        if (isOpenAI.get()) {
            // В OpenAI режиме ProxyAI ожидает реальное имя модели, иначе он игнорирует ответ
            this.currentModel = openAIModel.get();
            return;
        }
        this.currentModel = modelName;
        JSONObject startMsg = new JSONObject();
        startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
        startMsg.put("type", "message");
        startMsg.put("role", "assistant");
        startMsg.put("content", new JSONArray());
        startMsg.put("model", modelName);
        startMsg.put("stop_reason", JSONObject.NULL);
        startMsg.put("stop_sequence", JSONObject.NULL);
        startMsg.put("usage", zeroUsage());

        event(new JSONObject().put("type", "message_start").put("message", startMsg));
    }

    private void ensureBlock(String type, JSONObject contentBlock) {
        if (isOpenAI.get()) return;
        if (blockType != null && blockType.equals(type)) return;
        closeCurrentBlock();
        blockIndex++;
        blockType = type;
        event(new JSONObject()
                .put("type", "content_block_start")
                .put("index", blockIndex)
                .put("content_block", contentBlock));
    }

    public void closeCurrentBlock() {
        if (isOpenAI.get()) return;
        if (blockType == null) return;
        event(new JSONObject().put("type", "content_block_stop").put("index", blockIndex));
        blockType = null;
    }

    public void thinkingDelta(String text) {
        if (isOpenAI.get()) {
            textDelta(text);
            return;
        }
        if (closed) return;
        ensureBlock("thinking", new JSONObject().put("type", "thinking").put("thinking", ""));
        event(new JSONObject()
                .put("type", "content_block_delta")
                .put("index", blockIndex)
                .put("delta", new JSONObject().put("type", "thinking_delta").put("thinking", text)));
    }

    public void textDelta(String text) {
        if (closed) return;

        if (Log.isDebugEnabled(LogSubsystem.MSG)) {
            Log.debug(LogSubsystem.MSG, "textDelta(" + text.length()
                    + " chars, openai=" + isOpenAI.get()
                    + ", closed=" + closed + ")");
        }

        if (isOpenAI.get()) {
            JSONObject delta = new JSONObject().put("content", text);
            JSONObject choice = new JSONObject().put("index", 0).put("delta", delta)
                    .put("finish_reason", JSONObject.NULL);
            JSONObject payload = new JSONObject()
                    .put("id", chunkId)
                    .put("object", "chat.completion.chunk")
                    .put("created", created)
                    .put("model", currentModel) // теперь здесь будет реальное имя модели
                    .put("choices", new JSONArray().put(choice));
            event(payload);
            return;
        }

        ensureBlock("text", new JSONObject().put("type", "text").put("text", ""));
        event(new JSONObject()
                .put("type", "content_block_delta")
                .put("index", blockIndex)
                .put("delta", new JSONObject().put("type", "text_delta").put("text", text)));
    }

    public void finish(String stopReason) {
        if (closed) return;
        try {
            if (isOpenAI.get()) {
                JSONObject delta = new JSONObject();
                JSONObject choice = new JSONObject()
                        .put("index", 0)
                        .put("delta", delta)
                        .put("finish_reason", "stop");
                JSONObject payload = new JSONObject()
                        .put("id", chunkId)
                        .put("object", "chat.completion.chunk")
                        .put("created", created)
                        .put("model", currentModel)
                        .put("choices", new JSONArray().put(choice));
                event(payload);
                synchronized (lock) {
                    if (!closed) {
                        os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                        os.flush();
                    }
                }
            } else {
                closeCurrentBlock();
                event(new JSONObject()
                        .put("type", "message_delta")
                        .put("delta", new JSONObject()
                                .put("stop_reason", stopReason)
                                .put("stop_sequence", JSONObject.NULL))
                        .put("usage", zeroUsage()));
                event(new JSONObject().put("type", "message_stop"));
            }
        } catch (IOException ignored) {
        } finally {
            close();
        }
    }

    public void fail(String msg) {
        if (closed) return;
        try {
            if (isOpenAI.get()) {
                JSONObject err = new JSONObject().put("message", msg).put("type", "api_error");
                event(new JSONObject().put("error", err));
                synchronized (lock) {
                    if (!closed) {
                        os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                        os.flush();
                    }
                }
            } else {
                JSONObject err = new JSONObject().put("type", "api_error").put("message", msg);
                event(new JSONObject().put("type", "error").put("error", err));
                closeCurrentBlock();
                event(new JSONObject()
                        .put("type", "message_delta")
                        .put("delta", new JSONObject().put("stop_reason", "end_turn").put("stop_sequence", JSONObject.NULL))
                        .put("usage", zeroUsage()));
                event(new JSONObject().put("type", "message_stop"));
            }
        } catch (IOException ignored) {
        } finally {
            close();
        }
    }

    public void close() {
        if (closed) return;
        synchronized (lock) {
            closed = true;
            try { os.close(); } catch (IOException ignored) {}
        }
    }

    private static JSONObject zeroUsage() {
        JSONObject u = new JSONObject();
        u.put("input_tokens", 0);
        u.put("output_tokens", 0);
        u.put("cache_creation_input_tokens", 0);
        u.put("cache_read_input_tokens", 0);
        return u;
    }
}