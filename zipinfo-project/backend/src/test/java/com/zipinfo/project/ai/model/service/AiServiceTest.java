package com.zipinfo.project.ai.model.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.project.ai.model.dto.AiStockRow;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 시험 D1-1~11(7-1d 설계 b판 10절). 스프링 없이 몸통을 부른다. 매퍼는 가짜, 일꾼은 가짜 HTTP 서버, WorkerClient는 진짜다. */
class AiServiceTest {
    static final ObjectMapper M = new ObjectMapper();
    static final String TOKEN = "worker-token-for-test";
    static final String JOB = FakeWorker.JOB;

    /** 움직일 수 있는 시계(UTC). */
    static final class MovingClock extends Clock {
        volatile Instant now;

        MovingClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    FakeWorker worker;
    MovingClock clock;
    DayCounts counts;
    List<String> log;
    AtomicInteger reads;
    Map<Integer, AiStockRow> rows;

    @BeforeEach
    void setUp() throws Exception {
        worker = new FakeWorker();
        clock = new MovingClock(Instant.parse("2026-12-13T03:00:00Z"));
        counts = new DayCounts(clock, 10);
        log = Collections.synchronizedList(new ArrayList<>());
        reads = new AtomicInteger();
        rows = new java.util.HashMap<>();
        rows.put(1, row("N"));
        rows.put(2, row("Y"));
    }

    @AfterEach
    void tearDown() {
        worker.close();
    }

    static AiStockRow row(String sellYn) {
        AiStockRow r = new AiStockRow();
        r.setStockName("가나다 아파트");
        r.setStockAddress("12345^^^가나시 다라구 마바로 12^^^101동 1001호");
        r.setStockForm("1");
        r.setStockType("0");
        r.setStockSellPrice("350000000");
        r.setStockFeeMonth(null);
        r.setExclusiveArea("84");
        r.setCurrentFloor("7");
        r.setUseApprovalDate("2001-05-30");
        r.setSellYn(sellYn);
        return r;
    }

    AiService svc(boolean enabled, String token, String url, Duration timeout) {
        AiService.StockReader reader = n -> {
            reads.incrementAndGet();
            return rows.get(n);
        };
        return new AiService(enabled, token, reader, new WorkerClient(url, token, Duration.ofSeconds(2), timeout), counts, log::add);
    }

    AiService svc() {
        return svc(true, TOKEN, worker.url(), Duration.ofSeconds(3));
    }

    static String ask(int stockNo) {
        return "{\"stockNo\":" + stockNo + ",\"type\":\"T1\",\"months\":null}";
    }

    static String kind(AiReply r) {
        return (String) r.body().get("kind");
    }

    // ---- D1-1 ----

    @Test
    void d1NoLoginIsUnauthorizedBeforeAnything() {
        AiService s = svc();
        for (String body : new String[] {ask(1), "{틀린", null}) {
            AiReply r = s.submit(null, body);
            assertEquals(401, r.status());
            assertEquals("unauthorized", r.body().get("status"));
        }
        assertEquals(401, s.poll(null, JOB).status());
        assertEquals(401, s.poll(null, "../health").status());
        for (int no : new int[] {0, -1, Integer.MIN_VALUE}) {
            assertEquals(401, s.submit(no, ask(1)).status(), "회원 번호 " + no);
            assertEquals(401, s.poll(no, JOB).status(), "회원 번호 " + no);
        }
        assertEquals(0, reads.get(), "매물을 읽지 않는다");
        assertEquals(0, worker.seen.size(), "일꾼을 부르지 않는다");
        assertEquals(0, counts.today(7));
        System.out.println("D1-1 로그인 없음: 두 길 모두 401(회원 번호 0 이하도), 매물 읽기·일꾼·세기 0");
    }

    // ---- D1-2 ----

