package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Команда "embed:" — управление моделью embeddings (для RAG долговременной памяти).
 *
 *   embed:               — синоним "embed:list"
 *   embed:list           — только embedding-модели (с активного endpoint'а)
 *   embed:list-all       — все модели с активного endpoint'а
 *   embed:current        — показать текущую embedding-модель и активный endpoint
 *   embed:<model>        — переключить активную embedding-модель (должна быть
 *                          установлена на активном endpoint'е)
 *
 * Активная embedding-модель хранится в MemoryService (отдельно от активной
 * chat-модели RuntimeState). Команда "model:" не влияет на embeddings.
 * Embedding всегда вычисляется на АКТИВНОМ endpoint'е (обычно — локальный Ollama).
 */
public class EmbedCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("embed")
                || lower.startsWith("embed:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 6 ? input.substring(6).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

        Http.setCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            sse.startMessage("system");

            List<OllamaClient.ModelInfo> installed = OllamaClient.getModelsInfo();
            String current = MemoryService.getEmbeddingModel();
            String endpoint = RuntimeState.getActiveEndpointName();
            String endpointUrl = RuntimeState.getActiveEndpointUrl();

            if (args.isEmpty() || lowerArgs.equals("list") || lowerArgs.equals("list-all")) {
                boolean onlyEmb = !lowerArgs.equals("list-all");

                long embCount = 0;
                for (OllamaClient.ModelInfo m : installed) {
                    if (m.isEmbedding || isLikelyEmbedding(m.name)) embCount++;
                }
                Log.info(LogSubsystem.EMBED,
                        "embed:list intercepted — endpoint='" + endpoint + "' → "
                                + installed.size() + " model(s), of which " + embCount
                                + " look like embedding-type; filter="
                                + (onlyEmb ? "embedding-only" : "all"));

                sse.textDelta(buildListText(installed, current, onlyEmb,
                        endpoint, endpointUrl));
            } else if (lowerArgs.equals("current")) {
                StringBuilder sb = new StringBuilder();
                sb.append("**Current embedding model:** `")
                        .append(current == null ? "<not set>" : current).append("`\n")
                        .append("- endpoint: `").append(endpoint).append("`\n")
                        .append("- endpoint URL: `").append(endpointUrl).append("`\n");
                sse.textDelta(sb.toString());
            } else {
                String newModel = args.trim();
                boolean found = installed.stream().anyMatch(m -> m.name.equals(newModel));
                boolean looksEmbedding = isLikelyEmbedding(newModel);

                if (!found) {
                    sse.textDelta("❌ Model `" + newModel + "` is not installed on endpoint `"
                            + endpoint + "` (" + endpointUrl + ").\n"
                            + "Run `embed:list` to see available embedding models.\n");
                } else if (!looksEmbedding) {
                    sse.textDelta("⚠️ Model `" + newModel + "` does not look like an embedding model "
                            + "(name does not contain 'embed', 'bert', 'minilm', etc.).\n"
                            + "Use `embed:list-all` to inspect all models. Switching anyway…\n\n");
                    MemoryService.setEmbeddingModel(newModel);
                    sse.textDelta("✅ Embedding model set to: `" + newModel + "`\n");
                } else {
                    MemoryService.setEmbeddingModel(newModel);
                    sse.textDelta("✅ Embedding model set to: `" + newModel + "`\n");
                }
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("embed command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "embed:<model> | embed:list";
    }

    @Override
    public String getDescription() {
        return "Manage the embedding model used for long-term memory (RAG). "
                + "`embed:list` — show embedding models only (from active endpoint), "
                + "`embed:list-all` — all installed, `embed:current` — show current, "
                + "`embed:<model>` — switch. Separate from the chat model (`model:`). "
                + "Embeddings always run on the ACTIVE endpoint.";
    }

    // ============================================================
    //  Помощники
    // ============================================================

    private String buildListText(List<OllamaClient.ModelInfo> installed,
                                 String current, boolean onlyEmbedding,
                                 String endpoint, String endpointUrl) {
        StringBuilder sb = new StringBuilder();
        sb.append("**Current embedding model:** `")
                .append(current == null ? "<not set>" : current).append("`\n")
                .append("**Endpoint:** `").append(endpoint).append("` (")
                .append(endpointUrl).append(")\n\n");

        if (installed.isEmpty()) {
            sb.append("*No models found or endpoint unreachable.*\n");
            return sb.toString();
        }

        List<OllamaClient.ModelInfo> filtered = new ArrayList<>();
        for (OllamaClient.ModelInfo m : installed) {
            boolean isEmb = m.isEmbedding || isLikelyEmbedding(m.name);
            if (!onlyEmbedding || isEmb) filtered.add(m);
        }

        if (filtered.isEmpty()) {
            sb.append("*No embedding models found on this endpoint.* ")
                    .append("Try `embed:list-all` to see all installed models.\n");
            return sb.toString();
        }

        sb.append("| Model | Type | Size |\n");
        sb.append("|---|---|---|\n");
        for (OllamaClient.ModelInfo m : filtered) {
            boolean isEmb = m.isEmbedding || isLikelyEmbedding(m.name);
            String type = isEmb ? "embedding" : "chat";
            String size = formatSize(m.sizeBytes);

            sb.append("| `").append(m.name).append("` ");
            if (m.name.equals(current)) sb.append("**(active)** ");
            sb.append("| ").append(type)
                    .append(" | ").append(size).append(" |\n");
        }
        return sb.toString();
    }

    private static boolean isLikelyEmbedding(String name) {
        if (name == null) return false;
        String l = name.toLowerCase(Locale.ROOT);
        return l.contains("embed") || l.contains("bert") || l.contains("minilm")
                || l.contains("bge") || l.contains("e5-") || l.contains("gte-")
                || l.contains("sentence-transformers");
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "unknown";
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        if (gb >= 1.0) {
            return String.format(Locale.ROOT, "%.2f GB", gb);
        } else {
            return String.format(Locale.ROOT, "%.0f MB", gb * 1024);
        }
    }
}