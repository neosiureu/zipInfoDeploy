package com.zipinfo.data.version;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.Main;
import com.zipinfo.data.Stop;
import com.zipinfo.data.fetch.FakeMolit;
import com.zipinfo.data.fetch.TestClock;
import com.zipinfo.data.replay.ReplayBuild;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 판 만들기와 판 다루기(3단계 설계 b판 2·5·7절). */
class VersionTest {
    @TempDir
    Path tmp;

    static byte[] read(Path p) throws IOException {
        return Files.readAllBytes(p);
    }

    static String text(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    /** totalCount만 바꾼 쪽(받는 도중 새 신고가 들어온 척). */
    static byte[] withTotal(byte[] xml, long total) {
        String s = new String(xml, StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("<totalCount>\\d+</totalCount>").matcher(s);
        assertTrue(m.find());
        return (s.substring(0, m.start()) + "<totalCount>" + total + "</totalCount>" + s.substring(m.end()))
                .getBytes(StandardCharsets.UTF_8);
    }

    static long totalOf(byte[] xml) {
        Matcher m = Pattern.compile("<totalCount>(\\d+)</totalCount>").matcher(new String(xml, StandardCharsets.UTF_8));
        assertTrue(m.find());
        return Long.parseLong(m.group(1));
    }

    static int run(String[] args, StringBuilder screen) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = Main.run(args, new PrintStream(buf, true, StandardCharsets.UTF_8), Map.of());
        screen.append(buf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
        return code;
    }

    @Test
    void makeBuildsAVersionThatMatchesPythonAndTheStep2Build() throws Exception {
        // 11월에 만든 판의 창은 얼린 원문과 같다(202311~202610). 그래서 파이썬 기대 파일, 2단계 build와 바이트까지 같다.
        try (Lab lab = Lab.b(tmp, TestClock.kstNov())) {
            assertEquals(0, lab.make());
            String id = lab.current();
            String screen = lab.screen();
            assertTrue(screen.startsWith("새 판 " + id + " (창 202311~202610)\n"), screen);
            assertTrue(screen.contains("확인: 묶음(기대) 648, 묶음(응답 있음) 648, 묶음(완료 표시) 648, 응답 쪽 648,"), screen);
            assertTrue(screen.contains("지금 판: " + id + "\n"), screen);
            assertEquals(648, lab.molit.total.get());
            Path v = lab.root.version(id);
            assertFalse(Files.exists(lab.root.part(id)));
            for (String n : List.of("raw.zip", "juso_jibun.csv", "version.txt")) {
                assertTrue(Files.exists(v.resolve(n)), n);
            }
            assertFalse(Files.exists(v.resolve("fetch")), "받기 폴더는 판에 남기지 않는다");
            // 파이썬 참조(시험 자료 b의 기대 파일)와: 0건 묶음은 거래·해제 줄을 더하지 않으므로 넷이 같다
            for (String n : List.of("replay_trades_v1.csv", "replay_bundles_v1.csv", "validity_v1.csv", "cancels_v1.csv")) {
                assertArrayEquals(read(lab.fixture.resolve("expected").resolve(n)), read(v.resolve(n)), n);
            }
            // 같은 원문(판의 raw.zip)으로 2단계 build를 돌리면 다섯 파일이 바이트까지 같다
            StringBuilder s2 = new StringBuilder();
            Path out = tmp.resolve("step2");
            assertEquals(0, run(new String[] {"build", "--snap", v.resolve("raw.zip").toString(), "--codes",
                    lab.fixture.resolve("codes.txt").toString(), "--listings", lab.fixture.resolve("listings.csv").toString(),
                    "--history", lab.history.toString(), "--juso", v.resolve("juso_jibun.csv").toString(), "--out",
                    out.toString()}, s2), s2.toString());
            for (String n : ReplayBuild.OUT_FILES) {
                assertArrayEquals(read(out.resolve(n)), read(v.resolve(n)), n);
            }
            // raw.zip의 쪽은 서버가 준 원문 그대로다(푼 바이트로 댄다)
            Map<String, TreeMap<Integer, byte[]>> got = FakeMolit.pagesOf(v.resolve("raw.zip"));
            for (Map.Entry<String, TreeMap<Integer, byte[]>> e : lab.pages.entrySet()) {
                assertEquals(e.getValue().keySet(), got.get(e.getKey()).keySet());
                for (Integer p : e.getValue().keySet()) {
                    assertArrayEquals(e.getValue().get(p), got.get(e.getKey()).get(p));
                }
            }
            VersionInfo info = VersionInfo.read(v.resolve("version.txt"));
            assertEquals(id, info.id());
            assertEquals("완료", info.fields.get("상태"));
            assertEquals("make", info.fields.get("명령"));
            assertEquals("202311~202610", info.fields.get("창"));
            info.verify(v, null);
            assertTrue(text(v.resolve("version.txt")).contains("시도\tapt_trade\t108\n"));
            assertArrayEquals(read(lab.root.jibun()), read(v.resolve("juso_jibun.csv")));
            assertArrayEquals(read(lab.fixture.resolve("juso.csv")), read(v.resolve("juso_jibun.csv")), "부를 일이 없으면 처음 값 그대로");
            // 같은 raw.zip을 import 하면 같은 다섯 파일
            Lab other = new Lab(tmp.resolve("other"), lab.fixture, lab.history);
            try (other) {
                assertEquals(0, other.importZip(v.resolve("raw.zip")));
                Path w = other.root.version(other.current());
                for (String n : ReplayBuild.OUT_FILES) {
                    assertArrayEquals(read(v.resolve(n)), read(w.resolve(n)), "import " + n);
                }
                assertEquals("import", VersionInfo.read(w.resolve("version.txt")).fields.get("명령"));
                assertEquals(0, other.molit.total.get(), "import는 부르지 않는다");
            }
        }
    }

    @Test
    void currentPreviousHoldUseReleaseAndPrune() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            String v1 = lab.current();
            assertNull(lab.previous());
            lab.nextDay();
            assertEquals(0, lab.make());
            String v2 = lab.current();
            assertEquals(v1, lab.previous());
            lab.nextDay();
            assertEquals(0, lab.make());
            String v3 = lab.current();
            assertEquals(v2, lab.previous());
            Path old = lab.root.version(v1);
            assertTrue(Files.exists(old.resolve("replay_trades_v1.csv.gz")), "지금·앞 판이 아닌 판은 줄인다");
            assertFalse(Files.exists(old.resolve("replay_trades_v1.csv")));
            assertTrue(Files.exists(lab.root.version(v2).resolve("replay_trades_v1.csv")), "바로 앞 판은 줄이지 않는다");
            // 되돌리기: 줄인 판도 풀어서 쓴다
            StringBuilder s = new StringBuilder();
            assertEquals(0, run(new String[] {"use", "--root", lab.root.dir.toString(), "--id", v1}, s), s.toString());
            assertEquals(v1, lab.current());
            assertEquals(v3, lab.previous());
            assertEquals(v1, lab.root.read(lab.root.hold()));
            assertTrue(Files.exists(old.resolve("replay_trades_v1.csv")));
            VersionInfo.read(old.resolve("version.txt")).verify(old, null);
            lab.nextDay();
            assertEquals(0, lab.make());
            String v4 = lab.root.complete().get(3);
            assertTrue(lab.screen().contains("hold(" + v1 + ")가 있어 지금 판을 바꾸지 않았다"));
            assertEquals(v1, lab.current(), "hold 동안 make는 current를 바꾸지 않는다");
            s.setLength(0);
            assertEquals(0, run(new String[] {"list", "--root", lab.root.dir.toString()}, s));
            assertTrue(s.toString().contains("hold: " + v1) && s.toString().contains("- " + v1 + " [지금]"), s.toString());
            assertTrue(s.toString().contains("- " + v4 + " [줄임]"), s.toString());
            s.setLength(0);
            assertEquals(0, run(new String[] {"release", "--root", lab.root.dir.toString()}, s), s.toString());
            assertFalse(Files.exists(lab.root.hold()));
            lab.nextDay();
            assertEquals(0, lab.make());
            String v5 = lab.current();
            assertEquals(5, lab.root.complete().size());
            assertEquals(v1, lab.previous());
            // 28일이 지나면 지금·앞 판만 남는다
            lab.clock.advance(Duration.ofDays(40));
            s.setLength(0);
            assertEquals(0, run(new String[] {"prune", "--root", lab.root.dir.toString()}, s), s.toString());
            // prune 명령은 시스템 시계를 쓴다(2026-12 시험 시계보다 앞이면 아무것도 지우지 않는다). 지우기는 시험 시계로 본다
            Versions.prune(lab.root, lab.clock, 28, 3, new PrintStream(new ByteArrayOutputStream()));
            assertEquals(List.of(v1, v5), lab.root.complete());
        }
    }