    @Test
    void d2DisabledAndBlankToken() {
        for (AiService s : List.of(svc(false, TOKEN, worker.url(), Duration.ofSeconds(3)), svc(true, "", worker.url(), Duration.ofSeconds(3)),
                svc(true, "  ", worker.url(), Duration.ofSeconds(3)), svc(true, null, worker.url(), Duration.ofSeconds(3)),
                svc(true, "ab\ncd", worker.url(), Duration.ofSeconds(3)), svc(true, "토큰", worker.url(), Duration.ofSeconds(3)))) {
            for (int i = 0; i < 3; i++) {
                AiReply a = s.submit(7, ask(1));
                AiReply b = s.poll(7, JOB);
                assertEquals(200, a.status());
                assertEquals("DISABLED", kind(a));
                assertEquals("DISABLED", kind(b));
                assertEquals(AiMessages.of("DISABLED"), a.body().get("message"));
            }
            assertEquals("DISABLED", kind(s.submit(7, "{틀린")), "꺼짐은 몸 꼴보다 먼저다");
            assertEquals("DISABLED", kind(s.poll(7, "x")), "꺼짐은 일 ID 꼴보다 먼저다");
        }
        assertEquals(0, reads.get());
        assertEquals(0, worker.seen.size());
        assertEquals(0, counts.today(7));
        assertEquals(0, log.size(), "몸통은 설정 꼴을 적지 않는다(켤 때 AiSettings가 적는다)");
        // 설정 글 풀기: 꼴이 틀려도 예외 없이 끄거나 기본값으로 두고 알린다
        String url = worker.url();
        String[] ons = {"true", " TRUE ", "on", "Yes", "1"};
        String[] offs = {"false", "OFF", "no", "0", "", "  ", null};
        String[] badTokens = {"", "  ", null, "ab\ncd", "토큰", "ab\u0001cd"};
        String[] badUrls = {"", "127.0.0.1:8701", "ftp://127.0.0.1/", "http://", "::"};
        String[] badPer = {"0", "-1", "1001", "1O", "10.5", "99999999999"};
        for (String on : ons) {
            AiSettings a = AiSettings.read(on, url, TOKEN, "10");
            assertTrue(a.enabled(), on);
            assertEquals(List.of(), a.warnings(), on);
        }
        for (String off : offs) {
            AiSettings a = AiSettings.read(off, url, "", "10");
            assertFalse(a.enabled(), String.valueOf(off));
            assertEquals(List.of(), a.warnings(), "끈 동안은 토큰·주소를 알리지 않는다: " + off);
        }
        AiSettings typo = AiSettings.read("ture", url, TOKEN, "10");
        assertFalse(typo.enabled());
        assertEquals(1, typo.warnings().size());
        assertTrue(typo.warnings().get(0).contains("ai.enabled"));
        for (String bad : badTokens) {
            AiSettings a = AiSettings.read("true", url, bad, "10");
            assertTrue(a.enabled());
            assertEquals(1, a.warnings().size(), String.valueOf(bad));
            assertTrue(a.warnings().get(0).contains("AI_WORKER_TOKEN"));
            assertFalse(WorkerClient.tokenUsable(bad));
        }
        assertTrue(WorkerClient.tokenUsable(TOKEN));
        assertTrue(WorkerClient.tokenUsable("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"));
        for (String badUrl : badUrls) {
            AiSettings a = AiSettings.read("true", badUrl, TOKEN, "10");
            assertEquals(1, a.warnings().size(), badUrl);
            assertTrue(a.warnings().get(0).contains("ai.worker.url"), badUrl);
        }
        assertEquals("http://127.0.0.1:8701", AiSettings.read("true", " http://127.0.0.1:8701 ", TOKEN, "10").url());
        Map<String, Integer> per = new java.util.LinkedHashMap<>();
        per.put("10", 10);
        per.put(" 5 ", 5);
        per.put("1", 1);
        per.put("1000", 1000);
        per.put("", 10);
        per.put(null, 10);
        for (Map.Entry<String, Integer> e : per.entrySet()) {
            AiSettings a = AiSettings.read("true", url, TOKEN, e.getKey());
            assertEquals(e.getValue(), a.perMember(), String.valueOf(e.getKey()));
            assertEquals(List.of(), a.warnings(), String.valueOf(e.getKey()));
        }
        for (String bad : badPer) {
            AiSettings a = AiSettings.read("true", url, TOKEN, bad);
            assertEquals(AiSettings.DEFAULT_PER_MEMBER, a.perMember(), bad);
            assertEquals(1, a.warnings().size(), bad);
            assertTrue(a.warnings().get(0).contains("ai.daily-per-member"), bad);
        }
        AiSettings typo2 = AiSettings.read("ture-비밀1", "비밀주소", "비밀토큰\n", "비밀열");
        AiSettings all = AiSettings.read("true", "비밀주소", "비밀토큰\n", "비밀열");
        assertEquals(2, typo2.warnings().size(), "끔: 켬 값과 하루 수만 알린다");
        assertEquals(3, all.warnings().size(), "켬: 하루 수·주소·토큰을 알린다");
        for (AiSettings x : List.of(typo2, all)) {
            for (String w : x.warnings()) {
                assertFalse(w.contains("비밀"), "알림에 설정 값을 넣지 않는다");
            }
            assertFalse(x.toString().contains("비밀"));
        }
        System.out.println("D1-2 꺼짐·토큰: 두 길 모두 DISABLED(토큰 빔·줄바꿈·머리 값 아님 포함), 매물 읽기·일꾼·세기 0, 설정 글 풀기 켬 " + ons.length
                + "·끔 " + offs.length + "·틀린 켬 1·토큰 " + badTokens.length + "·주소 " + badUrls.length + "·하루 수 " + per.size() + "+" + badPer.length
                + "가지가 기대대로, 알림에 값 없음");
    }

