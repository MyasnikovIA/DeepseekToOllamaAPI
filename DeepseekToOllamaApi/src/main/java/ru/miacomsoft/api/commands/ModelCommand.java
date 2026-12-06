package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Команда "model: <name>" / "model: list" — управление активной моделью Ollama.
 *
 * Часть 13.3: при смене модели через команду (например, скопировав
 * "qwen3.6:27b (16.2 GB)" из UI) суффикс размера корректно отрезается.
 */
public class ModelCommand implements Command {

    @Override
    public boolean matches(String input) {
        return input.toLowerCase().startsWith("model:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.substring(6).trim();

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
            String current = RuntimeState.getActiveModel();

            if (args.isEmpty() || args.equalsIgnoreCase("list")) {
                sse.textDelta(buildModelListText(installed, current));
            } else {
                String newModelRaw = args.trim();
                // Отрезаем суффикс " (16.2 GB)", если он есть
                String newModel = newModelRaw.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();

                boolean found = installed.stream().anyMatch(m -> m.name.equals(newModel));

                if (found) {
                    boolean forceEmb = newModel.toLowerCase().contains("embed")
                            || newModel.toLowerCase().contains("bert");
                    RuntimeState.setActiveModel(newModel, forceEmb);
                    sse.textDelta("✅ Model successfully changed to: `" + newModel + "`" +
                            (RuntimeState.isEmbeddingMode() ? " (Embedding mode)" : ""));
                } else {
                    sse.textDelta("❌ Model `" + newModel + "` is not installed in Ollama.\n\n**Available models:**\n");
                    for (OllamaClient.ModelInfo m : installed) {
                        sse.textDelta("- `" + m.name + "`\n");
                    }
                }
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Model command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "model: <name> / model: list";
    }

    @Override
    public String getDescription() {
        return "List available Ollama models (`model: list`) or switch the active model (`model: <name>`). "
                + "You can paste the name directly from the UI (with size), the suffix will be ignored.";
    }

    private String buildModelListText(List<OllamaClient.ModelInfo> installed, String current) {
        StringBuilder sb = new StringBuilder();
        sb.append("**Current active model:** `").append(current).append("`\n\n");
        sb.append("| Model Name | Size | Capabilities |\n");
        sb.append("|---|---|---|\n");

        if (installed.isEmpty()) {
            sb.append("*No models found or Ollama is unreachable.*");
            return sb.toString();
        }

        for (OllamaClient.ModelInfo m : installed) {
            String sizeStr = formatSize(m.sizeBytes);

            List<String> caps = new ArrayList<>();
            String lower = m.name.toLowerCase();
            if (m.isEmbedding) {
                caps.add("emb");
            } else {
                caps.add("txt");
                if (lower.contains("llava") || lower.contains("vision")
                        || lower.contains("bakllava") || lower.contains("moondream")) {
                    caps.add("img");
                }
            }

            sb.append("| `").append(m.name).append("` ");
            if (m.name.equals(current)) sb.append("**(active)** ");
            sb.append("| ").append(sizeStr).append(" | ")
                    .append(String.join(", ", caps)).append(" |\n");
        }
        return sb.toString();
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