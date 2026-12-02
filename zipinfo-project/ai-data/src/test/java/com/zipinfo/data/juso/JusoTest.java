package com.zipinfo.data.juso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.data.clean.FrozenJibun;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.fetch.TestClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 도로명주소 부르기(3단계 설계 b판 4.2·4.3·7절): 가짜 서버로 파이썬 Juso·RoadJuso의 live 갈래를 본다. */
class JusoTest {
    @TempDir
    Path tmp;
    FakeJuso srv;
    final AtomicInteger attempts = new AtomicInteger();
    final TestClock clock = TestClock.kst3am();

    @AfterEach
    void stop() {
        if (srv != null) {
            srv.close();
        }
    }

    JusoClient client(String key, Duration timeout) {
        return new JusoClient(new Http(Duration.ofSeconds(5), timeout), srv.url(), key, List.of(0, 0), ms -> { },
                attempts::incrementAndGet);
    }

    JusoClient client() {
        return client(FakeJuso.KEY, Duration.ofSeconds(5));
    }

    JusoPager pager() {
        return new JusoPager(clock, ms -> { }, 0);
    }

    @Test
    void pagesAreJoinedIntoFrozenRows() throws Exception {
        srv = new FakeJuso(FakeJuso.pages(150));
        List<List<String>> rows = pager().fetch(client(), "가상시 가상동 1", JusoClient.ROAD);
        assertEquals(150, rows.size());
        assertEquals(List.of("가상시 가상동 1", "1", "1", "2026-12-03T03:00:00+09:00", "150"), rows.get(0).subList(0, 5));
        assertEquals(List.of("가상시 가상동 1", "2", "101"), rows.get(100).subList(0, 3));
        assertEquals(AddressBook.HEADER.size(), rows.get(0).size());
        assertEquals(2, srv.calls("가상시 가상동 1"));
        assertEquals(2, attempts.get(), "시도마다 하루 기록 고리를 부른다");
    }

    /** 도로명주소 키는 늘 인코딩해서 넣는다. 주소 꼴이 깨지면 키 없이 멈춘다(상대 a판 묶음 검토). */
    @Test
    void oddKeysAreEncodedAndBadAddressesStopWithoutTheKey() throws Exception {
        srv = new FakeJuso(FakeJuso.pages(1));
        String m = assertThrows(JusoException.class,
                () -> pager().fetch(client("SECRET%2 \"x", Duration.ofSeconds(5)), "가상시 가상동 1", JusoClient.ROAD)).getMessage();
        assertEquals("도로명주소 오류 E0001: 승인되지 않은 KEY 입니다.", m);
        JusoClient spaced = new JusoClient(new Http(Duration.ofSeconds(5), Duration.ofSeconds(5)), "http://bad host/x", "SECRET",
                List.of(0, 0), ms -> { }, () -> { });
        assertEquals("도로명주소 주소를 만들 수 없다(주소 꼴)",
                assertThrows(JusoException.class, () -> spaced.call("가", 1, JusoClient.ROAD)).getMessage());
        JusoClient hostless = new JusoClient(new Http(Duration.ofSeconds(5), Duration.ofSeconds(5)), "http:///x", "SECRET",
                List.of(0, 0), ms -> { }, () -> { });
        assertEquals("도로명주소 주소로 부를 수 없다(주소 꼴)",
                assertThrows(JusoException.class, () -> hostless.call("가", 1, JusoClient.ROAD)).getMessage());
    }

    @Test
    void zeroResultsBecomeOneEmptyRow() throws Exception {
        srv = new FakeJuso(q -> FakeJuso.Reply.json(FakeJuso.ok("0", List.of())));
        List<List<String>> rows = pager().fetch(client(), "없는 곳", JusoClient.JIBUN);
        assertEquals(1, rows.size());
        assertEquals(List.of("없는 곳", "1", "", "2026-12-03T03:00:00+09:00", "0", "", "", "", "", "", "", ""), rows.get(0));
    }

