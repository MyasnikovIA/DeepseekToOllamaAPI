package ru.miacomsoft.api;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Единый писатель SSE-событий в формате, ожидаемом Anthropic Messages API.
 * Используется как обычным чатом, так и всеми командами (HelpCommand, ShCommand, ...).
 */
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

    /** Отправляет событие message_start с указанным именем модели. */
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

    /** Завершает поток корректно. stopReason — уже в терминах Anthropic ("end_turn", "max_tokens", ...). */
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

    /** Отправляет error-событие и закрывает поток. */
    public void fail(String msg) {
        if (closed) return;
        try {
            JSONObject err = new JSONObject();
            err.put("message", msg == null ? "stream error" : msg);
            JSONObject payload = new JSONObject();
            payload.put("error", err);
            event(payload);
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