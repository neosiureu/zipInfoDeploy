package com.zipinfo.service.engine;

import static com.zipinfo.service.engine.FakeModel.tool;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.data.Alerts;
import com.zipinfo.data.version.VersionStore;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Serve;
import com.zipinfo.service.web.Api;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 시험 B6(7-1 설계 g판 4.7·7절): serve 차례. 포트를 먼저 잡아 둘째 serve는 주소 파일을 건드리지 않고 끝난다(끝 코드 1에 해당하는 StartFailed).
 * 도로명주소 키 변수 없이 켜져 쌓인 주소를 찾고, 새 주소는 RETRY_LATER와 JUSO_KEY 한 줄. 작은 판으로 일 하나를 HTTP로 끝까지 돌린다.
 * 모델은 가짜, 판 가게는 가짜(작은 판), 도로명주소 부르는 쪽은 운영 것(키가 없어 지을 때 키 갈래)이다.
 */
class ServeTest {
    static final ObjectMapper M = new ObjectMapper();
    static final String TOKEN = "serve-test-token";
    @TempDir
    Path tmp;

    static Versions.Store store(AtomicReference<VersionStore.Pinned> cur) {
        return new Versions.Store() {
            @Override
            public VersionStore.Pinned pin() {
                return cur.get();
            }

            @Override
            public void close() {}
        };
    }

