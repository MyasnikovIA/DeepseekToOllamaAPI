package ru.miacomsoft.api.utils;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.api.AppConfig;
import ru.miacomsoft.api.Auth;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;


public final class Http {

    private Http() {
    }

    /** Публичный — команды из подпакета commands тоже ставят CORS-заголовки. */
    public static void setCors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers",
                "Content-Type, Authorization, x-api-key, anthropic-beta, Accept");
    }

    /**
     * Единая точка входа для всех обработчиков:
     *   - OPTIONS → 204 (CORS preflight) и false;
     *   - невалидный / отсутствующий ключ → 401 и false;
     *   - иначе → true, обработчик продолжает работу.
     */
    public static boolean gate(HttpExchange ex) throws IOException {
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            emptyOk(ex);
            return false;
        }
        if (Auth.check(ex, AppConfig.current().apiKeys)) {
            return true;
        }
        writeError(ex, 401, "unauthorized: missing or invalid API key");
        return false;
    }

    public static void emptyOk(HttpExchange ex) throws IOException {
        ex.sendResponseHeaders(204, -1);
        ex.close();
    }

    public static void writeJson(HttpExchange ex, int status, JSONObject obj) throws IOException {
        byte[] b = obj.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        ex.close();
    }

    public static void writeError(HttpExchange ex, int status, String msg) throws IOException {
        JSONObject inner = new JSONObject();
        inner.put("message", msg == null ? "error" : msg);
        JSONObject o = new JSONObject();
        o.put("error", inner);
        writeJson(ex, status, o);
    }

    public static String readBody(InputStream is, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = is.read(buf)) > 0) {
            total += n;
            if (total > limit) throw new IOException("body exceeds " + limit + " bytes");
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}