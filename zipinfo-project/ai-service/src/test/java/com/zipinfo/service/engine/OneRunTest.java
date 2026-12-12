package com.zipinfo.service.engine;

import static com.zipinfo.service.engine.FakeModel.end;
import static com.zipinfo.service.engine.FakeModel.error;
import static com.zipinfo.service.engine.FakeModel.tool;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.ai.model.ModelError;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.data.juso.JusoException;
import com.zipinfo.data.juso.LiveAddressException;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import com.zipinfo.service.input.Questions;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 시험 B1(7-1 설계 g판 4.5·7절): 가짜 모델로 한 실행. 판은 c11(카드 v2, ④), 자료는 지어낸 작은 판(MiniData)이다.
 * SUBMITTED·턴 상한, RETRY 다시 보내기(기다림이 남은 시간 안일 때만, retry-after 포함), 멈춤 갈래, 3분(느린 모델은 모델 스레드만 끊고,
 * 느린 도구는 끝까지 돌림), 실행 중 주소 실패, 뜻밖의 예외, 돈 셈, 기록 꼴.
 */
class OneRunTest {
    static final ObjectMapper M = new ObjectMapper();
    static Engine engine;
    static ExecutorService pool;
    @TempDir
    Path tmp;

    @BeforeAll
    static void load() throws Exception {
        engine = Engine.load(Frozen.EXP);
        pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "model-" + System.nanoTime());
            t.setDaemon(true);
            return t;
        });
    }

    @AfterAll
    static void down() {
        pool.shutdownNow();
    }

    /** 가짜 시계: 기다림이 시계를 민다. */
    static final class FakeTime {
        long now;
        final List<Long> slept = new ArrayList<>();
        final LongSupplier nanos = () -> now;
        final OneRun.Sleeper sleeper = ms -> {
            slept.add(ms);
            now += ms * 1_000_000L;
        };
    }

    record Ran(OneRun.Result result, List<JsonNode> log) {
        List<String> types() {
            return log.stream().map(n -> n.path("type").asText()).toList();
        }
    }

    Ran run(FakeModel model, DataSet data, Duration limit, LongSupplier nanos, OneRun.Sleeper sleeper) throws Exception {
        OneRun one = new OneRun(engine, model, pool, nanos, sleeper, limit, "시험");
        Questions.Question q = new Questions.Question("T1", 12, 0, "가단지 가격이 주변 시세보다 어떤가요?");
        OneRun.Job job = new OneRun.Job("job-1", MiniData.listing("job-1"), MiniData.meta("job-1"), q, "v20261201-000000", data);
        Path f = tmp.resolve("runs").resolve(System.nanoTime() + ".jsonl");
        OneRun.Result r;
        try (RunLog log = RunLog.create(f, Clock.systemUTC())) {
            r = one.run(job, log);
        }
        List<JsonNode> lines = new ArrayList<>();
        for (String s : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            lines.add(M.readTree(s));
        }
        return new Ran(r, lines);
    }

    Ran run(FakeModel model, Duration limit) throws Exception {
        FakeTime t = new FakeTime();
        return run(model, MiniData.data(tmp), limit, t.nanos, t.sleeper);
    }

    static ObjectNode stats() {
        return M.createObjectNode().put("api", "apt_trade").put("region_code", "99991").put("start_month", "202610").put("end_month", "202610")
                .put("deal", "매매").put("dong", "").put("jibun", "");
    }

    static ObjectNode report() {
        ObjectNode r = M.createObjectNode().put("text", "이 매물은 주변보다 {가} {가.방향}.");
        r.putArray("stat_claims").addObject().put("slot", "나").put("value", 33741).put("unit", "만원").put("basis", "시군구")
                .put("start_month", "202610").put("end_month", "202610").put("sample_size", 4).put("provisional", true).put("evidence", "S1.기준");
        r.putArray("value_claims").addObject().put("slot", "가").put("value", 3.7).put("unit", "%").put("source", "계산").put("evidence", "C1.차이");
        r.putArray("context_claims");
        return r;
    }

    /** 한 응답의 돈(가짜 토큰: 입력 100, 캐시 읽기 1000, 캐시 쓰기 5분 200, 출력 50). */
    static BigDecimal oneTurn() {
        Settings s = engine.settings();
        return s.prices().withCache(s.model().model(), new Prices.Use(100, 1000, 200, 0, 50));
    }

    @Test
    void submitted() throws Exception {
        FakeModel m = new FakeModel().then(tool("t1", "trade_stats", stats()))
                .then(tool("t2", "compare_prices", M.createObjectNode().put("listing_evidence", "매물.가격").put("basis_evidence", "S1.기준")))
                .then(tool("t3", "submit_report", report()));
        Ran r = run(m, OneRun.RUN_LIMIT);
        assertTrue(r.result().done(), r.result().toString());
        assertEquals("SUBMITTED", r.result().outcome());
        assertEquals(3, r.result().turns());
        assertTrue(r.result().answer() != null && !r.result().answer().isEmpty());
        assertEquals(0, oneTurn().multiply(BigDecimal.valueOf(3)).compareTo(r.result().costUsd()));
        assertEquals(List.of("send", "send", "send"), m.calls);
        assertTrue(m.threads.stream().allMatch(t -> t.startsWith("model-")), "모델 부르기는 모델 스레드에서");
        List<String> types = r.types();
        assertEquals("service_run", types.get(0));
        assertEquals("end", types.get(types.size() - 1));
        assertTrue(types.contains("first_message") && types.contains("accepted") && types.contains("submit"));
        assertEquals(3, types.stream().filter("response"::equals).count());
        JsonNode h = r.log().get(0);
        assertEquals("c11", h.path("variant").asText());
        assertEquals(Locks.SETTINGS, h.path("locks").path("settings").asText());
        assertEquals("T1", h.path("question").path("type").asText());
        assertEquals("202311~202610", h.path("version").path("window").asText());
        assertEquals(180, h.path("run_limit_seconds").asInt());
        JsonNode e = r.log().get(r.log().size() - 1);
        assertEquals("SUBMITTED", e.path("outcome").asText());
        assertTrue(e.path("kind").isNull());
        System.out.println("B1 SUBMITTED: 턴 3, 돈 $" + r.result().costUsd().toPlainString() + ", 기록 사건 " + types.size() + "줄");
    }

    @Test
    void turnLimitAndNoSubmit() throws Exception {
        FakeModel m = new FakeModel();
        for (int i = 0; i < 20; i++) {
            m.then(tool("t" + i, "convert_area", M.createObjectNode().put("area_evidence", "매물.면적").put("to_unit", "평")));
        }
        Ran r = run(m, OneRun.RUN_LIMIT);
        assertEquals(Kind.NO_ANSWER, r.result().kind());
        assertEquals("FAILED_TURN_LIMIT", r.result().outcome());
        assertEquals(20, r.result().turns());

        Ran n = run(new FakeModel().then(end()).then(end()), OneRun.RUN_LIMIT);
        assertEquals(Kind.NO_ANSWER, n.result().kind());
        assertEquals("FAILED_NO_SUBMIT", n.result().outcome());
        assertEquals(2, n.result().turns());
    }

    @Test
    void retryResendsSameRequest() throws Exception {
        FakeTime t = new FakeTime();
        FakeModel m = new FakeModel().then(error(ModelError.Category.RETRY, 529, "overloaded_error", "", null)).then(end()).then(end());
        Ran r = run(m, MiniData.data(tmp), OneRun.RUN_LIMIT, t.nanos, t.sleeper);
        assertEquals(List.of("send", "resend", "send"), m.calls, "다시 보내기는 resume → resend");
        assertEquals(List.of(2000L), t.slept);
        assertEquals("FAILED_NO_SUBMIT", r.result().outcome());
        assertEquals(2, r.result().turns(), "다시 보낸 요청은 턴으로 세지 않는다");
        assertEquals(1, r.types().stream().filter("attempt"::equals).count());

        FakeTime t2 = new FakeTime();
        FakeModel ra = new FakeModel().then(error(ModelError.Category.RETRY, 429, "rate_limit_error", "", 5L)).then(end()).then(end());
        run(ra, MiniData.data(tmp), OneRun.RUN_LIMIT, t2.nanos, t2.sleeper);
        assertEquals(List.of(5000L), t2.slept, "retry-after가 크면 그 값");

        FakeTime t3 = new FakeTime();
        FakeModel ra2 = new FakeModel().then(error(ModelError.Category.RETRY, 429, "rate_limit_error", "", 1L)).then(end()).then(end());
        run(ra2, MiniData.data(tmp), OneRun.RUN_LIMIT, t3.nanos, t3.sleeper);
        assertEquals(List.of(2000L), t3.slept, "retry-after가 작으면 2초");
    }

    /** 재시도는 요청마다 센다(상대 검토, 7-1 중간 판): 앞 요청이 다시 보내기로 살면 다음 요청의 실패는 0부터. */
    @Test
    void retryCountsPerRequest() throws Exception {
        FakeTime t = new FakeTime();
        FakeModel m = new FakeModel().then(error(ModelError.Category.RETRY, 529, "overloaded_error", "", null))
                .then(error(ModelError.Category.RETRY, 529, "overloaded_error", "", null))
                .then(tool("t1", "convert_area", M.createObjectNode().put("area_evidence", "매물.면적").put("to_unit", "평")))
                .then(error(ModelError.Category.RETRY, 529, "overloaded_error", "", null))
                .then(error(ModelError.Category.RETRY, 529, "overloaded_error", "", null)).then(end()).then(end());
        Ran r = run(m, MiniData.data(tmp), OneRun.RUN_LIMIT, t.nanos, t.sleeper);
        assertEquals(List.of(2000L, 4000L, 2000L, 4000L), t.slept);
        assertEquals("FAILED_NO_SUBMIT", r.result().outcome());
        assertEquals(3, r.result().turns());
        List<Integer> turns = r.log().stream().filter(n -> n.path("type").asText().equals("attempt")).map(n -> n.path("turn").asInt()).toList();
        assertEquals(List.of(1, 1, 2, 2), turns, "attempt 사건의 turn 칸(하네스와 같은 꼴)");
        List<Integer> attempts = r.log().stream().filter(n -> n.path("type").asText().equals("attempt")).map(n -> n.path("attempt").asInt())
                .toList();
        assertEquals(List.of(1, 2, 1, 2), attempts);
    }

    @Test
    void retryGivesUp() throws Exception {
        FakeTime t = new FakeTime();
        FakeModel m = new FakeModel();
        for (int i = 0; i < 4; i++) {
            m.then(error(ModelError.Category.RETRY, 0, "connection", "", null));
        }
        Ran r = run(m, MiniData.data(tmp), OneRun.RUN_LIMIT, t.nanos, t.sleeper);
        assertEquals(Kind.RETRY_LATER, r.result().kind());
        assertEquals(Refusal.Cause.MODEL, r.result().cause());
        assertEquals(List.of(2000L, 4000L, 8000L), t.slept);
        assertEquals(List.of("send", "resend", "resend", "resend"), m.calls, "첫 시도를 넣어 네 번");

        FakeTime t2 = new FakeTime();
        FakeModel m2 = new FakeModel();
        for (int i = 0; i < 3; i++) {
            m2.then(error(ModelError.Category.RETRY, 500, "api_error", "", null));
        }
        Ran r2 = run(m2, MiniData.data(tmp), Duration.ofSeconds(10), t2.nanos, t2.sleeper);
        assertEquals(Refusal.Cause.MODEL, r2.result().cause());
        assertEquals(List.of(2000L, 4000L), t2.slept, "남은 10초에 8초 기다림이 들지 않으면 다시 보내지 않는다");

        FakeTime t3 = new FakeTime();
        FakeModel m3 = new FakeModel().then(error(ModelError.Category.RETRY, 429, "rate_limit_error", "", 30L));
        Ran r3 = run(m3, MiniData.data(tmp), Duration.ofSeconds(10), t3.nanos, t3.sleeper);
        assertEquals(Kind.RETRY_LATER, r3.result().kind());
        assertEquals(List.of(), t3.slept, "retry-after가 남은 시간보다 길면 기다리지 않는다");
    }

    @Test
    void pausingCategories() throws Exception {
        Ran a = run(new FakeModel().then(error(ModelError.Category.RESUME_LATER, 429, "rate_limit_error", "enforced_spend_limit_reached", null)),
                OneRun.RUN_LIMIT);
        assertEquals(Kind.PAUSED, a.result().kind());
        assertEquals(new OneRun.PauseInfo("RESUME_LATER", 429, "rate_limit_error", "enforced_spend_limit_reached"), a.result().pause());
        Ran b = run(new FakeModel().then(error(ModelError.Category.STOP_AND_LOOK, 401, "authentication_error", "", null)), OneRun.RUN_LIMIT);
        assertEquals(Kind.PAUSED, b.result().kind());
        assertEquals(401, b.result().pause().status());
        assertEquals("STOP_AND_LOOK", b.result().outcome());
    }

    @Test
    void slowModelCutOnlyModelThread() throws Exception {
        FakeModel m = new FakeModel().then(FakeModel.slow(5_000));
        long t0 = System.nanoTime();
        Ran r = run(m, MiniData.data(tmp), Duration.ofMillis(300), System::nanoTime, ms -> { });
        long took = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(Kind.RETRY_LATER, r.result().kind());
        assertEquals(Refusal.Cause.TIME, r.result().cause());
        assertEquals(1, r.result().cutCalls());
        assertEquals(0, OneRun.CUT_CALL_USD.compareTo(r.result().costUsd()), "끊긴 부름은 $0.012");
        assertTrue(took < 3_000, "3분(시험은 0.3초)에서 끝난다");
        assertFalse(Thread.currentThread().isInterrupted(), "루프 스레드에는 끊김 표지가 서지 않는다");
        for (int i = 0; i < 100 && m.interrupted.get() == 0; i++) {
            Thread.sleep(20);
        }
        assertEquals(1, m.interrupted.get(), "모델 스레드만 끊긴다");
    }

    @Test
    void slowToolRunsToEnd() throws Exception {
        AtomicBoolean finished = new AtomicBoolean();
        AtomicBoolean sawInterrupt = new AtomicBoolean();
        AddressSource slow = q -> {
            long end = System.nanoTime() + 600_000_000L;
            while (System.nanoTime() < end) {
                sawInterrupt.compareAndSet(false, Thread.currentThread().isInterrupted());
                Thread.onSpinWait();
            }
            finished.set(true);
            return List.of();
        };
        FakeModel m = new FakeModel().then(tool("t1", "search_address", M.createObjectNode().put("query", MiniData.ROAD))).then(end());
        Ran r = run(m, MiniData.data(tmp, slow), Duration.ofMillis(300), System::nanoTime, ms -> { });
        assertTrue(finished.get(), "도구는 끝까지 돈다");
        assertFalse(sawInterrupt.get(), "도구가 도는 루프 스레드에 끊김 표지가 서지 않는다");
        assertEquals(Refusal.Cause.TIME, r.result().cause());
        assertEquals(0, r.result().cutCalls(), "다음 모델 부름 앞에서 부르지 않고 끝낸다");
        assertEquals(List.of("send"), m.calls);
        assertTrue(r.types().contains("tool"), "끝까지 돈 도구의 사건이 남는다");
    }

    @Test
    void addressFailureAndException() throws Exception {
        AddressSource keyFail = q -> {
            throw new LiveAddressException("키", new JusoException("키 갈래", true));
        };
        FakeModel m = new FakeModel().then(tool("t1", "search_address", M.createObjectNode().put("query", "가나 다라로 1")));
        Ran r = run(m, MiniData.data(tmp, keyFail), OneRun.RUN_LIMIT, System::nanoTime, ms -> { });
        assertEquals(Kind.RETRY_LATER, r.result().kind());
        assertEquals(Refusal.Cause.ADDRESS_CALL, r.result().cause());
        assertTrue(r.result().jusoKey());

        AddressSource broken = q -> {
            throw new IllegalStateException("뜻밖");
        };
        FakeModel m2 = new FakeModel().then(tool("t1", "search_address", M.createObjectNode().put("query", "가나 다라로 1")));
        Ran r2 = run(m2, MiniData.data(tmp, broken), OneRun.RUN_LIMIT, System::nanoTime, ms -> { });
        assertEquals(Kind.NO_ANSWER, r2.result().kind());
        assertEquals("EXCEPTION", r2.result().outcome());
        assertEquals("java.lang.IllegalStateException", r2.result().errorClass());
        assertEquals("java.lang.IllegalStateException", r2.log().get(r2.log().size() - 1).path("error_class").asText());
        assertTrue(r2.types().contains("exception"));
        assertNull(r2.result().answer());
    }

    /** 느린 가짜 도로명주소 서버: 도구 하나가 Http의 본문 시간 제한(운영 30초, 시험 0.3초)으로 끝나고 실행은 RETRY_LATER(ADDRESS_CALL)다. */
    @Test
    void slowAddressServerEndsByHttpLimit() throws Exception {
        com.sun.net.httpserver.HttpServer srv = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        srv.setExecutor(Executors.newCachedThreadPool());
        srv.createContext("/", ex -> {
            try {
                Thread.sleep(3_000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            ex.sendResponseHeaders(500, -1);
            ex.close();
        });
        srv.start();
        try {
            String url = "http://127.0.0.1:" + srv.getAddress().getPort() + "/";
            com.zipinfo.data.juso.JusoClient client = new com.zipinfo.data.juso.JusoClient(
                    new com.zipinfo.data.fetch.Http(Duration.ofSeconds(1), Duration.ofMillis(300)), url, "시험키", List.of(2, 5), ms -> { }, () -> { });
            com.zipinfo.data.juso.LiveAddress live = com.zipinfo.data.juso.LiveAddress.open(tmp.resolve("juso/juso_road.csv"), Frozen.JUSO,
                    () -> client, new com.zipinfo.data.juso.JusoPager(Clock.systemUTC(), ms -> { }, 0));
            FakeModel m = new FakeModel().then(tool("t1", "search_address", M.createObjectNode().put("query", "가나시 마바로 1")));
            long t0 = System.nanoTime();
            Ran r = run(m, MiniData.data(tmp.resolve("d"), live), OneRun.RUN_LIMIT, System::nanoTime, ms -> { });
            long took = (System.nanoTime() - t0) / 1_000_000;
            assertEquals(Kind.RETRY_LATER, r.result().kind());
            assertEquals(Refusal.Cause.ADDRESS_CALL, r.result().cause());
            assertFalse(r.result().jusoKey());
            assertTrue(took < 5_000, "도구가 Http 제한 안에서 끝난다(쪽 하나 0.3초 × 세 번)");
            System.out.println("B1 느린 주소 서버: " + took + "ms에 RETRY_LATER(ADDRESS_CALL)");
        } finally {
            srv.stop(0);
        }
    }

    @Test
    void costCountsEveryResponseIncludingRetried() throws Exception {
        FakeTime t = new FakeTime();
        FakeModel m = new FakeModel().then(end()).then(error(ModelError.Category.RETRY, 529, "overloaded_error", "", null)).then(end());
        Ran r = run(m, MiniData.data(tmp), OneRun.RUN_LIMIT, t.nanos, t.sleeper);
        assertEquals(0, oneTurn().multiply(BigDecimal.valueOf(2)).compareTo(r.result().costUsd()), "실패한 요청은 돈이 없다");
    }
}