    @Test
    void serveOrderKeylessAddressesAndOneJob() throws Exception {
        Path root = tmp.resolve("root");
        Path road = root.resolve("juso").resolve("juso_road.csv");
        Files.createDirectories(road.getParent());
        String mini = MiniData.ROAD + ",1,1,T,1,9999110100,99000," + MiniData.ROAD + ",가나도,다라시 마바구,가동,,0,12,0,9999110100100120000000001\n";
        Files.write(road, (Files.readString(Frozen.JUSO, StandardCharsets.UTF_8) + mini).getBytes(StandardCharsets.UTF_8));
        DataSet data = MiniData.data(tmp.resolve("d"), null, new Window("202312", "202611", 3));
        AtomicReference<VersionStore.Pinned> cur = new AtomicReference<>(new VersionStore.Pinned("v20261201-000000", data));
        FakeModel model = new FakeModel().then(tool("t1", "trade_stats", OneRunTest.stats()))
                .then(tool("t2", "compare_prices", M.createObjectNode().put("listing_evidence", "매물.가격").put("basis_evidence", "S1.기준")))
                .then(tool("t3", "submit_report", OneRunTest.report()));
        Serve.Deps deps = new Serve.Deps(Clock.systemUTC(), k -> model, null, () -> store(cur));
        Map<String, String> env = new HashMap<>();
        env.put("ANTHROPIC_API_KEY", "sk-ant-test-0000");
        env.put(Api.TOKEN_ENV, TOKEN);
        ByteArrayOutputStream s1 = new ByteArrayOutputStream();
        Serve.Running r1 = Serve.start(Frozen.EXP, root, 0, env, new PrintStream(s1, true, StandardCharsets.UTF_8), deps);
        try {
            int port = r1.port();
            byte[] before = Files.readAllBytes(road);
            FileTime mtime = Files.getLastModifiedTime(road);
            ByteArrayOutputStream s2 = new ByteArrayOutputStream();
            assertThrows(Serve.StartFailed.class, () -> Serve.start(Frozen.EXP, root, port, env, new PrintStream(s2, true, StandardCharsets.UTF_8), deps));
            assertTrue(s2.toString(StandardCharsets.UTF_8).contains("잡지 못했다"));
            assertArrayEquals(before, Files.readAllBytes(road), "둘째 serve는 주소 파일을 건드리지 않는다");
            assertEquals(mtime, Files.getLastModifiedTime(road));
            assertFalse(Files.exists(root.resolve("failed")));

            HttpClient http = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;
            Map<String, String> frozen = new HashMap<>();
            Map<String, String> row = Frozen.listings().get(0);
            for (String k : Listing.NINE) {
                frozen.put(k, row.get(k));
            }
            JsonNode out = post(http, base, frozen, "T1");
            assertEquals("OUT_OF_SCOPE", out.path("kind").asText(), "쌓인 주소로 풀리고(키 없이) 작은 판의 범위 밖");
            assertTrue(Alerts.read(root).stream().noneMatch(l -> l.get(2).equals("JUSO_KEY")));

            Map<String, String> unknown = new HashMap<>(frozen);
            unknown.put("stockAddress", row.get("stockAddress").split("\\^\\^\\^", -1)[0] + "^^^가나시 가나동 1-2^^^");
            for (int i = 0; i < 2; i++) {
                JsonNode u = post(http, base, unknown, "T1");
                assertEquals("RETRY_LATER", u.path("kind").asText());
                assertEquals("ADDRESS_CALL", u.path("cause").asText());
            }
            assertEquals(1, Alerts.read(root).stream().filter(l -> l.get(2).equals("JUSO_KEY")).count(), "JUSO_KEY 알림은 한 줄");

            JsonNode a = post(http, base, MiniData.dbForm("350000000"), "T1");
            assertTrue(a.path("new").asBoolean());
            String job = a.path("job").asText();
            JsonNode done = null;
            for (int i = 0; i < 300; i++) {
                done = get(http, base + "/v1/jobs/" + job);
                if (done.path("status").asText().equals("done") || done.path("status").asText().equals("failed")) {
                    break;
                }
                Thread.sleep(20);
            }
            assertEquals("done", done.path("status").asText(), String.valueOf(done.path("kind")));
            assertTrue(!done.path("answer").asText().isEmpty());
            assertEquals("v20261201-000000", done.path("version").path("id").asText());
            LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
            assertTrue(Files.exists(RunLog.file(root, today, job)), "기록 파일");
            assertEquals(1, Files.readAllLines(com.zipinfo.service.jobs.Spend.file(root, today)).size(), "하루 돈 한 줄");
            JsonNode h = get(http, base + "/v1/health");
            assertTrue(h.path("ready").asBoolean());
            assertEquals("v20261201-000000", h.path("version").path("id").asText());
            try (Stream<Path> s = Files.list(root.resolve("calls"))) {
                assertEquals(List.of(), s.toList(), "키가 없어 부르지 않았으니 부르기 기록도 없다");
            }
        } finally {
            r1.close(Duration.ZERO);
        }
        String screen = s1.toString(StandardCharsets.UTF_8);
        assertTrue(screen.contains("경고: 도로명주소 키 변수"));
        assertTrue(screen.contains("판 v20261201-000000"));
        assertFalse(screen.contains("sk-ant-test") || screen.contains(TOKEN), "화면에 키·토큰이 없다");
        System.out.println("B6 serve: 포트 먼저(둘째는 파일을 건드리지 않음), 키 없이 쌓인 주소, 새 주소는 RETRY_LATER와 JUSO_KEY 한 줄, 일 하나 끝까지");
    }