    @Test
    void aSwitchIsRefusedWhenAFileDiffersFromVersionTxt() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            String v1 = lab.current();
            lab.nextDay();
            assertEquals(0, lab.make());
            String v2 = lab.current();
            Path f = lab.root.version(v1).resolve("validity_v1.csv");
            if (!Files.exists(f)) {
                Versions.unzipFiles(lab.root.version(v1));
            }
            Files.writeString(f, "area\n", StandardCharsets.UTF_8);
            IOException e = assertThrows(IOException.class, () -> Versions.switchTo(lab.root, v1));
            assertTrue(e.getMessage().contains("validity_v1.csv의 SHA-256이 version.txt와 다르다"), e.getMessage());
            assertEquals(v2, lab.current());
            StringBuilder s = new StringBuilder();
            assertEquals(1, run(new String[] {"use", "--root", lab.root.dir.toString(), "--id", v1}, s));
            assertFalse(Files.exists(lab.root.hold()), "해시가 다르면 hold도 두지 않는다");
            assertEquals(v2, lab.current());
        }
    }

    @Test
    void aDailyQuotaKeepsThePartAndTheNextMakeResumesIt() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            AtomicInteger n = new AtomicInteger();
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(q -> n.incrementAndGet() > 300
                    ? FakeMolit.Reply.ok(FakeMolit.commonError("22", "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR"))
                    : normal.reply(q));
            assertEquals(3, lab.make());
            String s = lab.screen();
            String id = lab.root.parts().get(0);
            assertTrue(s.contains("멈춤(이어받기): 일일 한도. 지금 판은 그대로다. 다음 make가 " + id + "를 이어 받는다"), s);
            assertNull(lab.current());
            assertTrue(text(lab.root.part(id).resolve(VersionMaker.STATE)).startsWith("일일 한도"));
            StringBuilder l = new StringBuilder();
            run(new String[] {"list", "--root", lab.root.dir.toString()}, l);
            assertTrue(l.toString().contains("- " + id + ".part | 창 202312~202611 | 이어받기 대기: 일일 한도"), l.toString());
            lab.molit.behavior(normal);
            lab.nextDay();
            int before = lab.molit.total.get();
            assertEquals(0, lab.make());
            assertTrue(lab.screen().startsWith("이어 받는 판 " + id + " (창 202312~202611)\n"), lab.screen());
            assertEquals(id, lab.current(), "이어 받은 판은 처음 ID 그대로");
            assertEquals(648 - 300, lab.molit.total.get() - before, "받은 묶음은 다시 부르지 않는다");
            assertTrue(lab.root.parts().isEmpty());
        }
    }

    @Test
    void aBundleWhoseTotalChangedIsRefetchedOnceThenItPasses() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            String key = lab.pages.keySet().iterator().next();
            String[] k = key.split("\\|");
            byte[] page1 = lab.pages.get(key).get(1);
            long total = totalOf(page1);
            AtomicInteger round = new AtomicInteger();
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(q -> {
                if (!(q.api().equals(k[0]) && q.code().equals(k[1]) && q.ym().equals(k[2]))) {
                    return normal.reply(q);
                }
                if (q.page() == 1) {
                    round.incrementAndGet();
                }
                if (round.get() >= 2) {
                    return normal.reply(q);
                }
                // 첫 번째: 1쪽은 total+1이라 하고, 2쪽은 0건에 total
                return q.page() == 1 ? FakeMolit.Reply.ok(withTotal(page1, total + 1))
                        : FakeMolit.Reply.ok(FakeMolit.okXml(total, 99, q.rows(), q.code()));
            });
            assertEquals(0, lab.make());
            String s = lab.screen();
            assertTrue(s.contains("받는 도중 totalCount가 바뀐 묶음 1개를 지우고 다시 받는다(1번째)"), s);
            assertTrue(s.contains("문제 1\n") && s.contains("문제 0\n"), s);
            Path v = lab.root.version(lab.current());
            assertArrayEquals(read(lab.fixture.resolve("expected").resolve("replay_trades_v1.csv")),
                    read(v.resolve("replay_trades_v1.csv")));
        }
    }

    @Test
    void aTotalThatKeepsChangingStopsAfterTwoRefetches() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            String key = lab.pages.keySet().iterator().next();
            String[] k = key.split("\\|");
            byte[] page1 = lab.pages.get(key).get(1);
            long total = totalOf(page1);
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(q -> !(q.api().equals(k[0]) && q.code().equals(k[1]) && q.ym().equals(k[2])) ? normal.reply(q)
                    : q.page() == 1 ? FakeMolit.Reply.ok(withTotal(page1, total + 1))
                    : FakeMolit.Reply.ok(FakeMolit.okXml(total, 99, q.rows(), q.code())));
            assertEquals(1, lab.make());
            String s = lab.screen();
            String id = lab.root.parts().get(0);
            assertTrue(s.contains("멈춤: 다시 받기 2번 뒤에도 확인 문제: 쪽마다 totalCount가 다름 1. 지금 판은 그대로다(failed/" + id
                    + ".txt)"), s);
            assertTrue(text(lab.root.failed(id)).contains("까닭\t다시 받기 2번 뒤에도"));
            assertTrue(text(lab.root.failed(id)).endsWith("\n갈래\tCHECK\n"), "멈춤 기록의 갈래 줄(7-0 설계 d판 2절)");
            assertNull(lab.current());
            // 멈춘 .part는 이어 받지 않는다: 다음 make는 새 ID로 처음부터
            lab.molit.behavior(normal);
            lab.nextDay();
            assertEquals(0, lab.make());
            assertTrue(lab.screen().startsWith("새 판 "));
            assertTrue(Files.exists(lab.root.part(id)), "멈춘 .part는 최근 셋까지 남긴다");
        }
    }

    @Test
    void outageTimeAndKeyEndings() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            lab.molit.behavior(q -> FakeMolit.Reply.of(503, "<html>503</html>".getBytes(StandardCharsets.UTF_8)));
            assertEquals(3, lab.make());
            assertTrue(lab.screen().contains("멈춤(이어받기): 다시 부르기를 다 하고도 오류로 끝난 묶음이 잇달아 3개(긴 장애)"));
            assertEquals(3 * 7, lab.molit.total.get());
            assertEquals(1, lab.root.parts().size());
            // 시간 상한: 읽을 때마다 1분 가는 시계, 상한 30분
            lab.molit.behavior(FakeMolit.serving(lab.pages));
            lab.maxTime = Duration.ofMinutes(30);
            lab.clock.step(Duration.ofMinutes(1));
            assertEquals(3, lab.make());
            String s = lab.screen();
            assertTrue(s.startsWith("이어 받는 판 "), s);
            assertTrue(s.contains("멈춤(이어받기): make 시간 상한(30분)"), s);
            lab.clock.step(Duration.ZERO);
            lab.maxTime = Duration.ofHours(3);
            // 키 문제는 멈춤(이어 받지 않음)
            lab.molitKey = "WRONG";
            assertEquals(1, lab.make());
            String id = lab.root.parts().get(lab.root.parts().size() - 1);
            assertTrue(lab.screen().contains("멈춤: 키 문제"));
            assertTrue(Files.exists(lab.root.failed(id)));
            assertTrue(text(lab.root.failed(id)).endsWith("\n갈래\tKEY\n"));
            assertNull(lab.current());
        }
    }

    @Test
    void onlyTheLatestThreePartsAreKept() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            lab.molitKey = "WRONG";
            for (int i = 0; i < 5; i++) {
                assertEquals(1, lab.make());
                lab.nextDay();
            }
            assertEquals(3, lab.root.parts().size());
            try (var ls = Files.list(lab.root.dir.resolve("failed"))) {
                assertEquals(5, ls.count(), "멈춘 까닭 파일은 남긴다");
            }
        }
    }

    @Test
    void theDiskGuardStopsBeforeFetching() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            lab.minFree = Long.MAX_VALUE;
            Stop s = assertThrows(Stop.class, lab::make);
            assertTrue(s.getMessage().startsWith("디스크 남은 공간이 "), s.getMessage());
            assertEquals(0, lab.molit.total.get());
            assertTrue(lab.root.parts().isEmpty());
        }
    }

    @Test
    void multiSourceStopsWithoutMakingAVersion() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("stops/multi_source"), Lab.REAL_HISTORY)) {
            assertEquals(1, lab.make());
            String s = lab.screen();
            assertTrue(s.contains("멈춤: 다듬기 멈춤: ") && s.contains("후보가 둘 이상"), s);
            assertNull(lab.current());
            assertTrue(lab.root.complete().isEmpty());
        }
    }

    @Test
    void aMissingJibunQueryIsCalledFrozenAndCopiedIntoTheVersion() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("stops/juso_missing"), Lab.REAL_HISTORY)) {
            lab.jusoKey = "";
            assertEquals(1, lab.make());
            assertTrue(lab.screen().contains("멈춤: 다듬기 멈춤: 부르기 모드에는 환경 변수 JUSO_KEY가 있어야 한다"));
            assertTrue(text(lab.root.failed(lab.root.parts().get(0))).endsWith("\n갈래\tKEY\n"), "키 없음은 KEY 갈래(5.5절)");
            lab.jusoKey = com.zipinfo.data.juso.FakeJuso.KEY;
            lab.nextDay();
            long before = Files.readAllLines(lab.root.jibun()).size();
            assertEquals(0, lab.make());
            String s = lab.screen();
            // 못 정한 거래 하나가 후보 검색어 넷을 부른다(모두 0건이라 못 정함으로 남는다)
            assertTrue(s.contains("지번 검색: 새로 부른 검색어 4개, 시도 4번"), s);
            assertTrue(s.contains(", 못 정함 1,"), s);
            assertEquals(4, lab.juso.total.get());
            assertEquals(before + 4, Files.readAllLines(lab.root.jibun()).size(), "검색어마다 0건 줄 하나");
            Path v = lab.root.version(lab.current());
            assertArrayEquals(read(lab.root.jibun()), read(v.resolve("juso_jibun.csv")));
            assertTrue(text(v.resolve("summary_v1.txt")).contains("입력\tjuso\t" + ReplayBuild.sha256(lab.root.jibun())));
            String day = text(lab.root.calls().resolve("2026-12-04.log"));
            assertTrue(day.lines().anyMatch(x -> x.endsWith(",juso,make")), "도로명주소 시도도 하루 기록에 센다");
        }
    }

    @Test
    void theRootLockIsHeldByEveryChangingCommand() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            try (RootLock l = RootLock.take(lab.root.dir)) {
                Stop s = assertThrows(Stop.class, lab::make);
                assertTrue(s.getMessage().startsWith("다른 명령이 자료 뿌리를 쓰고 있다"));
                for (String cmd : List.of("release", "prune")) {
                    StringBuilder out = new StringBuilder();
                    assertEquals(1, run(new String[] {cmd, "--root", lab.root.dir.toString()}, out), cmd);
                    assertTrue(out.toString().startsWith("멈춤: 다른 명령이"), out.toString());
                }
                StringBuilder out = new StringBuilder();
                assertEquals(1, run(new String[] {"use", "--root", lab.root.dir.toString(), "--id", lab.current()}, out));
                assertEquals(0, run(new String[] {"list", "--root", lab.root.dir.toString()}, new StringBuilder()), "list는 읽기만");
            }
            assertTrue(Files.exists(lab.root.dir.resolve("make.lock")), "잠금 파일이 남아 있어도 다음 명령은 잡는다");
            lab.nextDay();
            assertEquals(0, lab.make());
        }
    }
}
