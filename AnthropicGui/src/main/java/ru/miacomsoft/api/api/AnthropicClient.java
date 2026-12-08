package ru.miacomsoft.api.api;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.AppConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;

public class AnthropicClient {

    private final HttpClient client;

    public AnthropicClient() {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public void sendMessageStream(String userMessage,
                                  Consumer<String> onDelta,
                                  Runnable onComplete,
                                  Consumer<Throwable> onError) {

        AppConfig cfg = AppConfig.getInstance();

        JSONObject body = new JSONObject();
        body.put("model", cfg.getModel());
        body.put("system", cfg.getSystemPrompt());
        body.put("stream", true);
        body.put("max_tokens", 4096);
        body.put("temperature", cfg.getTemperature()); // <-- Передаем температуру

        JSONArray messages = new JSONArray();
        messages.put(new JSONObject()
                .put("role", "user")
                .put("content", userMessage));
        body.put("messages", messages);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(cfg.getApiOrigin() + "/anthropic/v1/messages"))
                .header("Content-Type", "application/json")
                .header("x-api-key", cfg.getApiKey())
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();

        client.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
                .thenAccept(response -> {
                    if (response.statusCode() != 200) {
                        onError.accept(new RuntimeException("HTTP error: " + response.statusCode()));
                        return;
                    }

                    response.body().forEach(line -> {
                        if (line.startsWith("data: ")) {
                            String jsonStr = line.substring(6).trim();
                            if (jsonStr.isEmpty()) return;

                            try {
                                JSONObject event = new JSONObject(jsonStr);
                                String type = event.optString("type");

                                if ("content_block_delta".equals(type)) {
                                    JSONObject delta = event.optJSONObject("delta");
                                    if (delta != null && "text_delta".equals(delta.optString("type"))) {
                                        onDelta.accept(delta.optString("text"));
                                    }
                                } else if ("message_stop".equals(type)) {
                                    onComplete.run();
                                }
                            } catch (Exception ignored) {}
                        }
                    });
                })
                .exceptionally(throwable -> {
                    onError.accept(throwable);
                    return null;
                });
    }
}