    /**
     * 끄기 차례(상대 검토): 일 줄을 먼저 닫는다. 끄는 동안 새 일은 503이고, 도는 일의 GET은 살아 있어 끝난 답을 받아 간다.
     * grace가 지난 뒤에야 HTTP가 닫힌다.
     */
    @Test
    void closeKeepsAnswersReachable() throws Exception {
        Path root = tmp.resolve("root");
        Path road = root.resolve("juso").resolve("juso_road.csv");
        Files.createDirectories(road.getParent());
        String mini = MiniData.ROAD + ",1,1,T,1,9999110100,99000," + MiniData.ROAD + ",가나도,다라시 마바구,가동,,0,12,0,9999110100100120000000001\n";
        Files.write(road, (Files.readString(Frozen.JUSO, StandardCharsets.UTF_8) + mini).getBytes(StandardCharsets.UTF_8));
        DataSet data = MiniData.data(tmp.resolve("d"), null, new Window("202312", "202611", 3));
        AtomicReference<VersionStore.Pinned> cur = new AtomicReference<>(new VersionStore.Pinned("v20261201-000000", data));
        FakeModel model = new FakeModel().then(() -> {
            Thread.sleep(1200);
            return tool("t1", "trade_stats", OneRunTest.stats());
        }).then(tool("t2", "compare_prices", M.createObjectNode().put("listing_evidence", "매물.가격").put("basis_evidence", "S1.기준")))
                .then(tool("t3", "submit_report", OneRunTest.report()));
        Serve.Deps deps = new Serve.Deps(Clock.systemUTC(), k -> model, null, () -> store(cur));
        Map<String, String> env = new HashMap<>();
        env.put("ANTHROPIC_API_KEY", "sk-ant-test-0000");
        env.put(Api.TOKEN_ENV, TOKEN);
        Serve.Running r = Serve.start(Frozen.EXP, root, 0, env, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), deps);
        Thread closer = new Thread(() -> r.close(Duration.ofMillis(1500)));
        try {
            HttpClient http = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + r.port();
            String job = post(http, base, MiniData.dbForm("350000000"), "T1").path("job").asText();
            for (int i = 0; i < 200 && !get(http, base + "/v1/jobs/" + job).path("status").asText().equals("running"); i++) {
                Thread.sleep(10);
            }
            closer.start();
            Thread.sleep(200);
            HttpResponse<String> late = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/jobs")).header(Api.TOKEN_HEADER, TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, late.statusCode(), "꼴이 틀린 몸은 끄는 중에도 400(일 줄까지 가지 않는다)");
            JsonNode busy = post(http, base, MiniData.dbForm("350001000"), "T1");
            assertEquals("busy", busy.path("status").asText(), "끄는 중에는 새 일을 받지 않는다");
            assertEquals("running", get(http, base + "/v1/jobs/" + job).path("status").asText(), "끄는 중에도 GET은 산다");
            assertFalse(get(http, base + "/v1/health").path("ready").asBoolean());
            JsonNode done = null;
            for (int i = 0; i < 300; i++) {
                done = get(http, base + "/v1/jobs/" + job);
                if (!done.path("status").asText().equals("running")) {
                    break;
                }
                Thread.sleep(10);
            }
            assertEquals("done", done.path("status").asText(), "끄는 중에 끝난 답을 받아 간다");
            assertTrue(!done.path("answer").asText().isEmpty());
            closer.join(10_000);
            assertFalse(closer.isAlive());
            assertThrows(java.io.IOException.class, () -> get(http, base + "/v1/health"), "다 끈 뒤에는 HTTP가 닫혀 있다");
        } finally {
            r.close(Duration.ZERO);
            closer.join(10_000);
        }
        System.out.println("B6 끄기: 일 줄 먼저 닫음(새 일 busy), 끄는 동안 GET이 살아 끝난 답을 받아 감, 그 뒤 HTTP를 닫음");
    }

    JsonNode post(HttpClient http, String base, Map<String, String> listing, String type) throws Exception {
        ObjectNode b = M.createObjectNode();
        ObjectNode l = b.putObject("listing");
        for (String k : Listing.NINE) {
            String v = listing.get(k);
            if (v == null) {
                l.putNull(k);
            } else {
                l.put(k, v);
            }
        }
        b.put("type", type).putNull("months");
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/jobs")).header(Api.TOKEN_HEADER, TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(b.toString())).build(), HttpResponse.BodyHandlers.ofString());
        return M.readTree(r.body());
    }

    JsonNode get(HttpClient http, String url) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).header(Api.TOKEN_HEADER, TOKEN).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        return M.readTree(r.body());
    }
}
