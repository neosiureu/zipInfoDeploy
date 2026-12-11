package com.zipinfo.data.juso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.fetch.TestClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 도로명주소 키 갈래(7-0 설계 d판 5.5절, 시험 J1): 키 없음·E0001·E0002·E0003·E0014는 키 갈래, 그 밖은 부르기 갈래다. 글은 그대로다. */
class JusoKeyTest {
    @TempDir
    Path tmp;
    FakeJuso srv;

    @AfterEach
    void stop() {
        if (srv != null) {
            srv.close();
        }
    }

    JusoClient client(String key) {
        return new JusoClient(new Http(Duration.ofSeconds(5), Duration.ofSeconds(5)), srv.url(), key, List.of(0, 0), ms -> { },
                () -> { });
    }

    JusoPager pager() {
        return new JusoPager(TestClock.kst3am(), ms -> { }, 0);
    }

    JusoException fail(String key, String query) {
        return assertThrows(JusoException.class, () -> pager().fetch(client(key), query, JusoClient.ROAD));
    }

    @Test
    void keyCodesAndAMissingKeyAreTheKeyKind() throws Exception {
        srv = new FakeJuso(q -> switch (q.keyword()) {
            case "만료" -> FakeJuso.Reply.json(FakeJuso.error("E0014", "개발승인키 기간이 만료되었습니다."));
            case "사이트" -> FakeJuso.Reply.json(FakeJuso.error("E0002", "승인되지 않은 사이트 입니다."));
            case "경로" -> FakeJuso.Reply.json(FakeJuso.error("E0003", "정상적인 경로로 접속하시기 바랍니다."));
            case "시스템" -> FakeJuso.Reply.json(FakeJuso.error("-999", "시스템에러"));
            case "검색어" -> FakeJuso.Reply.json(FakeJuso.error("E0005", "검색어가 입력되지 않았습니다."));
            case "서버" -> new FakeJuso.Reply(500, "oops".getBytes(StandardCharsets.UTF_8), 0);
            default -> FakeJuso.pages(1).reply(q);
        });
        for (String blank : new String[] {null, "", " "}) {
            JusoException e = assertThrows(JusoException.class, () -> client(blank));
            assertTrue(e.key());
            assertEquals("부르기 모드에는 환경 변수 JUSO_KEY가 있어야 한다", e.getMessage());
        }
        JusoException wrong = fail("WRONG", "아무 곳");
        assertTrue(wrong.key());
        assertEquals("도로명주소 오류 E0001: 승인되지 않은 KEY 입니다.", wrong.getMessage());
        JusoException expired = fail(FakeJuso.KEY, "만료");
        assertTrue(expired.key());
        assertEquals("도로명주소 오류 E0014: 개발승인키 기간이 만료되었습니다.", expired.getMessage());
        assertTrue(fail(FakeJuso.KEY, "사이트").key());
        assertTrue(fail(FakeJuso.KEY, "경로").key(), "경로 문제도 기다려 풀리지 않는다(d판)");
        assertFalse(fail(FakeJuso.KEY, "시스템").key(), "시스템 오류는 부르기 갈래");
        JusoException query = fail(FakeJuso.KEY, "검색어");
        assertFalse(query.key());
        assertEquals("도로명주소 오류 E0005: 검색어가 입력되지 않았습니다.", query.getMessage());
        assertFalse(fail(FakeJuso.KEY, "서버").key());
        assertFalse(new JusoException("글").key(), "갈래 없이 만든 것은 부르기 갈래");
    }

    @Test
    void theWorkersExceptionCarriesTheKeyKind() throws Exception {
        srv = new FakeJuso(q -> q.keyword().equals("만료")
                ? FakeJuso.Reply.json(FakeJuso.error("E0014", "개발승인키 기간이 만료되었습니다."))
                : FakeJuso.Reply.json(FakeJuso.error("E0008", "검색어는 두글자 이상 입력되어야 합니다.")));
        LiveAddress good = LiveAddress.open(tmp.resolve("road.csv"), null, client(FakeJuso.KEY), pager());
        assertTrue(assertThrows(LiveAddressException.class, () -> good.lookup("만료")).key());
        assertFalse(assertThrows(LiveAddressException.class, () -> good.lookup("가")).key());
        LiveAddress bad = LiveAddress.open(tmp.resolve("road2.csv"), null, client("WRONG"), pager());
        LiveAddressException e = assertThrows(LiveAddressException.class, () -> bad.lookup("아무 곳"));
        assertTrue(e.key());
        assertEquals("도로명주소 오류 E0001: 승인되지 않은 KEY 입니다.", e.getMessage());
        assertFalse(new LiveAddressException("주소 파일을 쓰거나 읽지 못했다: IOException").key());
    }

    /** 키 변수가 없는 일꾼(7-0 설계 d판 5.5절): 켜지고 쌓인 검색어는 찾는다. 새 검색어를 부를 때 키 갈래다. */
    @Test
    void withoutAKeyTheWorkerOpensFindsKnownQueriesAndNewOnesAreTheKeyKind() throws Exception {
        srv = new FakeJuso(q -> FakeJuso.pages(1).reply(q));
        Path f = tmp.resolve("juso").resolve("juso_road.csv");
        assertEquals(1, LiveAddress.open(f, null, client(FakeJuso.KEY), pager()).lookup("쌓인 곳").size());
        java.util.concurrent.atomic.AtomicInteger built = new java.util.concurrent.atomic.AtomicInteger();
        LiveAddress noKey = LiveAddress.openRepairing(f, null, () -> {
            built.incrementAndGet();
            return client("");
        }, pager(), new TailRepair(tmp.resolve("failed/juso"), tmp, TestClock.kst3am(), "service", null));
        assertEquals(0, noKey.calls());
        assertEquals(1, noKey.lookup("쌓인 곳").size());
        assertEquals(0, built.get(), "쌓인 검색어는 부르는 쪽을 짓지 않는다");
        for (int i = 1; i <= 2; i++) {
            LiveAddressException e = assertThrows(LiveAddressException.class, () -> noKey.lookup("새 곳"));
            assertTrue(e.key());
            assertEquals("부르기 모드에는 환경 변수 JUSO_KEY가 있어야 한다", e.getMessage());
            assertEquals(i, built.get(), "짓지 못한 것은 담아 두지 않는다");
        }
        assertEquals(1, srv.calls("쌓인 곳"));
        assertEquals(0, srv.calls("새 곳"));
        assertEquals(0, noKey.calls());
    }
}
