package com.zipinfo.data.fetch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.version.VersionMaker;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 받기(3단계 설계 b판 3.1·3.2·7절): 수집기 시험의 갈래를 가짜 국토부 서버로 옮겼다.
 * 다시 부르기 기다림은 0초로, 횟수는 실제와 같게(여섯 번 기다림, 일곱 번 시도) 둔다.
 */
class MolitFetchTest {
    static final List<Integer> WAITS = List.of(0, 0, 0, 0, 0, 0);
    static final List<String> ONE_MONTH = List.of("202601");

    @TempDir
    Path tmp;
    FakeMolit srv;
    final ByteArrayOutputStream screen = new ByteArrayOutputStream();
    final List<Long> sleeps = new ArrayList<>();
    TestClock clock = TestClock.kst3am();

    @AfterEach
    void stop() {
        if (srv != null) {
            srv.close();
        }
    }

    Molit molit(String key, Duration timeout) {
        return molit(new Http(Duration.ofSeconds(5), timeout), srv.base(), key);
    }

    Molit molit(Transport t, String base, String key) {
        return new Molit(t, base, key, WAITS, sleeps::add);
    }

    Fetcher fetcher(Molit m, Path dir, int cap, int maxErrorRun, Instant deadline) throws IOException {
        CallLog calls = new CallLog(tmp.resolve("calls"), clock, "make");
        return new Fetcher(m, calls, dir, new Fetcher.Options(0, cap, maxErrorRun, deadline), sleeps::add, clock,
                new PrintStream(screen, true, StandardCharsets.UTF_8));
    }

    Fetcher fetcher(Molit m, Path dir) throws IOException {
        return fetcher(m, dir, 9_500, 3, Instant.MAX);
    }

    static List<Fetcher.Key> keys(String api, List<String> codes, List<String> months) {
        return Fetcher.keys(List.of(api), codes, months);
    }

    static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    Path done(Path dir, String api, String code, String ym) {
        return dir.resolve("raw").resolve(api).resolve(code).resolve(ym + ".done");
    }

    List<String> manifestStatuses(Path dir) throws IOException {
        List<String> out = new ArrayList<>();
        List<String> lines = List.of(read(dir.resolve("manifest.csv")).split("\r\n"));
        for (String l : lines.subList(1, lines.size())) {
            out.add(l.split(",")[5]);
        }
        return out;
    }

