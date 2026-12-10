package ru.miacomsoft.api.asr;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

public final class VoskEngine {

    public static final int MAX_SECONDS = 120;

    private static volatile Model model;
    private static volatile int sampleRate = AppConfig.DEFAULT_VOSK_SAMPLE_RATE;
    private static final AtomicInteger activeRequests = new AtomicInteger();

    private VoskEngine() {}

    public static synchronized void init(String modelPath, int rate) throws IOException {
        if (model != null) return;

        Path path = Paths.get(modelPath);
        if (!Files.isDirectory(path)) {
            throw new IOException("Vosk model directory not found: " + path.toAbsolutePath());
        }

        Log.info(LogSubsystem.SERVER, "========================================");
        Log.info(LogSubsystem.SERVER, "  Инициализация Vosk (ASR)");
        Log.info(LogSubsystem.SERVER, "  Путь: " + path.toAbsolutePath());
        Log.info(LogSubsystem.SERVER, "  Sample Rate: " + rate + " Hz");
        Log.info(LogSubsystem.SERVER, "  Загрузка модели в память...");

        long t0 = System.currentTimeMillis();

        // Блокирующая загрузка модели
        model = new Model(path.toString());
        sampleRate = rate;

        long ms = System.currentTimeMillis() - t0;
        Log.info(LogSubsystem.SERVER, "  ✅ Модель успешно загружена за " + ms + " мс.");
        Log.info(LogSubsystem.SERVER, "========================================");
    }

    public static boolean isReady() { return model != null; }
    public static int getSampleRate() { return sampleRate; }
    public static int getActiveRequests() { return activeRequests.get(); }

    public static String transcribe(byte[] pcm) throws IOException {
        Model m = model;
        if (m == null) throw new IOException("Vosk model is not initialized");
        if (pcm == null || pcm.length < 2) return "";

        long maxBytes = (long) MAX_SECONDS * sampleRate * 2;
        if (pcm.length > maxBytes) {
            throw new IOException("audio too long: " + (pcm.length / (sampleRate * 2)) + "s");
        }

        activeRequests.incrementAndGet();
        try (Recognizer recognizer = new Recognizer(m, sampleRate)) {
            recognizer.setWords(false);

            StringBuilder fullText = new StringBuilder();
            final int chunk = 4096;

            for (int off = 0; off < pcm.length; off += chunk) {
                int len = Math.min(chunk, pcm.length - off);
                byte[] slice = new byte[len];
                System.arraycopy(pcm, off, slice, 0, len);

                short[] shorts = new short[len / 2];
                for (int i = 0; i < shorts.length; i++) {
                    shorts[i] = (short) ((slice[i * 2] & 0xFF) | (slice[i * 2 + 1] << 8));
                }

                if (recognizer.acceptWaveForm(shorts, shorts.length)) {
                    String res = recognizer.getResult();
                    if (res != null && !res.isEmpty()) {
                        try {
                            JSONObject obj = new JSONObject(res);
                            String t = obj.optString("text", "").trim();
                            t = fixMojibake(t);
                            if (!t.isEmpty()) {
                                if (fullText.length() > 0) fullText.append(" ");
                                fullText.append(t);
                            }
                        } catch (Exception e) {
                            Log.warn(LogSubsystem.CMD, "Failed to parse Vosk result: " + e.getMessage());
                        }
                    }
                }
            }

            String finalJson = recognizer.getFinalResult();
            if (finalJson != null && !finalJson.isEmpty()) {
                try {
                    JSONObject obj = new JSONObject(finalJson);
                    String t = obj.optString("text", "").trim();
                    t = fixMojibake(t);
                    if (!t.isEmpty()) {
                        if (fullText.length() > 0) fullText.append(" ");
                        fullText.append(t);
                    }
                } catch (Exception e) {
                    Log.warn(LogSubsystem.CMD, "Failed to parse final Vosk JSON: " + e.getMessage());
                }
            }

            return fullText.toString().trim();
        } finally {
            activeRequests.decrementAndGet();
        }
    }

    private static String fixMojibake(String text) {
        if (text == null || text.isEmpty()) return text;
        if (text.matches(".*[а-яА-ЯёЁ].*")) return text;

        try {
            byte[] bytes = text.getBytes("Windows-1251");
            String fixed = new String(bytes, StandardCharsets.UTF_8);
            if (fixed.matches(".*[а-яА-ЯёЁ].*")) return fixed;
        } catch (Exception ignored) {}

        try {
            byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
            String fixed = new String(bytes, StandardCharsets.UTF_8);
            if (fixed.matches(".*[а-яА-ЯёЁ].*")) return fixed;
        } catch (Exception ignored) {}

        return text;
    }

    public static synchronized void close() {
        if (model != null) {
            try { model.close(); } catch (Exception e) {}
            model = null;
        }
    }
}