package ru.miacomsoft.api.core;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.api.tts.GovorilkaService;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public final class TtsHandler {

    private static final int MAX_TEXT_LENGTH = 4000;
    private static final long WAV_WAIT_TIMEOUT_MS = 3000L;
    private static final long WAV_WAIT_STEP_MS = 100L;

    private TtsHandler() {}

    // ============================================================
    //  Эндпоинты для тестов /api/tts/*
    // ============================================================

    public static void handleSay(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        String body = Http.readBody(ex.getRequestBody(), 1024 * 1024);
        String text = "", voice = null;
        Integer speed = null;

        try {
            if (!body.isBlank()) {
                JSONObject req = new JSONObject(body);
                text = req.optString("text", req.optString("input", "")).trim();
                voice = req.optString("voice", null);
                speed = req.has("speed") ? req.optInt("speed", 90) : null;
            }
        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid json: " + e.getMessage());
            return;
        }

        if (text.isEmpty()) {
            Http.writeError(ex, 400, "field 'text' or 'input' is required");
            return;
        }

        try {
            GovorilkaService.Result r = GovorilkaService.say(text, voice, speed);
            JSONObject resp = new JSONObject();
            resp.put("status", r.exitCode == 0 ? "ok" : "error");
            resp.put("exitCode", r.exitCode);
            if (r.exitCode != 0) {
                resp.put("message", "Govorilka_cp завершилась с кодом " + r.exitCode);
                if (r.stderr != null && !r.stderr.isBlank()) resp.put("stderr", r.stderr);
            }
            Http.writeJson(ex, r.exitCode == 0 ? 200 : 500, resp);
        } catch (Exception e) {
            Http.writeError(ex, 500, "TTS error: " + e.getMessage());
        }
    }

    public static void handleWav(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod()) && !"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        String body = "";
        if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
            body = Http.readBody(ex.getRequestBody(), 1024 * 1024);
        }

        String text = "", voice = null;
        Integer speed = null;

        try {
            if (!body.isBlank()) {
                JSONObject req = new JSONObject(body);
                text = req.optString("text", req.optString("input", "")).trim();
                voice = req.optString("voice", null);
                speed = req.has("speed") ? req.optInt("speed", 90) : null;
            } else {
                // Если GET запрос, берем из URL параметров
                String query = ex.getRequestURI().getQuery();
                if (query != null) {
                    for (String param : query.split("&")) {
                        String[] kv = param.split("=", 2);
                        if (kv.length == 2) {
                            if (kv[0].equals("text") || kv[0].equals("input")) text = java.net.URLDecoder.decode(kv[1], java.nio.charset.StandardCharsets.UTF_8);
                            if (kv[0].equals("voice")) voice = java.net.URLDecoder.decode(kv[1], java.nio.charset.StandardCharsets.UTF_8);
                            if (kv[0].equals("speed")) try { speed = Integer.parseInt(kv[1]); } catch (Exception ignored) {}
                        }
                    }
                }
            }
        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid json: " + e.getMessage());
            return;
        }

        if (text.isEmpty()) {
            Http.writeError(ex, 400, "field 'text' or 'input' is required");
            return;
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            Http.writeError(ex, 413, "text too long");
            return;
        }

        Path wavFile = null;
        try {
            Path tempDir = getSafeTempDir();
            wavFile = tempDir.resolve("speech_" + System.currentTimeMillis() + ".wav");

            GovorilkaService.Result r = GovorilkaService.sayToWav(text, wavFile, voice, speed);
            boolean wavReady = waitForWavFile(wavFile, WAV_WAIT_TIMEOUT_MS);

            if (!wavReady) {
                Http.writeError(ex, 500, "Не удалось создать WAV (код " + r.exitCode + ")");
                return;
            }

            byte[] wavBytes = Files.readAllBytes(wavFile);
            ex.getResponseHeaders().set("Content-Type", "audio/wav");
            ex.getResponseHeaders().set("Content-Disposition", "inline; filename=\"speech.wav\"");
            ex.sendResponseHeaders(200, wavBytes.length);
            try (var os = ex.getResponseBody()) {
                os.write(wavBytes);
            }
        } catch (Exception e) {
            Http.writeError(ex, 500, "TTS WAV error: " + e.getMessage());
        } finally {
            if (wavFile != null) {
                try { Files.deleteIfExists(wavFile); } catch (Exception ignored) {}
            }
        }
    }

    public static void handleStop(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;
        GovorilkaService.stop();
        JSONObject resp = new JSONObject().put("status", "ok").put("message", "stopped");
        Http.writeJson(ex, 200, resp);
    }

    // ============================================================
    //  Новый эндпоинт для ChatDemoNodeJS (/v1/tools/tts)
    // ============================================================
    public static void handleV1ToolsTts(HttpExchange ex) throws IOException {
        // Перенаправляем запрос в наш метод обработки WAV,
        // так как фронтенд ожидает получить аудиофайл в ответ.
        handleWav(ex);
    }

    // ============================================================
    //  Вспомогательные методы
    // ============================================================

    private static boolean waitForWavFile(Path wavFile, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (Files.exists(wavFile) && Files.size(wavFile) > 44) return true;
            } catch (Exception ignored) { }
            try { Thread.sleep(WAV_WAIT_STEP_MS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        try { return Files.exists(wavFile) && Files.size(wavFile) > 44; }
        catch (Exception e) { return false; }
    }

    private static Path getSafeTempDir() {
        Path baseDir = Paths.get(System.getProperty("java.io.tmpdir", "C:\\Temp")).resolve("GovorilkaWav");
        try {
            Files.createDirectories(baseDir);
            return baseDir;
        } catch (Exception e) {
            return Paths.get("C:\\Temp\\GovorilkaWav");
        }
    }
}