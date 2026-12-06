package ru.miacomsoft.api.anthropic;

import org.json.JSONObject;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Разрешение запрошенной клиентом модели в реально установленную в Ollama.
 *
 * Поведение:
 *   - пустой "model" в запросе → берём RuntimeState.getActiveModel();
 *   - модель есть в /api/tags → используем её и обновляем active;
 *   - модели нет → пробуем автоалиас по ключевым словам
 *     (coder/code, flash/lite/mini, pro/max/large, r1/reason, vl/vision, gpt/oss);
 *   - автоалиас не найден → fallback на active (лог warn).
 *
 * Список моделей кэшируется на MODEL_CACHE_TTL_MS (5 сек), чтобы не дёргать
 * /api/tags на каждый запрос — тот же приём, что в OpenAIChatHandler.
 *
 * Дополнительно: isEmbeddingModel() — эвристика для выбора пути
 * AnthropicEmbeddingHandler вместо обычного чата.
 */
public final class AnthropicModelResolver {

    private static final long MODEL_CACHE_TTL_MS = 5_000L;
    private static volatile long modelCacheExpiresAt = 0L;
    private static volatile List<OllamaClient.ModelInfo> modelCache = Collections.emptyList();

    private AnthropicModelResolver() {}

    public record ResolvedModel(String requested, String resolved) {}

    public static ResolvedModel resolve(JSONObject req) {
        String requestedRaw = req.optString("model", "").trim();
        String active = RuntimeState.getActiveModel();

        if (requestedRaw.isEmpty()) {
            return new ResolvedModel(active, active);
        }

        String requestedClean = stripSizeSuffix(requestedRaw);

        List<OllamaClient.ModelInfo> installed = getCachedModels();

        for (OllamaClient.ModelInfo info : installed) {
            if (info.name.equals(requestedClean)) {
                if (!requestedClean.equals(active)) {
                    RuntimeState.setActiveModel(requestedClean);
                    Log.info(LogSubsystem.MSG, "model from request: " + active + " → " + requestedClean);
                }
                return new ResolvedModel(requestedRaw, requestedClean);
            }
        }

        String autoAlias = findAutoAlias(requestedClean, installed);
        if (autoAlias != null) {
            RuntimeState.setActiveModel(autoAlias);
            Log.info(LogSubsystem.MSG, "auto-alias: " + requestedClean + " → " + autoAlias);
            return new ResolvedModel(requestedRaw, autoAlias);
        }

        Log.warn(LogSubsystem.MSG, "model not installed and no auto-alias found: requested=" + requestedClean
                + " — falling back to active=" + active);
        return new ResolvedModel(requestedRaw, active);
    }

    /**
     * true, если модель — embedding-модель: по имени (embed/bert) или
     * по RuntimeState.isEmbeddingMode() для active-модели.
     */
    public static boolean isEmbeddingModel(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("embed") || lower.contains("bert")) return true;
        return name.equals(RuntimeState.getActiveModel()) && RuntimeState.isEmbeddingMode();
    }

    private static String stripSizeSuffix(String model) {
        if (model == null) return null;
        return model.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();
    }

    private static String findAutoAlias(String requested, List<OllamaClient.ModelInfo> installed) {
        if (installed.isEmpty()) return null;
        String lower = requested.toLowerCase(Locale.ROOT);

        List<OllamaClient.ModelInfo> chatModels = new ArrayList<>();
        for (OllamaClient.ModelInfo info : installed) {
            if (!info.isEmbedding) chatModels.add(info);
        }
        if (chatModels.isEmpty()) return null;

        if (lower.contains("coder") || lower.contains("code")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("coder") || n.contains("code")) return info.name;
            }
        }

        if (lower.contains("flash") || lower.contains("lite") || lower.contains("mini") || lower.contains("fast")) {
            OllamaClient.ModelInfo smallest = null;
            for (OllamaClient.ModelInfo info : chatModels) {
                if (smallest == null || info.sizeBytes < smallest.sizeBytes) smallest = info;
            }
            if (smallest != null) return smallest.name;
        }

        if (lower.contains("pro") || lower.contains("max") || lower.contains("large") || lower.contains("heavy")) {
            OllamaClient.ModelInfo largest = null;
            for (OllamaClient.ModelInfo info : chatModels) {
                if (largest == null || info.sizeBytes > largest.sizeBytes) largest = info;
            }
            if (largest != null) return largest.name;
        }

        if (lower.contains("r1") || lower.contains("reason") || lower.contains("think")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("r1") || n.contains("reason")) return info.name;
            }
        }

        if (lower.contains("vl") || lower.contains("vision") || lower.contains("image")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("vl") || n.contains("vision") || n.contains("llava") || n.contains("moondream")) return info.name;
            }
        }

        if (lower.contains("gpt") || lower.contains("oss")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("gpt") || n.contains("oss")) return info.name;
            }
        }

        return null;
    }

    private static List<OllamaClient.ModelInfo> getCachedModels() {
        long now = System.currentTimeMillis();
        if (now >= modelCacheExpiresAt) {
            modelCache = OllamaClient.getModelsInfo();
            modelCacheExpiresAt = now + MODEL_CACHE_TTL_MS;
        }
        return modelCache;
    }
}