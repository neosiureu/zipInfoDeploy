package com.zipinfo.service.web;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.service.jobs.Jobs;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 일꾼 HTTP(7-1 설계 g판 5.1). 127.0.0.1에만 연다.
 * <ul>
 * <li>모든 요청에 {@code X-Worker-Token} 머리가 있어야 한다. 값은 일꾼과 백엔드가 같은 환경 변수({@link #TOKEN_ENV})로 받는다. 없거나 다르면 401.</li>
 * <li>{@code POST /v1/jobs}: 몸 {@code {"listing": {아홉 칸: 글 또는 null}, "type": "T1", "months": null}}. 아홉 칸 밖의 칸, 글이 아닌 값,
 *     모르는 칸, 두 번 나온 칸, JSON 뒤의 글은 400이다. 몸은 16KB까지(넘으면 413).</li>
 * <li>{@code GET /v1/jobs/{id}}, {@code GET /v1/health}</li>
 * <li>답은 UTF-8 JSON이다. 로그에는 경로와 상태만 남긴다(매물 글·토큰은 남기지 않는다).</li>
 * </ul>
 */
public final class Api {
    public static final String TOKEN_ENV = "AI_WORKER_TOKEN";
    public static final String TOKEN_HEADER = "X-Worker-Token";
    public static final int MAX_BODY = 16 * 1024;
    /** 몸 읽기는 엄격하다: 같은 칸이 두 번 나오거나 JSON 뒤에 글이 더 있으면 400이다. */
    private static final ObjectMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern JOB_PATH = Pattern.compile("/v1/jobs/([0-9a-f-]{36})");
    private static final Set<String> BODY_KEYS = Set.of("listing", "type", "months");

    /** 일 줄 쪽(운영은 Jobs). */
    public interface Backend {
        Jobs.Reply submit(Jobs.Request r);

        Jobs.Reply get(String id);

        Jobs.Reply health();
    }

    private final HttpServer server;
    private final Backend backend;
    private final byte[] token;
    private final Consumer<String> log;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "http");
        t.setDaemon(true);
        return t;
    });

    /** 127.0.0.1의 그 포트를 잡는다(0이면 빈 포트). 다른 프로그램이 잡고 있으면 IOException. */
    public static HttpServer bind(int port) throws IOException {
        return HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 50);
    }

    public Api(HttpServer server, Backend backend, String token, Consumer<String> log) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("일꾼 토큰이 없다");
        }
        this.server = server;
        this.backend = backend;
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.log = log;
    }

    public void start() {
        server.createContext("/", this::handle);
        server.setExecutor(pool);
        server.start();
    }

    public void stop() {
        server.stop(0);
        pool.shutdownNow();
    }

    private void handle(HttpExchange ex) throws IOException {
        int status = 500;
        String path = ex.getRequestURI().getPath();
        try {
            Jobs.Reply reply = route(ex, path);
            status = reply.status();
            send(ex, reply);
        } catch (RuntimeException e) {
            log.accept("HTTP 처리 중 예외: " + e.getClass().getName());
            send(ex, Jobs.bad("처리 중 예외"), 500);
        } finally {
            ex.close();
            log.accept("HTTP " + ex.getRequestMethod() + " " + (path.startsWith("/v1/jobs/") ? "/v1/jobs/{id}" : path) + " " + status);
        }
    }

    private Jobs.Reply route(HttpExchange ex, String path) throws IOException {
        String got = ex.getRequestHeaders().getFirst(TOKEN_HEADER);
        if (got == null || !MessageDigest.isEqual(token, got.getBytes(StandardCharsets.UTF_8))) {
            return reply(401, "unauthorized");
        }
        String method = ex.getRequestMethod();
        if (path.equals("/v1/jobs")) {
            if (!method.equals("POST")) {
                return reply(405, "method_not_allowed");
            }
            byte[] body = readBody(ex.getRequestBody());
            if (body == null) {
                return reply(413, "too_large");
            }
            Jobs.Request req = parse(body);
            return req == null ? Jobs.bad("몸 꼴") : backend.submit(req);
        }
        if (path.startsWith("/v1/jobs/")) {
            if (!method.equals("GET")) {
                return reply(405, "method_not_allowed");
            }
            var m = JOB_PATH.matcher(path);
            return m.matches() ? backend.get(m.group(1)) : reply(404, "unknown");
        }
        if (path.equals("/v1/health")) {
            return method.equals("GET") ? backend.health() : reply(405, "method_not_allowed");
        }
        return reply(404, "unknown");
    }

    /** 16KB를 넘으면 null. */
    private static byte[] readBody(InputStream in) throws IOException {
        byte[] b = in.readNBytes(MAX_BODY + 1);
        return b.length > MAX_BODY ? null : b;
    }

    /** 꼴이 맞으면 요청, 아니면 null. */
    static Jobs.Request parse(byte[] body) {
        JsonNode n;
        try {
            n = JSON.readTree(body);
        } catch (IOException e) {
            return null;
        }
        if (n == null || !n.isObject()) {
            return null;
        }
        Iterator<String> names = n.fieldNames();
        while (names.hasNext()) {
            if (!BODY_KEYS.contains(names.next())) {
                return null;
            }
        }
        JsonNode l = n.get("listing");
        JsonNode t = n.get("type");
        JsonNode m = n.get("months");
        if (l == null || !l.isObject() || l.size() != Listing.NINE.size() || t == null || !t.isTextual()) {
            return null;
        }
        Map<String, String> listing = new LinkedHashMap<>();
        for (String k : Listing.NINE) {
            JsonNode v = l.get(k);
            if (v == null || !(v.isTextual() || v.isNull())) {
                return null;
            }
            listing.put(k, v.isNull() ? null : v.asText());
        }
        Integer months = null;
        if (m != null && !m.isNull()) {
            if (!m.isInt()) {
                return null;
            }
            months = m.asInt();
        }
        return new Jobs.Request(listing, t.asText(), months);
    }

    private static Jobs.Reply reply(int status, String what) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", what);
        return new Jobs.Reply(status, m);
    }

    private static void send(HttpExchange ex, Jobs.Reply r) throws IOException {
        send(ex, r, r.status());
    }

    private static void send(HttpExchange ex, Jobs.Reply r, int status) throws IOException {
        byte[] b = JSON.writeValueAsBytes(r.body());
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
        }
    }
}