    /** 수집기 mock_molit의 갈래. */
    static FakeMolit.Reply first(FakeMolit.Req q) {
        return switch (q.code()) {
            case "29110" -> FakeMolit.Reply.ok(FakeMolit.okXml(0, q.page(), q.rows(), q.code()));
            case "12210" -> FakeMolit.Reply.ok(FakeMolit.okXml(2500, q.page(), q.rows(), q.code()));
            case "41590" -> FakeMolit.Reply.ok(FakeMolit.okXml(q.ym().compareTo("202606") <= 0 ? 10 : 0, q.page(), q.rows(), q.code()));
            case "99999" -> FakeMolit.Reply.ok("<html><body>서비스 점검 중</body></html>".getBytes(StandardCharsets.UTF_8));
            case "11111" -> q.n() <= 2
                    ? FakeMolit.Reply.of(429, "LIMITED_NUMBER_OF_SERVICE_REQUESTS_PER_SECOND_EXCEEDS_ERROR".getBytes(StandardCharsets.UTF_8))
                    : FakeMolit.Reply.ok(FakeMolit.okXml(3, q.page(), q.rows(), q.code()));
            case "22222" -> FakeMolit.Reply.ok(FakeMolit.commonError("22", "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR"));
            case "33333" -> FakeMolit.Reply.of(429, FakeMolit.commonError("22", "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR"));
            case "33334" -> FakeMolit.Reply.of(429, "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR".getBytes(StandardCharsets.UTF_8));
            case "44444" -> FakeMolit.Reply.of(429, "LIMITED_NUMBER_OF_SERVICE_REQUESTS_PER_SECOND_EXCEEDS_ERROR".getBytes(StandardCharsets.UTF_8));
            case "50300" -> FakeMolit.Reply.of(503, "<html>Service Unavailable</html>".getBytes(StandardCharsets.UTF_8));
            case "55555" -> q.n() <= 2 ? new FakeMolit.Reply(200, FakeMolit.okXml(5, q.page(), q.rows(), q.code()), "truncated_gzip", 0)
                    : FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code()));
            case "55556" -> q.n() <= 2 ? new FakeMolit.Reply(200, FakeMolit.okXml(5, q.page(), q.rows(), q.code()), "corrupt_gzip", 0)
                    : FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code()));
            case "66666" -> q.n() <= 2 ? new FakeMolit.Reply(200, FakeMolit.okXml(5, q.page(), q.rows(), q.code()), "short_body", 0)
                    : FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code()));
            case "77777" -> q.n() <= 1 ? new FakeMolit.Reply(200, FakeMolit.okXml(5, q.page(), q.rows(), q.code()), "stall", 10_000)
                    : FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code()));
            default -> FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code()));
        };
    }

    @Test
    void keyProblemStopsAtOnce() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit("WRONG", Duration.ofSeconds(5)), dir);
        assertEquals(Fetcher.End.AUTH, f.fetch(keys("apt_trade", List.of("11000", "12000"), ONE_MONTH)));
        assertEquals(1, srv.total.get(), "키 문제는 다시 부르지 않고 다음 묶음으로도 가지 않는다");
        assertEquals(List.of("auth"), manifestStatuses(dir));
    }

    @Test
    void plainAndEncodedKeysAreSentLikeTheCollector() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Fetcher a = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), tmp.resolve("a"));
        assertEquals(Fetcher.End.COMPLETE, a.fetch(keys("apt_trade", List.of("11000"), ONE_MONTH)));
        Fetcher b = fetcher(molit(FakeMolit.KEY_ENCODED, Duration.ofSeconds(5)), tmp.resolve("b"));
        assertEquals(Fetcher.End.COMPLETE, b.fetch(keys("apt_trade", List.of("11000"), ONE_MONTH)));
        assertTrue(srv.rawQueries.get(0).startsWith("serviceKey=GOOD+KEY%2F%2B%3D&LAWD_CD=11000&DEAL_YMD=202601&numOfRows=1000&pageNo=1"),
                srv.rawQueries.get(0).replace("GOOD", "*"));
        assertTrue(srv.rawQueries.get(1).startsWith("serviceKey=GOOD%20KEY%2F%2B%3D&"), "%가 든 키는 다시 인코딩하지 않는다");
    }

    /** 상대 a판 묶음 검토: %가 든 키는 다시 인코딩하지 않으므로, 꼴이 깨진 키가 주소 만들기 오류 글에 실려 새면 안 된다. */
    @Test
    void aKeyThatCannotGoIntoAnAddressStopsWithoutShowingIt() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        for (String bad : List.of("SECRETabc%2", "SECRET%2Babc def", "\"SECRET%2Babc\"", "SECRET%2B#x", "SECRET%zz")) {
            com.zipinfo.data.Stop s = org.junit.jupiter.api.Assertions.assertThrows(com.zipinfo.data.Stop.class,
                    () -> molit(bad, Duration.ofSeconds(5)), bad.replace("SECRET", "*"));
            assertEquals("환경 변수 MOLIT_SERVICE_KEY의 꼴을 주소에 쓸 수 없다(따옴표나 빈칸이 섞였거나 %가 깨졌을 수 있다). 키를 다시 넣는다",
                    s.getMessage());
        }
        // 디코딩 꼴 키(+ / = 빈칸)는 인코딩해서 넣고, 바른 인코딩 꼴 키는 그대로 넣는다
        for (String ok : List.of(FakeMolit.KEY, FakeMolit.KEY_ENCODED, "SECRET\"quoted\" key")) {
            Molit m = molit(ok, Duration.ofSeconds(5));
            assertTrue(m.url("apt_trade", "11000", "202601", 1, 1).getRawQuery().startsWith("serviceKey="));
        }
        assertEquals(0, srv.total.get());
    }

    @Test
    void aBadBaseAddressStopsWithoutShowingTheKey() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Molit spaced = molit(new Http(Duration.ofSeconds(5), Duration.ofSeconds(5)), "http://bad host/1613000", FakeMolit.KEY);
        com.zipinfo.data.Stop a = org.junit.jupiter.api.Assertions.assertThrows(com.zipinfo.data.Stop.class,
                () -> spaced.url("apt_trade", "11000", "202601", 1, 1));
        assertEquals("국토부 주소를 만들 수 없다(주소 꼴)", a.getMessage());
        Molit hostless = molit(new Http(Duration.ofSeconds(5), Duration.ofSeconds(5)), "http:///x", FakeMolit.KEY);
        com.zipinfo.data.Stop b = org.junit.jupiter.api.Assertions.assertThrows(com.zipinfo.data.Stop.class,
                () -> hostless.call("apt_trade", "11000", "202601", 1, 1, () -> { }));
        assertEquals("국토부 주소로 부를 수 없다(주소 꼴)", b.getMessage());
    }

    @Test
    void wrongPathIsAnErrorWithoutRetry() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Molit m = molit(new Http(Duration.ofSeconds(5), Duration.ofSeconds(5)), srv.base() + "/x", FakeMolit.KEY);
        Fetcher f = fetcher(m, dir);
        assertEquals(Fetcher.End.INCOMPLETE, f.fetch(keys("apt_trade", List.of("11000"), ONE_MONTH)));
        assertEquals(1, srv.total.get());
        assertTrue(read(dir.resolve("manifest.csv")).contains("HTTP 404"));
        assertFalse(Files.exists(done(dir, "apt_trade", "11000", "202601")));
    }

    @Test
    void zeroManyPagesAndACodeThatTurnsZero() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
        List<String> months = List.of("202605", "202606", "202607");
        assertEquals(Fetcher.End.COMPLETE, f.fetch(keys("apt_rent", List.of("29110", "12210", "41590"), months)));
        assertEquals("0\n", read(done(dir, "apt_rent", "29110", "202606")));
        assertEquals("2500\n", read(done(dir, "apt_rent", "12210", "202605")));
        assertTrue(Files.exists(dir.resolve("raw/apt_rent/12210/202605_p3.xml.gz")));
        assertFalse(Files.exists(dir.resolve("raw/apt_rent/12210/202605_p4.xml.gz")));
        assertEquals("10\n", read(done(dir, "apt_rent", "41590", "202606")));
        assertEquals("0\n", read(done(dir, "apt_rent", "41590", "202607")));
        assertEquals(3 + 3 * 3 + 3, srv.total.get());
    }

    @Test
    void maintenancePageIsRetriedThenLeftUndone() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
        assertEquals(Fetcher.End.INCOMPLETE, f.fetch(keys("apt_rent", List.of("99999"), ONE_MONTH)));
        assertEquals(7, srv.calls("99999"));
        assertTrue(read(dir.resolve("manifest.csv")).contains("XML 아님"));
        assertTrue(Files.exists(dir.resolve("errors/apt_rent/99999/202601_p1_error.xml.gz")));
        assertEquals(1, f.stats.failed.size());
    }

    @Test
    void twoThrottlesThenSuccess() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
        assertEquals(Fetcher.End.COMPLETE, f.fetch(keys("apt_rent", List.of("11111"), ONE_MONTH)));
        assertEquals(3, srv.calls("11111"));
        assertEquals("3\n", read(done(dir, "apt_rent", "11111", "202601")));
    }

    @Test
    void dailyQuotaInEveryShapeStopsWithoutRetry() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        for (String code : List.of("22222", "33333", "33334")) {
            Path dir = tmp.resolve("q" + code);
            Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
            int before = srv.calls("12210");
            assertEquals(Fetcher.End.QUOTA, f.fetch(keys("apt_rent", List.of(code, "12210"), ONE_MONTH)), code);
            assertEquals(1, srv.calls(code), code + ": 일일 한도는 다시 부르지 않는다");
            assertEquals(before, srv.calls("12210"), code + ": 다음 묶음으로 가지 않는다");
        }
    }

    @Test
    void persistentThrottleStopsBeforeTheNextBundle() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), tmp.resolve("f"));
        assertEquals(Fetcher.End.THROTTLE, f.fetch(keys("apt_rent", List.of("44444", "12210"), ONE_MONTH)));
        assertEquals(7, srv.calls("44444"));
        assertEquals(0, srv.calls("12210"));
    }

    @Test
    void brokenGzipAndCutBodiesAreRetried() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
        assertEquals(Fetcher.End.COMPLETE, f.fetch(keys("apt_rent", List.of("55555", "55556", "66666"), ONE_MONTH)));
        for (String c : List.of("55555", "55556", "66666")) {
            assertEquals(3, srv.calls(c), c);
            assertEquals("5\n", read(done(dir, "apt_rent", c, "202601")), c);
        }
        assertTrue(read(dir.resolve("manifest.csv")).contains("ok"));
    }

    @Test
    void aBodyThatStallsAfterTheHeadersIsCutByTheOuterDeadline() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(1)), dir);
        long t0 = System.nanoTime();
        assertEquals(Fetcher.End.COMPLETE, f.fetch(keys("apt_rent", List.of("77777"), ONE_MONTH)));
        double sec = (System.nanoTime() - t0) / 1e9;
        assertTrue(sec < 6, "본문 멈춤(10초)을 기다리지 않는다: " + sec);
        assertEquals(2, srv.calls("77777"));
        assertEquals("5\n", read(done(dir, "apt_rent", "77777", "202601")));
    }

    @Test
    void theDailyLogCountsRetriesAndMergesCommands() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
        f.fetch(keys("apt_rent", List.of("55555", "11111"), ONE_MONTH));
        Path day = tmp.resolve("calls").resolve("2026-12-03.log");
        long lines = read(day).lines().count();
        assertEquals(6, lines, "재시도까지 센다(3 + 3)");
        assertEquals(2, manifestStatuses(dir).size(), "manifest는 쪽마다 한 줄");
        assertEquals(6, read(dir.resolve("calls.log")).lines().count(), "판의 calls.log에도 시도마다 한 줄");
        CallLog probe = new CallLog(tmp.resolve("calls"), clock, "probe");
        probe.attempt("apt_rent", null);
        assertEquals(7, new CallLog(tmp.resolve("calls"), clock, "make").usedToday("apt_rent"), "make와 probe를 합쳐 센다");
        assertTrue(read(day).lines().allMatch(l -> l.matches("\\d\\d:\\d\\d:\\d\\d,apt_rent,(make|probe)")));
    }

    @Test
    void theDailyCapSkipsOnlyThatApi() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir, 3, 3, Instant.MAX);
        List<Fetcher.Key> ks = Fetcher.keys(List.of("apt_trade", "apt_rent"), List.of("11000", "12000", "13000", "14000"), ONE_MONTH);
        assertEquals(Fetcher.End.CAP, f.fetch(ks));
        assertEquals(6, srv.total.get(), "API마다 셋을 받고 넷째는 건너뛴다(다른 API는 계속)");
        assertEquals(2, f.missing(ks).size());
        assertEquals(2, f.stats.capped);
    }

    @Test
    void theDesignDefaults() {
        VersionMaker.Settings s = new VersionMaker.Settings();
        assertEquals(9_500, s.cap);
        assertEquals(3, s.maxErrorRun);
        assertEquals(Duration.ofHours(3), s.maxTime);
        assertEquals(300, s.sleepMillis);
        assertEquals(2, s.refetchRounds);
        assertEquals(28, s.keepDays);
        assertEquals(3, s.keepParts);
        assertEquals(3L << 30, s.minFreeBytes);
        assertEquals(List.of(2, 4, 8, 16, 30, 60), Molit.RETRY_WAITS);
    }

    @Test
    void aLongOutageStopsAfterThreeErrorBundles() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
        List<Fetcher.Key> ks = new ArrayList<>(keys("apt_rent", List.of("50300"), List.of("202601", "202602", "202603", "202604")));
        assertEquals(Fetcher.End.OUTAGE, f.fetch(ks));
        assertEquals(3 * 7, srv.calls("50300"), "세 묶음을 다시 부르기까지 한 뒤 멈춘다(넷째는 부르지 않는다)");
    }

    @Test
    void oneGoodBundleResetsTheErrorRun() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), tmp.resolve("f"));
        List<Fetcher.Key> ks = Fetcher.keys(List.of("apt_rent"), List.of("50300", "11000"), List.of("202601", "202602"));
        // 차례: 50300×2(오류), 11000×2(성공) → 연속 오류는 둘뿐
        assertEquals(Fetcher.End.INCOMPLETE, f.fetch(ks));
        assertEquals(2, f.missing(ks).size());
    }

    @Test
    void theTimeCapStopsBetweenBundles() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Instant deadline = clock.instant().plus(Duration.ofMinutes(10));
        clock.step(Duration.ofMinutes(1));
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir, 9_500, 3, deadline);
        List<Fetcher.Key> ks = keys("apt_rent", List.of("11000"), List.of("202601", "202602", "202603", "202604", "202605",
                "202606", "202607", "202608", "202609", "202610", "202611", "202612"));
        assertEquals(Fetcher.End.TIME, f.fetch(ks));
        assertFalse(f.missing(ks).isEmpty());
        assertTrue(srv.total.get() < ks.size());
    }

    @Test
    void resumeSkipsDoneBundlesAndForgetRefetches() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        List<Fetcher.Key> ks = keys("apt_rent", List.of("11000", "12000"), ONE_MONTH);
        fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir).fetch(ks);
        assertEquals(2, srv.total.get());
        Fetcher again = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir);
        assertEquals(Fetcher.End.COMPLETE, again.fetch(ks));
        assertEquals(2, srv.total.get(), ".done이 있는 묶음은 다시 부르지 않는다");
        assertEquals(2, again.stats.skipped);
        again.forget(ks.get(0));
        assertFalse(Files.exists(done(dir, "apt_rent", "11000", "202601")));
        assertFalse(Files.exists(dir.resolve("raw/apt_rent/11000/202601_p1.xml.gz")));
        assertEquals(Fetcher.End.COMPLETE, again.fetch(ks));
        assertEquals(3, srv.total.get());
    }

    @Test
    void theManifestUsesTheCollectorsLineEnds() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(5)), dir).fetch(keys("apt_rent", List.of("11000"), ONE_MONTH));
        String m = read(dir.resolve("manifest.csv"));
        assertTrue(m.startsWith(String.join(",", Fetcher.MANIFEST_FIELDS) + "\r\n"), m);
        assertTrue(m.endsWith("\r\n"));
        assertEquals(m.split("\n", -1).length - 1, m.split("\r\n", -1).length - 1);
        assertTrue(m.contains("2026-12-03T03:00:00,apt_rent,11000,202601,1,ok,000,5,5,"), m);
    }

    @Test
    void theKeyNeverLeaks() throws Exception {
        srv = new FakeMolit(MolitFetchTest::first);
        Path dir = tmp.resolve("f");
        Fetcher f = fetcher(molit(FakeMolit.KEY, Duration.ofSeconds(1)), dir);
        f.fetch(keys("apt_rent", List.of("99999", "55555", "66666", "77777", "11111", "50300"), ONE_MONTH));
        // 예외 글에 키가 든 주소가 들어와도 가린다
        Transport leaky = (uri, ua) -> {
            throw new IOException("connect failed: " + uri);
        };
        Molit m = molit(leaky, srv.base(), FakeMolit.KEY);
        Molit.Call c = m.call("apt_rent", "11000", "202601", 1000, 1, () -> { });
        assertTrue(c.result().note().contains("serviceKey=***"), c.result().note());
        Fetcher f2 = fetcher(m, tmp.resolve("g"));
        f2.fetch(keys("apt_rent", List.of("11000"), ONE_MONTH));
        List<String> texts = new ArrayList<>();
        texts.add(screen.toString(StandardCharsets.UTF_8));
        texts.add(c.result().note());
        try (Stream<Path> w = Files.walk(tmp)) {
            for (Path p : w.filter(Files::isRegularFile).collect(Collectors.toList())) {
                texts.add(p.toString());
                if (!p.toString().endsWith(".gz")) {
                    texts.add(read(p));
                }
            }
        }
        for (String t : texts) {
            assertFalse(t.contains("GOOD"), "키가 남았다");
            assertFalse(t.contains("KEY%2F"), "인코딩한 키가 남았다");
        }
        assertEquals("serviceKey=***&x=1", Http.mask("serviceKey=abc&x=1"));
        assertEquals("confmKey=***", Http.mask("confmKey=abc"));
    }
}
