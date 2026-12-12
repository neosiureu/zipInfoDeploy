package com.zipinfo.service.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.service.jobs.Jobs;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 시험 C2(7-1 설계 g판 5.1·7절): 토큰, 202·200·503·404, JSON 꼴, 127.0.0.1에만 열림. 일 줄 쪽은 가짜다. */
class ApiTest {
    static final ObjectMapper M = new ObjectMapper();
    static final String TOKEN = "test-token-1234";
    HttpServer server;
    Api api;
    final List<Jobs.Request> got = Collections.synchronizedList(new ArrayList<>());
    final HttpClient http = HttpClient.newHttpClient();
    String base;

    @BeforeEach
    void start() throws Exception {
        server = Api.bind(0);
        api = new Api(server, new Api.Backend() {
            @Override
            public Jobs.Reply submit(Jobs.Request r) {
                got.add(r);
                Map<String, Object> m = new LinkedHashMap<>();
                if ("T5".equals(r.type())) {
                    m.put("status", "busy");
                    return new Jobs.Reply(503, m);
                }
                m.put("job", UUID.randomUUID().toString());
                m.put("status", "queued");
                m.put("new", true);
                return new Jobs.Reply(202, m);
            }

            @Override
            public Jobs.Reply get(String id) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("status", id.startsWith("0") ? "unknown" : "done");
                return new Jobs.Reply(id.startsWith("0") ? 404 : 200, m);
            }

            @Override
            public Jobs.Reply health() {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ready", true);
                return new Jobs.Reply(200, m);
            }
        }, TOKEN, s -> { });
        api.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        if (token != null) {
            b.header(Api.TOKEN_HEADER, token);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    static ObjectNode body() {
        ObjectNode n = M.createObjectNode();
        ObjectNode l = n.putObject("listing");
        for (String k : Listing.NINE) {
            l.put(k, "1");
        }
        l.putNull("stockFeeMonth");
        n.put("type", "T1");
        n.putNull("months");
        return n;
    }

    @Test
    void loopbackOnly() {
        assertTrue(server.getAddress().getAddress().isLoopbackAddress());
    }

    @Test
    void token() throws Exception {
        assertEquals(401, call("GET", "/v1/health", null, null).statusCode());
        assertEquals(401, call("GET", "/v1/health", "other-token", null).statusCode());
        assertEquals(401, call("POST", "/v1/jobs", null, body().toString()).statusCode());
        HttpResponse<String> ok = call("GET", "/v1/health", TOKEN, null);
        assertEquals(200, ok.statusCode());
        assertTrue(ok.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals(0, got.size());
    }

    @Test
    void postShapes() throws Exception {
        HttpResponse<String> r = call("POST", "/v1/jobs", TOKEN, body().toString());
        assertEquals(202, r.statusCode());
        JsonNode j = M.readTree(r.body());
        assertEquals(true, j.get("new").asBoolean());
        assertEquals(1, got.size());
        assertEquals(Listing.NINE, List.copyOf(got.get(0).listing().keySet()));
        assertEquals(null, got.get(0).listing().get("stockFeeMonth"));
        ObjectNode t3 = body();
        t3.put("type", "T3").put("months", 3);
        assertEquals(202, call("POST", "/v1/jobs", TOKEN, t3.toString()).statusCode());
        assertEquals(3, got.get(1).months());
        ObjectNode busy = body();
        busy.put("type", "T5");
        assertEquals(503, call("POST", "/v1/jobs", TOKEN, busy.toString()).statusCode());

        List<String> bad = new ArrayList<>();
        bad.add("{");
        bad.add("[]");
        ObjectNode extra = body();
        extra.put("user", "x");
        bad.add(extra.toString());
        ObjectNode missing = body();
        ((ObjectNode) missing.get("listing")).remove("stockName");
        bad.add(missing.toString());
        ObjectNode tenth = body();
        ((ObjectNode) tenth.get("listing")).put("memberNo", "1");
        bad.add(tenth.toString());
        ObjectNode number = body();
        ((ObjectNode) number.get("listing")).put("stockSellPrice", 350000000);
        bad.add(number.toString());
        ObjectNode monthsText = body();
        monthsText.put("months", "3");
        bad.add(monthsText.toString());
        ObjectNode noType = body();
        noType.remove("type");
        bad.add(noType.toString());
        String whole = body().toString();
        bad.add(whole.substring(0, whole.length() - 1) + ",\"type\":\"T1\"}");
        bad.add(whole + " {}");
        int before = got.size();
        for (String b : bad) {
            assertEquals(400, call("POST", "/v1/jobs", TOKEN, b).statusCode());
        }
        assertEquals(before, got.size(), "꼴이 틀리면 일 줄까지 가지 않는다");
        assertEquals(413, call("POST", "/v1/jobs", TOKEN, "x".repeat(Api.MAX_BODY + 1)).statusCode());
    }

    @Test
    void routes() throws Exception {
        String id = UUID.randomUUID().toString();
        String known = "a" + id.substring(1);
        assertEquals(200, call("GET", "/v1/jobs/" + known, TOKEN, null).statusCode());
        assertEquals(404, call("GET", "/v1/jobs/" + "0" + id.substring(1), TOKEN, null).statusCode());
        assertEquals(404, call("GET", "/v1/jobs/../health", TOKEN, null).statusCode());
        assertEquals(404, call("GET", "/v1/jobs/not-a-job", TOKEN, null).statusCode());
        assertEquals(405, call("GET", "/v1/jobs", TOKEN, null).statusCode());
        assertEquals(405, call("DELETE", "/v1/jobs/" + known, TOKEN, null).statusCode());
        assertEquals(405, call("POST", "/v1/health", TOKEN, "{}").statusCode());
        assertEquals(404, call("GET", "/", TOKEN, null).statusCode());
        System.out.println("C2 HTTP: 127.0.0.1만, 토큰 401, 202·503·400·413·404·405, JSON");
    }
}