    // ---- D1-3 ----

    @Test
    void d3BadBodies() {
        AiService s = svc();
        List<String> bad = List.of("", "   ", "{틀린", "[]", "1", "\"x\"", "{}", "{\"stockNo\":1,\"type\":\"T1\",\"extra\":1}",
                "{\"type\":\"T1\"}", "{\"stockNo\":0,\"type\":\"T1\"}", "{\"stockNo\":-3,\"type\":\"T1\"}", "{\"stockNo\":\"1\",\"type\":\"T1\"}",
                "{\"stockNo\":1.5,\"type\":\"T1\"}", "{\"stockNo\":9999999999,\"type\":\"T1\"}", "{\"stockNo\":1}", "{\"stockNo\":1,\"type\":\"T6\"}",
                "{\"stockNo\":1,\"type\":5}", "{\"stockNo\":1,\"type\":\"t1\"}", "{\"stockNo\":1,\"type\":\"T1\",\"months\":\"3\"}",
                "{\"stockNo\":1,\"type\":\"T1\",\"months\":2.5}", "{\"stockNo\":1,\"type\":\"T1\",\"type\":\"T2\"}", ask(1) + " {}");
        for (String b : bad) {
            AiReply r = s.submit(7, b);
            assertEquals(400, r.status(), b);
            assertEquals("bad_request", r.body().get("status"));
        }
        assertEquals(0, reads.get());
        assertEquals(0, worker.seen.size());
        assertEquals(0, counts.today(7));
        // 받는 꼴: months가 없어도, 정수여도 된다
        assertEquals(200, s.submit(7, "{\"stockNo\":1,\"type\":\"T3\",\"months\":3}").status());
        assertEquals(200, s.submit(8, "{\"stockNo\":1,\"type\":\"T2\"}").status());
        System.out.println("D1-3 몸 꼴: 틀린 몸 " + bad.size() + "가지 모두 400, 매물 읽기·일꾼·세기 0");
    }

