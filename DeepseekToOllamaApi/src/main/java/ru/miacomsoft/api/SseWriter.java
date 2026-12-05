package ru.miacomsoft.api;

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
                os.write(("data: " + payload.toString() + "\n\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
            } catch (IOException e) {
                closed = true;
                try { os.close(); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Отправляет валидное Anthropic-событие ping, чтобы клиент не обрывал соединение
     * по таймауту, пока модель на сервере Ollama загружается или генерирует первые токены.
     */
    public void ping() {
        if (closed) return;
        synchronized (lock) {
            if (closed) return;
            try {
                // По спецификации Anthropic Messages API ping отправляется как событие
                os.write("event: ping\ndata: {\"type\":\"ping\"}\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            } catch (IOException e) {
                closed = true;
                try { os.close(); } catch (IOException ignored) {}
            }
        }
    }

    public void startMessage(String modelName) {
        JSONObject startMsg = new JSONObject();
        startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
        startMsg.put("model", modelName);
        startMsg.put("usage", zeroUsage());
        event(new JSONObject().put("type", "message_start").put("message", startMsg));
    }

    private void ensureBlock(String type, JSONObject contentBlock) {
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
        if (blockType == null) return;
        event(new JSONObject().put("type", "content_block_stop").put("index", blockIndex));
        blockType = null;
    }

    public void thinkingDelta(String text) {
        if (closed) return;
        ensureBlock("thinking", new JSONObject().put("type", "thinking").put("thinking", ""));
        event(new JSONObject()
                .put("type", "content_block_delta")
                .put("index", blockIndex)
                .put("delta", new JSONObject().put("type", "thinking_delta").put("thinking", text)));
    }

    public void textDelta(String text) {
        if (closed) return;
        ensureBlock("text", new JSONObject().put("type", "text").put("text", ""));
        event(new JSONObject()
                .put("type", "content_block_delta")
                .put("index", blockIndex)
                .put("delta", new JSONObject().put("type", "text_delta").put("text", text)));
    }

    public void finish(String stopReason) {
        if (closed) return;
        try {
            closeCurrentBlock();
            event(new JSONObject()
                    .put("type", "message_delta")
                    .put("delta", new JSONObject()
                            .put("stop_reason", stopReason)
                            .put("stop_sequence", JSONObject.NULL))
                    .put("usage", zeroUsage()));
            event(new JSONObject().put("type", "message_stop"));
        } finally {
            close();
        }
    }

    public void fail(String msg) {
        if (closed) return;
        try {
            // 1. Anthropic-совместимое событие ошибки
            JSONObject err = new JSONObject();
            err.put("type", "api_error");
            err.put("message", msg == null ? "stream error" : msg);
            JSONObject payload = new JSONObject();
            payload.put("type", "error");
            payload.put("error", err);
            event(payload);

            // 2. Закрываем текущий блок, если он был открыт
            closeCurrentBlock();

            // 3. Завершающие события (чтобы клиент не уходил в ретраи)
            event(new JSONObject()
                    .put("type", "message_delta")
                    .put("delta", new JSONObject()
                            .put("stop_reason", "end_turn")
                            .put("stop_sequence", JSONObject.NULL))
                    .put("usage", zeroUsage()));
            event(new JSONObject().put("type", "message_stop"));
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