    @Test
    void failuresStopBeforeFreezingAndNameFieldsOnly() throws Exception {
        srv = new FakeJuso(q -> switch (q.keyword()) {
            case "오류" -> FakeJuso.Reply.json(FakeJuso.error("E0005", "검색어가 입력되지 않았습니다."));
            case "꼴" -> {
                Map<String, Object> it = FakeJuso.item(1);
                it.put("admCd", "11000");
                it.put("bdMgtSn", null);
                yield FakeJuso.Reply.json(FakeJuso.ok("1", List.of(it)));
            }
            case "쪽마다" -> FakeJuso.pages(q.page() == 1 ? 150 : 151).reply(q);
            case "모자람" -> FakeJuso.Reply.json(FakeJuso.ok("150", q.page() == 1 ? List.of(FakeJuso.item(1)) : List.of()));
            case "서버" -> new FakeJuso.Reply(500, "oops".getBytes(StandardCharsets.UTF_8), 0);
            case "키" -> FakeJuso.Reply.json(FakeJuso.error("E0001", "confmKey=" + FakeJuso.KEY + " 승인되지 않은 KEY"));
            default -> FakeJuso.pages(1).reply(q);
        });
        assertEquals("도로명주소 오류 E0005: 검색어가 입력되지 않았습니다.",
                assertThrows(JusoException.class, () -> pager().fetch(client(), "오류", JusoClient.ROAD)).getMessage());
        String m = assertThrows(JusoException.class, () -> pager().fetch(client(), "꼴", JusoClient.ROAD)).getMessage();
        assertEquals("도로명주소 결과 칸의 꼴이 다르다(1쪽 1번째 결과): admCd, bdMgtSn", m);
        assertEquals("도로명주소 쪽마다 결과 수가 다르다",
                assertThrows(JusoException.class, () -> pager().fetch(client(), "쪽마다", JusoClient.ROAD)).getMessage());
        assertEquals("도로명주소 결과 수와 받은 결과 개수가 다르다",
                assertThrows(JusoException.class, () -> pager().fetch(client(), "모자람", JusoClient.ROAD)).getMessage());
        assertEquals("도로명주소 HTTP 500",
                assertThrows(JusoException.class, () -> pager().fetch(client(), "서버", JusoClient.ROAD)).getMessage());
        assertEquals(1, srv.calls("서버"), "HTTP 오류는 다시 부르지 않는다(파이썬 HTTPError)");
        String k = assertThrows(JusoException.class, () -> pager().fetch(client(), "키", JusoClient.ROAD)).getMessage();
        assertTrue(k.contains("confmKey=***") && !k.contains(FakeJuso.KEY), k);
        assertEquals("도로명주소 오류 E0001: 승인되지 않은 KEY 입니다.",
                assertThrows(JusoException.class, () -> pager().fetch(client("WRONG", Duration.ofSeconds(5)), "x",
                        JusoClient.ROAD)).getMessage());
        assertEquals("부르기 모드에는 환경 변수 JUSO_KEY가 있어야 한다",
                assertThrows(JusoException.class, () -> client(" ", Duration.ofSeconds(5))).getMessage());
    }