    // ---- D1-4 ----

    @Test
    void d4MissingSoldAndReaderException() {
        AiService s = svc();
        assertEquals(404, s.submit(7, ask(99)).status());
        AiReply sold = s.submit(7, ask(2));
        assertEquals("SOLD", kind(sold));
        AiService broken = new AiService(true, TOKEN, n -> {
            throw new IllegalStateException("ORA-01722 가나다 아파트 비밀");
        }, new WorkerClient(worker.url(), TOKEN, Duration.ofSeconds(2), Duration.ofSeconds(3)), counts, log::add);
        AiReply r = broken.submit(7, ask(1));
        assertEquals("RETRY_LATER", kind(r));
        assertTrue(log.stream().anyMatch(l -> l.contains("java.lang.IllegalStateException")));
        assertFalse(log.stream().anyMatch(l -> l.contains("ORA-01722") || l.contains("가나다") || l.contains("비밀")), "예외 글은 로그에 남기지 않는다");
        assertEquals(0, worker.seen.size());
        assertEquals(0, counts.today(7));
        System.out.println("D1-4 매물: 없음 404, 판 매물 SOLD, 매퍼 예외 RETRY_LATER(로그에 클래스 이름만), 세기·일꾼 0");
    }

    // ---- D1-5 ----

    record Row(String name, FakeWorker.Reply reply, boolean kept, int status, String kindOrJob) {
    }

