package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

final class Http {

    private Http() {}

    static void setCors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers",
                "Content-Type, Authorization, x-api-key, anthropic-beta, Accept");
    }

    static void emptyOk(HttpExchange ex) throws IOException {
        ex.sendResponseHeaders(204, -1);
        ex.close();
    }

    static void writeJson(HttpExchange ex, int status, JSONObject obj) throws IOException {
        byte[] b = obj.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        ex.close();
    }

    static void writeError(HttpExchange ex, int status, String msg) throws IOException {
        JSONObject inner = new JSONObject();
        inner.put("message", msg == null ? "error" : msg);
        JSONObject o = new JSONObject();
        o.put("error", inner);
        writeJson(ex, status, o);
    }

    static String readBody(InputStream is, long limit) throws IOException {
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