    @Test
    void theResponseIsReadLikePythonJsonLoads() throws Exception {
        srv = new FakeJuso(q -> switch (q.keyword()) {
            case "빈사전" -> FakeJuso.Reply.json("{\"results\":{\"common\":{\"errorCode\":0,\"totalCount\":0},\"juso\":{}}}");
            case "빈글" -> FakeJuso.Reply.json("{\"results\":{\"common\":{\"errorCode\":\"0\",\"totalCount\":\"0\"},\"juso\":\"\"}}");
            case "글" -> FakeJuso.Reply.json("{\"results\":{\"common\":{\"errorCode\":\"0\",\"totalCount\":\"0\"},\"juso\":\"x\"}}");
            case "목록" -> FakeJuso.Reply.json("{\"results\":[],\"x\":1}");
            case "꼬리" -> FakeJuso.Reply.json(FakeJuso.ok("0", List.of()) + " x");
            case "BOM" -> FakeJuso.Reply.json("﻿" + FakeJuso.ok("0", List.of()));
            case "깨짐" -> new FakeJuso.Reply(200, new byte[] {'{', (byte) 0xFF, '}'}, 0);
            case "숫자칸" -> {
                Map<String, Object> it = FakeJuso.item(1);
                it.put("mtYn", 0);
                yield FakeJuso.Reply.json(FakeJuso.ok(1, List.of(it)));
            }
            default -> FakeJuso.Reply.json(FakeJuso.ok(0, List.of()));
        });
        assertEquals("0", pager().fetch(client(), "빈사전", JusoClient.ROAD).get(0).get(4), "juso가 빈 사전이면 결과 없음(파이썬 or [])");
        assertEquals("0", pager().fetch(client(), "빈글", JusoClient.ROAD).get(0).get(4));
        for (String bad : List.of("글", "목록", "꼬리", "BOM", "깨짐")) {
            assertEquals("도로명주소 응답 꼴이 다르다",
                    assertThrows(JusoException.class, () -> pager().fetch(client(), bad, JusoClient.ROAD)).getMessage(), bad);
        }
        assertTrue(assertThrows(JusoException.class, () -> pager().fetch(client(), "숫자칸", JusoClient.ROAD)).getMessage()
                .endsWith(": mtYn"), "글이 아닌 값은 꼴이 다르다");
        assertEquals("0", pager().fetch(client(), "수", JusoClient.ROAD).get(0).get(4), "totalCount가 수로 와도 읽는다(파이썬 str)");
    }

    @Test
    void aStalledBodyIsCutAndRetriedThenGivesUp() throws Exception {
        srv = new FakeJuso(q -> q.keyword().equals("한번") && q.n() == 1
                ? new FakeJuso.Reply(200, FakeJuso.ok("1", List.of(FakeJuso.item(1))).getBytes(StandardCharsets.UTF_8), 10_000)
                : q.keyword().equals("늘")
                        ? new FakeJuso.Reply(200, FakeJuso.ok("1", List.of(FakeJuso.item(1))).getBytes(StandardCharsets.UTF_8), 10_000)
                        : FakeJuso.pages(1).reply(q));
        long t0 = System.nanoTime();
        assertEquals(1, pager().fetch(client(FakeJuso.KEY, Duration.ofSeconds(1)), "한번", JusoClient.ROAD).size());
        assertEquals(2, srv.calls("한번"));
        String m = assertThrows(JusoException.class,
                () -> pager().fetch(client(FakeJuso.KEY, Duration.ofSeconds(1)), "늘", JusoClient.ROAD)).getMessage();
        assertTrue(m.startsWith("도로명주소 통신 오류: HttpTimeoutException"), m);
        assertEquals(3, srv.calls("늘"), "통신 오류는 두 번 더 부른다(2·5초 뒤)");
        assertTrue((System.nanoTime() - t0) / 1e9 < 9, "본문 멈춤을 기다리지 않는다");
    }

    @Test
    void liveJibunCallsOnlyUnknownQueriesAndJudgesFromTheFile() throws Exception {
        srv = new FakeJuso(FakeJuso.pages(2));
        Path file = tmp.resolve("juso").resolve("juso_jibun.csv");
        Files.createDirectories(file.getParent());
        List<String> known = new ArrayList<>(List.of("알던 곳", "1", "1", "2026-11-10T22:00:00+09:00", "1", "1100000000", "01234",
                "가상시 가상로 9", "0", "9", "0", "1000009"));
        Files.writeString(file, PyCsv.line(FrozenJibun.HEADER) + PyCsv.line(known), StandardCharsets.UTF_8);
        LiveJibun j = LiveJibun.open(file, this::client, pager());
        assertEquals("9", j.lookup("알던 곳").get(0).get("lnbrMnnm"));
        assertEquals(0, srv.total.get());
        List<Map<String, String>> r = j.lookup("새 곳");
        assertEquals(2, r.size());
        assertEquals(1, srv.calls("새 곳"));
        assertEquals(1, j.added());
        assertNotNull(FrozenJibun.load(file).find("새 곳"), "판정은 쓴 파일을 다시 읽어서 한다");
        assertEquals(4, Files.readAllLines(file, StandardCharsets.UTF_8).size());
        j.lookup("새 곳");
        assertEquals(1, srv.calls("새 곳"), "쌓인 검색어는 다시 부르지 않는다");
        LiveJibun noKey = LiveJibun.open(file, () -> client("", Duration.ofSeconds(5)), pager());
        assertEquals(2, noKey.lookup("새 곳").size(), "부를 일이 없으면 키가 없어도 된다");
        assertThrows(JusoException.class, () -> noKey.lookup("또 새 곳"));
    }