    @Test
    void d5EveryReplyDecidesTheSlot() throws Exception {
        String job = JOB;
        List<Row> table = List.of(
                new Row("202 new true", FakeWorker.Reply.json(202, "{\"job\":\"" + job + "\",\"status\":\"queued\",\"new\":true}"), true, 200, "job"),
                new Row("202 new false", FakeWorker.Reply.json(202, "{\"job\":\"" + job + "\",\"status\":\"running\",\"new\":false}"), false, 200, "job"),
                new Row("200 done", FakeWorker.Reply.json(200, "{\"job\":\"" + job + "\",\"status\":\"done\",\"answer\":\"답\",\"costUsd\":0}"), false, 200, "job"),
                new Row("200 refused", FakeWorker.Reply.json(200, "{\"status\":\"refused\",\"kind\":\"OUT_OF_SCOPE\",\"cause\":null}"), false, 200, "OUT_OF_SCOPE"),
                new Row("200 refused 주소", FakeWorker.Reply.json(200, "{\"status\":\"refused\",\"kind\":\"RETRY_LATER\",\"cause\":\"ADDRESS_CALL\"}"), false, 200,
                        "RETRY_LATER"),
                new Row("400", FakeWorker.Reply.json(400, "{\"status\":\"bad_request\"}"), false, 400, null),
                new Row("503", FakeWorker.Reply.json(503, "{\"status\":\"busy\"}"), false, 200, "BUSY"),
                new Row("401", FakeWorker.Reply.json(401, "{\"status\":\"unauthorized\"}"), false, 200, "RETRY_LATER"),
                new Row("404", FakeWorker.Reply.json(404, "{\"status\":\"unknown\"}"), false, 200, "RETRY_LATER"),
                new Row("405", FakeWorker.Reply.json(405, "{\"status\":\"method_not_allowed\"}"), false, 200, "RETRY_LATER"),
                new Row("413", FakeWorker.Reply.json(413, "{\"status\":\"too_large\"}"), false, 200, "RETRY_LATER"),
                new Row("500", FakeWorker.Reply.json(500, "{\"status\":\"bad_request\",\"reason\":\"x\"}"), false, 200, "RETRY_LATER"),
                new Row("202 new 없음", FakeWorker.Reply.json(202, "{\"job\":\"" + job + "\",\"status\":\"queued\"}"), true, 200, "RETRY_LATER"),
                new Row("202 job 꼴 틀림", FakeWorker.Reply.json(202, "{\"job\":\"x\",\"status\":\"queued\",\"new\":true}"), true, 200, "RETRY_LATER"),
                new Row("200 모르는 status", FakeWorker.Reply.json(200, "{\"job\":\"" + job + "\",\"status\":\"weird\"}"), true, 200, "RETRY_LATER"),
                new Row("200 JSON 아님", FakeWorker.Reply.json(200, "<html>"), true, 200, "RETRY_LATER"),
                new Row("204 몸 없음", FakeWorker.Reply.json(204, null), true, 200, "RETRY_LATER"),
                new Row("응답 없음(시간 초과)", new FakeWorker.Reply(202, "{}", 3000, false), true, 200, "RETRY_LATER"),
                new Row("보낸 뒤 끊김", new FakeWorker.Reply(0, null, 0, true), true, 200, "RETRY_LATER"));
        int member = 100;
        for (Row t : table) {
            member++;
            worker.reply = s -> t.reply();
            // 늦게 답하는 줄(응답 없음)만 요청 제한을 600ms로 짧게 두고, 나머지 줄은 다른 시험처럼 3초를 준다.
            // b판은 모든 줄이 600ms라, PC(윈도)에서 답이 늦게 온 줄이 "응답 없음"으로 가 칸이 틀렸다(7-1d b판 PC 화면).
            Duration limit = t.reply().delayMs() > 0 ? Duration.ofMillis(600) : Duration.ofSeconds(3);
            AiService s = svc(true, TOKEN, worker.url(), limit);
            AiReply r = s.submit(member, ask(1));
            assertEquals(t.kept() ? 1 : 0, counts.today(member), t.name() + ": 칸");
            assertEquals(t.status(), r.status(), t.name() + ": 상태");
            if ("job".equals(t.kindOrJob())) {
                assertEquals(job, r.body().get("job"), t.name());
            } else if (t.kindOrJob() != null) {
                assertEquals(t.kindOrJob(), kind(r), t.name());
                assertEquals(AiMessages.of(t.kindOrJob()), r.body().get("message"));
            }
            assertFalse(r.body().containsKey("costUsd"));
        }
        // 연결 거절: 닫힌 포트
        int closed = FakeWorker.closedPort();
        AiService s = svc(true, TOKEN, "http://127.0.0.1:" + closed, Duration.ofSeconds(2));
        AiReply r = s.submit(500, ask(1));
        assertEquals("RETRY_LATER", kind(r));
        assertEquals(0, counts.today(500), "연결 거절은 돌려놓는다");
        // 만든 예외: 연결 시간 초과(원인 ConnectException)는 가지 않음, 그냥 시간 초과는 응답 없음
        HttpConnectTimeoutException cto = new HttpConnectTimeoutException("HTTP connect timed out");
        cto.initCause(new ConnectException("HTTP connect timed out"));
        assertInstanceOf(WorkerClient.NotSent.class, WorkerClient.classify(cto));
        assertInstanceOf(WorkerClient.NoResponse.class, WorkerClient.classify(new java.net.http.HttpTimeoutException("request timed out")));
        assertInstanceOf(WorkerClient.NoResponse.class, WorkerClient.classify(new java.io.IOException("x", new java.io.EOFException())));
        assertInstanceOf(WorkerClient.NotSent.class, WorkerClient.classify(new java.io.IOException("x", new ConnectException("refused"))));
        // 고리가 도는 원인 사슬도 멈춘다
        java.io.IOException ca = new java.io.IOException("a");
        java.io.IOException cb = new java.io.IOException("b", ca);
        ca.initCause(cb);
        assertInstanceOf(WorkerClient.NoResponse.class, WorkerClient.classify(ca));
        // 머리 값으로 쓸 수 없는 토큰을 받은 WorkerClient: 요청을 짓다 실패하니 가지 않음(일꾼에 아무것도 가지 않는다)
        int seenBefore = worker.seen.size();
        WorkerClient badToken = new WorkerClient(worker.url(), "ab\ncd", Duration.ofSeconds(1), Duration.ofSeconds(1));
        WorkerClient.Result pr = badToken.post(Map.of("x", 1));
        assertInstanceOf(WorkerClient.NotSent.class, pr);
        assertEquals("java.lang.IllegalArgumentException", ((WorkerClient.NotSent) pr).error());
        assertInstanceOf(WorkerClient.NotSent.class, badToken.get(JOB));
        assertEquals(seenBefore, worker.seen.size());
        // 일꾼이 준 갈래·까닭은 꼴이 맞을 때만 로그에 적는다
        log.clear();
        worker.reply = q -> FakeWorker.Reply.json(200, "{\"status\":\"refused\",\"kind\":\"OUT_OF_SCOPE\",\"cause\":\"가나다 아파트 101동\"}");
        AiReply odd = svc(true, TOKEN, worker.url(), Duration.ofSeconds(2)).submit(700, ask(1));
        assertEquals("OUT_OF_SCOPE", kind(odd));
        assertEquals(0, counts.today(700));
        assertTrue(log.stream().anyMatch(l -> l.contains("200 refused OUT_OF_SCOPE(?)")), String.valueOf(log));
        assertFalse(log.stream().anyMatch(l -> l.contains("가나다")));
        assertEquals("?", AiService.code("x y"));
        assertEquals("?", AiService.code(null));
        assertEquals("ADDRESS_CALL", AiService.code("ADDRESS_CALL"));
        // 주소 꼴이 틀린 일꾼: 가지 않음
        for (String url : new String[] {"", "127.0.0.1:8701", "ftp://127.0.0.1/", "http://", "::"}) {
            AiService bad = svc(true, TOKEN, url, Duration.ofSeconds(1));
            assertEquals("RETRY_LATER", kind(bad.submit(600, ask(1))), url);
            assertEquals(0, counts.today(600), url);
        }
        System.out.println("D1-5 응답 가르기: " + table.size() + "줄과 연결 거절·주소 꼴 틀림 모두 칸이 기대대로, 연결 시간 초과(만든 예외)는 가지 않음, "
                + "도는 사슬 멈춤, 머리 값 아닌 토큰은 가지 않음, 이상한 까닭은 로그에 ?");
    }

