package ru.miacomsoft.api.anthropic;

import org.json.JSONObject;
import ru.miacomsoft.api.core.ApiEndpointInfo;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Разрешение запрошенной клиентом модели в реально установленную модель
 * на конкретном endpoint'е.
 *
 * Правила:
 *   - <endpoint>/<model>       — если <endpoint> известен (в реестре),
 *                                 выбрать именно его;
 *   - <model>                  — поиск по ВСЕМ endpoint'ам;
 *                                 * если найден только на одном — переключиться на него;
 *                                 * если найден на активном — использовать активный;
 *                                 * если на нескольких и на активном нет — первый по реестру;
 *   - пустой "model"           — взять active;
 *   - <endpoint>/<model> где <endpoint> неизвестен — трактуем всю строку как имя модели
 *                                 (например "library/llama3.2");
 *   - размерный суффикс " (16.2 GB)" отрезается.
 *
 * При успехе обновляется RuntimeState.setActiveModel(model, endpoint, forceEmbed).
 * При неудаче — возвращается активный endpoint и его модель (как раньше).
 */
public final class AnthropicModelResolver {

    private static final long MODEL_CACHE_TTL_MS = 5_000L;
    private static volatile long modelCacheExpiresAt = 0L;
    private static volatile List<OllamaClient.ModelInfo> modelCache = Collections.emptyList();

    private AnthropicModelResolver() {}

    /**
     * requestRaw — исходная строка запроса (для отображения);
     * resolved — чистое имя модели;
     * endpoint — endpoint, на котором модель будет использоваться.
     */
    public record ResolvedModel(String requested, String resolved, ApiEndpointInfo endpoint) {
        /** Обратно-совместимое: имя endpoint'а. */
        public String endpointName() {
            return endpoint == null ? RuntimeState.getActiveEndpointName() : endpoint.name;
        }
    }

    public static ResolvedModel resolve(JSONObject req) {
        String requestedRaw = req.optString("model", "").trim();
        String activeEp = RuntimeState.getActiveEndpointName();
        String activeModel = RuntimeState.getActiveModel();

        if (requestedRaw.isEmpty()) {
            ApiEndpointInfo ep = resolveActiveEndpoint(activeEp);
            return new ResolvedModel(activeModel, activeModel, ep);
        }

        String requestedClean = stripSizeSuffix(requestedRaw);

        // 1) <endpoint>/<model>, где <endpoint> известен
        String[] split = trySplitEndpoint(requestedClean);
        if (split != null) {
            String epName = split[0];
            String model = split[1];
            ApiEndpointInfo ep = ApiEndpointRegistry.get(epName);
            List<OllamaClient.ModelInfo> installed = safeGetModels(epName);
            if (hasModel(installed, model)) {
                RuntimeState.setActiveModel(model, epName, isEmbeddingName(model));
                Log.info(LogSubsystem.MSG, "model from request (explicit endpoint): "
                        + epName + "/" + model);
                return new ResolvedModel(requestedRaw, model, ep);
            }
            String alias = findAutoAlias(model, installed);
            if (alias != null) {
                RuntimeState.setActiveModel(alias, epName, isEmbeddingName(alias));
                Log.info(LogSubsystem.MSG, "auto-alias on endpoint " + epName + ": "
                        + model + " → " + alias);
                return new ResolvedModel(requestedRaw, alias, ep);
            }
            Log.warn(LogSubsystem.MSG, "explicit endpoint " + epName
                    + " has no model " + model + "; falling back to active");
            ApiEndpointInfo active = resolveActiveEndpoint(activeEp);
            return new ResolvedModel(requestedRaw, activeModel, active);
        }

        // 2) Простое имя модели — поиск по всем endpoint'ам
        List<String> matches = new ArrayList<>();  // "<ep>\t<model>"

        // активный endpoint проверяем первым — если модель там есть, остаёмся на нём
        List<ApiEndpointInfo> endpoints = new ArrayList<>();
        endpoints.add(resolveActiveEndpoint(activeEp));
        for (ApiEndpointInfo ep : ApiEndpointRegistry.list()) {
            if (!ep.name.equals(activeEp)) endpoints.add(ep);
        }

        for (ApiEndpointInfo ep : endpoints) {
            List<OllamaClient.ModelInfo> installed = safeGetModels(ep.name);
            if (hasModel(installed, requestedClean)) {
                matches.add(ep.name + "\t" + requestedClean);
            }
        }

        if (!matches.isEmpty()) {
            // 2a) Точное совпадение — на активном endpoint'е?
            if (matches.get(0).startsWith(activeEp + "\t")) {
                ApiEndpointInfo ep = resolveActiveEndpoint(activeEp);
                RuntimeState.setActiveModel(requestedClean, activeEp, isEmbeddingName(requestedClean));
                Log.info(LogSubsystem.MSG, "model from request (active endpoint): "
                        + activeEp + "/" + requestedClean);
                return new ResolvedModel(requestedRaw, requestedClean, ep);
            }
            // 2b) Найден на другом endpoint'е — переключаемся
            String[] parts = matches.get(0).split("\t", 2);
            String epName = parts[0];
            ApiEndpointInfo ep = resolveActiveEndpoint(epName);
            RuntimeState.setActiveModel(requestedClean, epName, isEmbeddingName(requestedClean));
            Log.info(LogSubsystem.MSG, "model from request (switched endpoint): "
                    + epName + "/" + requestedClean);
            return new ResolvedModel(requestedRaw, requestedClean, ep);
        }

        // 3) Fallback: ищем auto-alias на активном endpoint'е
        ApiEndpointInfo active = resolveActiveEndpoint(activeEp);
        List<OllamaClient.ModelInfo> activeInstalled = safeGetModels(activeEp);
        String alias = findAutoAlias(requestedClean, activeInstalled);
        if (alias != null) {
            RuntimeState.setActiveModel(alias, activeEp, isEmbeddingName(alias));
            Log.info(LogSubsystem.MSG, "auto-alias (active endpoint): "
                    + requestedClean + " → " + alias);
            return new ResolvedModel(requestedRaw, alias, active);
        }

        Log.warn(LogSubsystem.MSG, "model not found on any endpoint and no auto-alias: "
                + requestedClean + " — falling back to active=" + activeEp + "/" + activeModel);
        return new ResolvedModel(requestedRaw, activeModel, active);
    }