    @Test
    void liveAddressCallsOnceForOneQueryAndAppendsWithoutMixing() throws Exception {
        CountDownLatch both = new CountDownLatch(2);
        srv = new FakeJuso(q -> {
            if (q.keyword().startsWith("느린")) {
                both.countDown();
                try {
                    both.await();
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return FakeJuso.pages(130).reply(q);
            }
            return FakeJuso.pages(3).reply(q);
        });
        Path seed = tmp.resolve("juso_road_v1.csv");
        Files.writeString(seed, PyCsv.line(AddressBook.HEADER), StandardCharsets.UTF_8);
        Path file = tmp.resolve("root").resolve("juso").resolve("juso_road.csv");
        LiveAddress a = LiveAddress.open(file, seed, client(), pager());
        assertNull(a.lookup("  "), "빈 검색어는 부르지 않는다");
        assertEquals(0, srv.total.get());
        ExecutorService ex = Executors.newFixedThreadPool(4);
        try {
            List<Future<List<Map<String, String>>>> same = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                same.add(ex.submit(() -> a.lookup("12345^^^가상시  같은 곳^^^")));
            }
            for (Future<List<Map<String, String>>> f : same) {
                assertEquals(3, f.get().size());
            }
            assertEquals(1, srv.calls("가상시 같은 곳"), "같은 검색어는 한 번만 부른다(다듬은 글로)");
            Future<List<Map<String, String>>> x = ex.submit(() -> a.lookup("느린 하나"));
            Future<List<Map<String, String>>> y = ex.submit(() -> a.lookup("느린 둘"));
            assertEquals(130, x.get().size());
            assertEquals(130, y.get().size());
        } finally {
            ex.shutdownNow();
        }
        List<List<String>> rows = PyCsv.readAll(file);
        assertEquals(AddressBook.HEADER, rows.get(0));
        List<String> order = new ArrayList<>();
        for (List<String> r : rows.subList(1, rows.size())) {
            if (order.isEmpty() || !order.get(order.size() - 1).equals(r.get(0))) {
                order.add(r.get(0));
            }
        }
        assertEquals(3, order.size(), "검색어마다 줄이 붙어 있다(섞이지 않는다): " + order.size());
        assertEquals(3 + 130 + 130, rows.size() - 1);
        AddressBook again = AddressBook.load(file);
        assertEquals(3, again.size());
        assertEquals(a.lookup("가상시 같은 곳"), again.lookup("가상시 같은 곳"), "재생(AddressBook)과 같은 결과");
    }

    @Test
    void liveAddressFailuresAreTheirOwnException() throws Exception {
        srv = new FakeJuso(q -> FakeJuso.Reply.json(FakeJuso.error("E0008", "검색어는 두글자 이상 입력되어야 합니다.")));
        LiveAddress a = LiveAddress.open(tmp.resolve("road.csv"), null, client(), pager());
        LiveAddressException e = assertThrows(LiveAddressException.class, () -> a.lookup("가"));
        assertEquals("도로명주소 오류 E0008: 검색어는 두글자 이상 입력되어야 합니다.", e.getMessage());
        assertEquals(PyCsv.line(AddressBook.HEADER), Files.readString(tmp.resolve("road.csv"), StandardCharsets.UTF_8),
                "실패한 검색어는 얼리지 않는다");
        assertFalse(e.getMessage().contains(FakeJuso.KEY));
    }
}