    // ---- D1-6 ----

    @Test
    void d6LimitStopsBeforeWorker() {
        AiService s = svc();
        for (int i = 0; i < 10; i++) {
            AiReply r = s.submit(7, ask(1));
            assertEquals(JOB, r.body().get("job"), "번째 " + i);
        }
        assertEquals(10, counts.today(7));
        AiReply eleventh = s.submit(7, ask(1));
        assertEquals("LIMIT", kind(eleventh));
        assertEquals(AiMessages.MEMBER_LIMIT, eleventh.body().get("message"));
        assertEquals(10, worker.posts(), "열한째는 일꾼을 부르지 않는다");
        assertEquals(JOB, s.submit(8, ask(1)).body().get("job"), "다른 회원은 따로 센다");
        System.out.println("D1-6 상한: new true 열 번 뒤 열한째는 LIMIT이고 일꾼을 부르지 않음, 회원마다 따로 셈");
    }

    // ---- D1-7 ----

    @Test
    void d7SameMemberAtOnceNeverExceedsLimit() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        worker.reply = s -> new FakeWorker.Reply(202, "{\"job\":\"" + JOB + "\",\"status\":\"queued\",\"new\":true}", 150, false);
        AiService s = svc();
        ExecutorService pool = Executors.newFixedThreadPool(20);
        List<Future<AiReply>> fs = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            fs.add(pool.submit(() -> {
                go.await();
                return s.submit(7, ask(1));
            }));
        }
        go.countDown();
        int accepted = 0;
        int limited = 0;
        for (Future<AiReply> f : fs) {
            AiReply r = f.get();
            if (JOB.equals(r.body().get("job"))) {
                accepted++;
            } else if ("LIMIT".equals(kind(r))) {
                limited++;
            }
        }
        pool.shutdownNow();
        assertEquals(10, accepted);
        assertEquals(10, limited);
        assertEquals(10, worker.posts());
        assertEquals(10, counts.today(7));
        System.out.println("D1-7 동시 스무 번: 받음 10, LIMIT 10, 일꾼 부름 10");
    }

    // ---- D1-8 ----

    @Test
    void d8NewKoreanDayStartsAtZero() {
        clock.now = Instant.parse("2026-12-13T14:59:59Z"); // 한국 23:59:59
        DayCounts.Slot old = counts.reserve(7).orElseThrow();
        assertEquals(1, counts.today(7));
        clock.now = Instant.parse("2026-12-13T15:00:00Z"); // 한국 12/14 0시
        assertEquals(0, counts.today(7));
        DayCounts.Slot fresh = counts.reserve(7).orElseThrow();
        assertEquals(1, counts.today(7));
        counts.release(old);
        assertEquals(1, counts.today(7), "어제 잡은 칸의 돌려놓기는 오늘 수를 건드리지 않는다");
        counts.release(fresh);
        assertEquals(0, counts.today(7));
        counts.release(fresh);
        assertEquals(0, counts.today(7), "0 밑으로 내려가지 않는다");
        System.out.println("D1-8 날짜: 한국 0시에 0부터, 어제 칸의 돌려놓기는 오늘 수를 건드리지 않음");
    }

    // ---- D1-9 ----

    @Test
    void d9WhatGoesToWorker() throws Exception {
        rows.get(1).setStockFeeMonth(null);
        AiService s = svc();
        s.submit(7, "{\"stockNo\":1,\"type\":\"T3\",\"months\":6}");
        assertEquals(1, worker.seen.size());
        FakeWorker.Seen seen = worker.seen.get(0);
        assertEquals("POST", seen.method());
        assertEquals("/v1/jobs", seen.path());
        assertEquals(TOKEN, seen.token());
        JsonNode b = M.readTree(seen.body());
        assertEquals(Set.of("listing", "type", "months"), names(b));
        assertEquals("T3", b.get("type").textValue());
        assertEquals(6, b.get("months").intValue());
        JsonNode l = b.get("listing");
        Map<String, String> want = rows.get(1).nine();
        assertEquals(want.keySet(), names(l));
        List<String> order = new ArrayList<>();
        l.fieldNames().forEachRemaining(order::add);
        assertEquals(new ArrayList<>(want.keySet()), order, "칸 차례도 같다");
        for (Map.Entry<String, String> e : want.entrySet()) {
            if (e.getValue() == null) {
                assertTrue(l.get(e.getKey()).isNull(), e.getKey());
            } else {
                assertEquals(e.getValue(), l.get(e.getKey()).textValue(), e.getKey());
            }
        }
        assertEquals("AiStockRow[가림]", rows.get(1).toString());
        System.out.println("D1-9 일꾼에 간 몸: 칸 셋, 아홉 칸이 매퍼 행 그대로(NULL은 null, 차례 같음), 토큰 머리");
    }

    static Set<String> names(JsonNode n) {
        Set<String> s = new HashSet<>();
        for (Iterator<String> it = n.fieldNames(); it.hasNext();) {
            s.add(it.next());
        }
        return s;
    }

    // ---- D1-10 ----

    @Test
    void d10PollCarriesOnlyAnswerAndBasis() throws Exception {
        AiService s = svc();
        worker.reply = q -> FakeWorker.Reply.json(200, "{\"job\":\"" + JOB + "\",\"status\":\"done\",\"kind\":null,\"cause\":null,\"answer\":\"이 매물은 …\","
                + "\"version\":{\"id\":\"v20261212-030000\",\"windowEnd\":\"202611\",\"madeOn\":\"2026-12-12\"},\"turns\":4,\"costUsd\":0.0031}");
        AiReply done = s.poll(7, JOB);
        assertEquals(200, done.status());
        assertEquals(Set.of("status", "answer", "basis"), done.body().keySet());
        assertEquals("이 매물은 …", done.body().get("answer"));
        assertEquals(Map.of("windowEnd", "202611", "madeOn", "2026-12-12"), done.body().get("basis"));
        assertEquals("/v1/jobs/" + JOB, worker.seen.get(0).path());
        assertEquals("GET", worker.seen.get(0).method());
        assertEquals(TOKEN, worker.seen.get(0).token());
        worker.reply = q -> FakeWorker.Reply.json(200, "{\"job\":\"" + JOB + "\",\"status\":\"running\"}");
        assertEquals(Map.of("status", "running"), s.poll(7, JOB).body());
        worker.reply = q -> FakeWorker.Reply.json(200, "{\"job\":\"" + JOB + "\",\"status\":\"failed\",\"kind\":\"NO_ANSWER\",\"cause\":null,\"turns\":20}");
        AiReply failed = s.poll(7, JOB);
        assertEquals(Set.of("status", "kind", "message"), failed.body().keySet());
        assertEquals(AiMessages.of("NO_ANSWER"), failed.body().get("message"));
        worker.reply = q -> FakeWorker.Reply.json(200, "{\"job\":\"" + JOB + "\",\"status\":\"refused\",\"kind\":\"PAUSED\"}");
        assertEquals("PAUSED", kind(s.poll(7, JOB)));
        worker.reply = q -> FakeWorker.Reply.json(404, "{\"status\":\"unknown\"}");
        assertEquals("RETRY_LATER", kind(s.poll(7, JOB)));
        int before = worker.seen.size();
        for (String bad : new String[] {"x", "../health", JOB.toUpperCase(), JOB + "0", "", null}) {
            assertEquals(400, s.poll(7, bad).status(), String.valueOf(bad));
        }
        assertEquals(before, worker.seen.size(), "꼴이 틀린 일 ID로는 일꾼을 부르지 않는다");
        AiService down = svc(true, TOKEN, "http://127.0.0.1:" + FakeWorker.closedPort(), Duration.ofSeconds(2));
        assertEquals("RETRY_LATER", kind(down.poll(7, JOB)));
        assertEquals(0, counts.today(7), "묻기는 세지 않는다");
        System.out.println("D1-10 묻기: done은 답·기준만(돈·턴·판 ID 없음), 실패는 갈래와 말, 404·연결 거절은 RETRY_LATER, 틀린 일 ID는 400(일꾼 0)");
    }

    // ---- D1-11 ----

    @Test
    void d11EveryKindHasMessage() {
        List<String> kinds = List.of("OUT_OF_SCOPE", "INPUT_SHAPE", "ADDRESS_UNRESOLVED", "NO_VERSION", "LIMIT", "BUSY", "RETRY_LATER", "PAUSED", "NO_ANSWER",
                "DISABLED", "SOLD");
        for (String k : kinds) {
            assertTrue(AiMessages.BY_KIND.containsKey(k), k);
            assertFalse(AiMessages.of(k).isBlank());
        }
        assertEquals(kinds.size(), AiMessages.BY_KIND.size(), "말이 있는 갈래는 이 열하나뿐이다");
        assertEquals(AiMessages.RETRY, AiMessages.of("NEW_KIND"));
        assertEquals(AiMessages.RETRY, AiMessages.of(null));
        assertNull(AiReply.refused("X").body().get("cause"));
        assertEquals("AiReply[200, refused, X]", AiReply.refused("X").toString());
        System.out.println("D1-11 화면 말: 갈래 열하나 모두 말이 있고, 모르는 갈래는 잠시 뒤 다시");
    }
}