    public static boolean isEmbeddingModel(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("embed") || lower.contains("bert")) return true;
        return name.equals(RuntimeState.getActiveModel()) && RuntimeState.isEmbeddingMode();
    }

    // ============================================================
    //  Helpers
    // ============================================================

    private static ApiEndpointInfo resolveActiveEndpoint(String activeEp) {
        ApiEndpointInfo ep = ApiEndpointRegistry.get(activeEp);
        if (ep != null) return ep;
        return new ApiEndpointInfo(
                activeEp == null || activeEp.isBlank()
                        ? RuntimeState.DEFAULT_ENDPOINT_NAME : activeEp,
                RuntimeState.getActiveEndpointUrl(), "", "runtime");
    }

    private static boolean isEmbeddingName(String model) {
        if (model == null) return false;
        String l = model.toLowerCase(Locale.ROOT);
        return l.contains("embed") || l.contains("bert");
    }

    /**
     * Пытается разобрать "<endpoint>/<model>", если первый сегмент — известный
     * endpoint. Возвращает [endpointName, model] или null.
     */
    private static String[] trySplitEndpoint(String raw) {
        int slash = raw.indexOf('/');
        if (slash <= 0 || slash >= raw.length() - 1) return null;
        String candidate = raw.substring(0, slash).trim();
        if (ApiEndpointRegistry.get(candidate) == null) return null;
        return new String[]{candidate, raw.substring(slash + 1).trim()};
    }

    private static boolean hasModel(List<OllamaClient.ModelInfo> installed, String model) {
        for (OllamaClient.ModelInfo info : installed) {
            if (info.name.equals(model)) return true;
        }
        return false;
    }

    private static String stripSizeSuffix(String model) {
        if (model == null) return null;
        return model.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();
    }

    private static List<OllamaClient.ModelInfo> safeGetModels(String epName) {
        ApiEndpointInfo ep = ApiEndpointRegistry.get(epName);
        if (ep == null) {
            // псевдо-endpoint "local" → активный URL
            ep = new ApiEndpointInfo(epName, RuntimeState.getActiveEndpointUrl(), "", "runtime");
        }
        try {
            return OllamaClient.getModelsInfo(ep);
        } catch (Exception e) {
            return List.of();
        }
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
                if (n.contains("vl") || n.contains("vision")
                        || n.contains("llava") || n.contains("moondream")) return info.name;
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

    // (блок с кэшем оставлен только для обратной совместимости;
    //  фактически используется safeGetModels через OllamaClient.getModelsInfo)
    @SuppressWarnings("unused")
    private static List<OllamaClient.ModelInfo> getCachedModels() {
        long now = System.currentTimeMillis();
        if (now >= modelCacheExpiresAt) {
            modelCache = OllamaClient.getModelsInfo();
            modelCacheExpiresAt = now + MODEL_CACHE_TTL_MS;
        }
        return modelCache;
    }
}