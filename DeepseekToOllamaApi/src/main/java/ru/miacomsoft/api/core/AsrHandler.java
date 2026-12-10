package ru.miacomsoft.api.core;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.api.asr.MultipartParser;
import ru.miacomsoft.api.asr.VoskEngine;
import ru.miacomsoft.api.asr.WavReader;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

public final class AsrHandler {

    private AsrHandler() {}

    public static void handleAsr(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;

        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        String contentType = ex.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.toLowerCase().startsWith("multipart/form-data")) {
            Http.writeError(ex, 400, "expected multipart/form-data");
            return;
        }

        String boundary = MultipartParser.extractBoundary(contentType);
        if (boundary == null || boundary.isEmpty()) {
            Http.writeError(ex, 400, "missing multipart boundary");
            return;
        }

        long maxBody = AppConfig.current().voskMaxBodyBytes;
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = readAllBytesWithLimit(in, maxBody);
        } catch (SizeLimitExceeded e) {
            Http.writeError(ex, 413, "request body too large (max " + maxBody + " bytes)");
            return;
        } catch (IOException e) {
            Http.writeError(ex, 500, "read body failed: " + e.getMessage());
            return;
        }

        MultipartParser.Part file;
        try {
            var parts = MultipartParser.parse(body, boundary);
            file = parts.get("file");
        } catch (IOException e) {
            Http.writeError(ex, 400, "invalid multipart: " + e.getMessage());
            return;
        }

        if (file == null || file.data.length == 0) {
            Http.writeError(ex, 400, "missing or empty 'file' part");
            return;
        }

        byte[] pcm;
        try {
            pcm = WavReader.readPcm(file.data);
        } catch (IOException e) {
            Http.writeError(ex, 400, "invalid audio: " + e.getMessage());
            return;
        }

        if (pcm.length < 2) {
            Http.writeError(ex, 400, "empty audio after decoding");
            return;
        }

        try {
            long t0 = System.currentTimeMillis();
            String text = VoskEngine.transcribe(pcm);
            long ms = System.currentTimeMillis() - t0;

            Log.info(LogSubsystem.CMD, String.format("ASR: %d bytes PCM → %d chars, %d ms%s",
                    pcm.length, text.length(), ms,
                    file.filename == null ? "" : " [" + file.filename + "]"));

            JSONObject resp = new JSONObject();
            resp.put("text", text);
            Http.writeJson(ex, 200, resp);

        } catch (Exception e) {
            Log.error(LogSubsystem.CMD, "ASR failed: " + e.getMessage());
            Http.writeError(ex, 500, "asr failed: " + e.getMessage());
        }
    }

    public static void handleHealth(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        JSONObject resp = new JSONObject();
        boolean ready = VoskEngine.isReady();
        resp.put("status", ready ? "ok" : "not ready");
        resp.put("ready", ready);
        resp.put("sampleRate", VoskEngine.getSampleRate());
        resp.put("activeRequests", VoskEngine.getActiveRequests());
        Http.writeJson(ex, ready ? 200 : 503, resp);
    }

    // ============================================================
    //  Чтение тела с ограничением
    // ============================================================

    private static final class SizeLimitExceeded extends IOException {
        SizeLimitExceeded() { super("size limit exceeded"); }
    }

    private static byte[] readAllBytesWithLimit(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > limit) throw new SizeLimitExceeded();
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}