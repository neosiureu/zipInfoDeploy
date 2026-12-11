package com.zipinfo.data.version;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.Alerts;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.FakeMolit;
import com.zipinfo.data.history.FakeCodego;
import com.zipinfo.data.juso.FakeJuso;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * make의 끝 기록(7-0 설계 d판 2·3·5·6절, 시험 S1·S3·M1~M3·H1·J1·R(make)): 멈춤 기록의 갈래 줄, make_last.txt, 깨진 지번 꼬리,
 * 이력 다름의 checked.txt 옮기기.
 */
class MakeLastTest {
    static final Pattern STAMP = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}");

    @TempDir
    Path tmp;

    static String text(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    /** make_last.txt 한 줄이 이 판·끝·갈래이고, 날짜·시작·끝이 시험 시계의 한국 시각이다. */
    static void last(Lab lab, String id, int code, String kind) throws IOException {
        String[] c = lab.makeLast();
        assertNotNull(c, "make_last.txt가 없다");
        assertEquals(6, c.length);
        assertTrue(STAMP.matcher(c[1]).matches() && STAMP.matcher(c[2]).matches(), String.join("|", c));
        assertEquals(c[1].substring(0, 10), c[0], "날짜는 시작의 한국 날짜");
        assertTrue(c[1].compareTo(c[2]) <= 0);
        assertEquals(id == null ? "없음" : id, c[3]);
        assertEquals(String.valueOf(code), c[4]);
        assertEquals(kind, c[5]);
    }

    /** 멈춤 기록(failed/<판>.txt)의 줄: 판·시각·까닭 셋 다음에 갈래. */
    static List<String> failed(Lab lab, String id) throws IOException {
        List<String> lines = Files.readAllLines(lab.root.failed(id), StandardCharsets.UTF_8);
        assertEquals("판\t" + id, lines.get(0));
        assertTrue(lines.get(1).startsWith("시각\t"));
        assertTrue(lines.get(2).startsWith("까닭\t"));
        return lines;
    }

    static String newest(Lab lab) throws IOException {
        List<String> parts = lab.root.parts();
        return parts.get(parts.size() - 1);
    }

    /** 뿌리 바로 밑에 make_last 임시 파일이 남지 않았다. */
    static void noTemp(Lab lab) throws IOException {
        try (Stream<Path> s = Files.list(lab.root.dir)) {
            assertEquals(List.of(), s.map(p -> p.getFileName().toString()).filter(n -> n.startsWith("make_last.") && n.endsWith(".tmp"))
                    .toList());
        }
    }

    // ------------------------------------------------------------------ M1: 끝 0·3

    @Test
    void doneHeldAndResumeAreWrittenAfterEveryMake() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertNull(lab.makeLast());
            assertEquals(0, lab.makeRecorded());
            String v1 = lab.current();
            last(lab, v1, 0, "DONE");
            assertEquals("2026-12-03", lab.makeLast()[0]);
            assertEquals("2026-12-03T03:00:00", lab.makeLast()[1]);
            // hold: 판은 만들었지만 바꾸지 않았다
            lab.root.write(lab.root.hold(), v1);
            lab.nextDay();
            assertEquals(0, lab.makeRecorded());
            List<String> done = lab.root.complete();
            last(lab, done.get(done.size() - 1), 0, "HELD");
            assertEquals(v1, lab.current());
            lab.root.remove(lab.root.hold());
            // 이어받기: 일일 한도
            AtomicInteger n = new AtomicInteger();
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(q -> n.incrementAndGet() > 300
                    ? FakeMolit.Reply.ok(FakeMolit.commonError("22", "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR"))
                    : normal.reply(q));
            lab.nextDay();
            assertEquals(3, lab.makeRecorded());
            String part = newest(lab);
            last(lab, part, 3, "RESUME");
            // 이어 받은 판: 처음 ID 그대로
            lab.molit.behavior(normal);
            lab.nextDay();
            assertEquals(0, lab.makeRecorded());
            last(lab, part, 0, "DONE");
            assertEquals("2026-12-06", lab.makeLast()[0], "날짜는 이번 make의 시작 날");
            noTemp(lab);
            // 키와 지역 코드 같은 수가 없다(판 ID와 시각을 빼고 다섯 자리 넘는 수가 없다)
            String t = text(MakeLast.file(lab.root));
            assertFalse(t.contains(FakeMolit.KEY) || t.contains(FakeJuso.KEY));
            String bare = STAMP.matcher(t).replaceAll("").replaceAll("v[0-9]{8}-[0-9]{6}", "").replaceAll("[0-9]{4}-[0-9]{2}-[0-9]{2}", "");
            assertFalse(Pattern.compile("[0-9]{5,}").matcher(bare).find(), t);
        }
    }

    // ------------------------------------------------------------------ S3·M1: 멈춤의 갈래

    @Test
    void failKindsAreWrittenToTheFailedFileAndMakeLast() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            // KEY: 국토부 키 문제(멈춤, 이어 받지 않음)
            lab.molitKey = "WRONG";
            assertEquals(1, lab.makeRecorded());
            String id = newest(lab);
            assertEquals(List.of("갈래\tKEY"), failed(lab, id).subList(3, 4));
            assertEquals(4, failed(lab, id).size());
            last(lab, id, 1, "KEY");
            assertTrue(lab.screen().contains("멈춤: 키 문제(서비스키 등록이나 활용신청을 probe로 본다). 지금 판은 그대로다(failed/" + id
                    + ".txt)\n"), "화면 줄은 그대로");
            lab.molitKey = FakeMolit.KEY;
            // CHECK: 다시 받아도 totalCount가 바뀌는 묶음
            String key = lab.pages.keySet().iterator().next();
            String[] k = key.split("\\|");
            byte[] page1 = lab.pages.get(key).get(1);
            long total = VersionTest.totalOf(page1);
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(q -> !(q.api().equals(k[0]) && q.code().equals(k[1]) && q.ym().equals(k[2])) ? normal.reply(q)
                    : q.page() == 1 ? FakeMolit.Reply.ok(VersionTest.withTotal(page1, total + 1))
                    : FakeMolit.Reply.ok(FakeMolit.okXml(total, 99, q.rows(), q.code())));
            lab.nextDay();
            assertEquals(1, lab.makeRecorded());
            id = newest(lab);
            assertEquals("갈래\tCHECK", failed(lab, id).get(3));
            last(lab, id, 1, "CHECK");
            noTemp(lab);
        }
    }

    @Test
    void stopsThatNeverReachTheFailFileStillWriteMakeLast() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            // STOP: 국토부 키 환경 변수가 빔(판 ID를 정하기 전)
            lab.molitKey = "";
            Stop s = assertThrows(Stop.class, lab::makeRecorded);
            assertEquals("환경 변수 MOLIT_SERVICE_KEY가 비어 있다", s.getMessage());
            last(lab, null, 1, "STOP");
            lab.molitKey = FakeMolit.KEY;
            // DISK
            lab.minFree = Long.MAX_VALUE;
            lab.clock.advance(Duration.ofSeconds(1));
            s = assertThrows(Stop.class, lab::makeRecorded);
            assertTrue(s.getMessage().startsWith("디스크 남은 공간이 "), s.getMessage());
            assertEquals("DISK", s.kind());
            last(lab, null, 1, "DISK");
            lab.minFree = 0;
            // LOCK: 다른 명령이 잠금을 쥠
            lab.clock.advance(Duration.ofSeconds(1));
            try (RootLock l = RootLock.take(lab.root.dir)) {
                s = assertThrows(Stop.class, lab::makeRecorded);
                assertEquals("LOCK", s.kind());
                last(lab, null, 1, "LOCK");
            }
            assertTrue(lab.root.parts().isEmpty());
            assertEquals(0, lab.molit.total.get());
            // 갈래가 없는 Stop은 그대로다
            assertNull(new Stop("x").kind());
            assertEquals(List.of(), new Stop("x").cells());
            noTemp(lab);
        }
    }

    // ------------------------------------------------------------------ S1

    @Test
    void multiSourceWritesTheCellsApartAndShowsOnlyTheCount() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("stops/multi_source"), Lab.REAL_HISTORY)) {
            assertEquals(1, lab.makeRecorded());
            String id = newest(lab);
            List<String> f = failed(lab, id);
            assertEquals("까닭\t다듬기 멈춤: 건이 있는 후보가 둘 이상인 달이 있다", f.get(2), "까닭 줄은 그대로");
            assertEquals("갈래\tMULTI_SOURCE", f.get(3));
            assertTrue(f.get(4).matches("칸\t[1-9][0-9]*"), f.get(4));
            assertEquals(5, f.size());
            int n = Integer.parseInt(f.get(4).substring(2));
            Path cells = lab.root.failed(id).resolveSibling(id + "_cells.tsv");
            List<String> rows = Files.readAllLines(cells, StandardCharsets.UTF_8);
            assertEquals("영역\tAPI\t달\t후보\t건수", rows.get(0));
            Set<String> distinct = new HashSet<>();
            for (String r : rows.subList(1, rows.size())) {
                String[] c = r.split("\t", -1);
                assertEquals(5, c.length, "열 다섯");
                assertTrue(c[2].matches("[0-9]{6}") && c[4].matches("[0-9]+"));
                distinct.add(c[0] + "|" + c[1] + "|" + c[2]);
            }
            assertEquals(n, distinct.size(), "칸 수는 (영역, API, 달)이 다른 것의 수");
            assertTrue(rows.size() - 1 >= 2 * n, "칸마다 후보가 둘 이상");
            String s = lab.screen();
            assertTrue(s.contains("멈춤: 다듬기 멈춤: 건이 있는 후보가 둘 이상인 달이 있다(MULTI_SOURCE, 칸 " + n + "개). 지금 판은 그대로다(failed/"
                    + id + ".txt)\n"), s);
            // 화면에 지역 코드가 없다: 칸 목록의 영역 코드가 화면 어디에도 없고, 멈춤 줄에는 판 ID 말고 다섯 자리 넘는 수가 없다
            for (String r : rows.subList(1, rows.size())) {
                assertFalse(s.contains(r.split("\t")[0]), "영역 코드가 화면에 나왔다");
            }
            for (String line : s.split("\n")) {
                if (line.startsWith("멈춤")) {
                    assertFalse(Pattern.compile("[0-9]{5,}").matcher(line.replaceAll("v[0-9]{8}-[0-9]{6}", "")).find(), line);
                }
            }
            assertFalse(text(lab.root.failed(id)).replaceAll("v[0-9]{8}-[0-9]{6}", "").replaceAll(STAMP.pattern(), "")
                    .matches("(?s).*[0-9]{5,}.*"), "멈춤 기록에도 코드가 없다");
            last(lab, id, 1, "MULTI_SOURCE");
            assertNull(lab.current());
            assertTrue(lab.root.complete().isEmpty());
            try (Stream<Path> p = Files.walk(lab.root.part(id))) {
                assertFalse(p.anyMatch(x -> x.getFileName().toString().endsWith("_cells.tsv")), "칸 목록은 failed/에만");
            }
            // 멈춘 .part는 이어 받지 않는다
            lab.nextDay();
            assertEquals(1, lab.makeRecorded());
            assertTrue(lab.screen().startsWith("새 판 "));
            last(lab, newest(lab), 1, "MULTI_SOURCE");
        }
    }

    // ------------------------------------------------------------------ J1(make)·R(make)

    @Test
    void jusoKeyProblemsAreKeyAndOtherJusoErrorsAreClean() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("stops/juso_missing"), Lab.REAL_HISTORY)) {
            lab.jusoKey = "";
            assertEquals(1, lab.makeRecorded());
            String id = newest(lab);
            assertTrue(lab.screen().contains("멈춤: 다듬기 멈춤: 부르기 모드에는 환경 변수 JUSO_KEY가 있어야 한다. 지금 판은 그대로다"), "화면 줄은 그대로");
            assertEquals("갈래\tKEY", failed(lab, id).get(3));
            last(lab, id, 1, "KEY");
            lab.jusoKey = "WRONG";
            lab.nextDay();
            assertEquals(1, lab.makeRecorded());
            String s = lab.screen();
            assertTrue(s.contains("\n멈춤: 다듬기 멈춤: 도로명주소 오류 E0001: 승인되지 않은 KEY 입니다.. 지금 판은 그대로다"), s);
            last(lab, newest(lab), 1, "KEY");
            lab.jusoKey = FakeJuso.KEY;
            lab.juso.behavior(q -> FakeJuso.Reply.json(FakeJuso.error("E0014", "개발승인키 기간이 만료되었습니다.")));
            lab.nextDay();
            assertEquals(1, lab.makeRecorded());
            last(lab, newest(lab), 1, "KEY");
            lab.juso.behavior(q -> FakeJuso.Reply.json(FakeJuso.error("E0005", "검색어가 입력되지 않았습니다.")));
            lab.nextDay();
            assertEquals(1, lab.makeRecorded());
            id = newest(lab);
            assertEquals("갈래\tCLEAN", failed(lab, id).get(3));
            last(lab, id, 1, "CLEAN");
            assertFalse(Files.exists(Alerts.file(lab.root.dir)), "make는 키 문제를 make_last로만 알린다");
        }
    }

    @Test
    void aBrokenJibunTailIsCutInsideTheMakeAndTheVersionUsesTheCutFile() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("stops/juso_missing"), Lab.REAL_HISTORY)) {
            assertEquals(0, lab.makeRecorded());
            byte[] good = Files.readAllBytes(lab.root.jibun());
            // 다음 검색어를 덧붙이다 끊긴 꼴
            byte[] tail = "가상 꼬리,1,1,2026-12-03T03:0".getBytes(StandardCharsets.UTF_8);
            Files.write(lab.root.jibun(), tail, StandardOpenOption.APPEND);
            lab.nextDay();
            lab.screen();
            int calls = lab.juso.total.get();
            assertEquals(0, lab.makeRecorded());
            String s = lab.screen();
            assertTrue(s.contains("\n주소 쌓는 파일 juso_jibun.csv의 깨진 꼬리를 잘라 냈다(" + tail.length + "바이트, 1줄). 사본: "
                    + "failed/juso/juso_jibun.csv.20261204T030000\n"), s);
            assertArrayEquals(good, Files.readAllBytes(lab.root.jibun()));
            assertEquals(calls, lab.juso.total.get(), "쌓인 검색어는 다시 부르지 않는다");
            assertArrayEquals(good, Files.readAllBytes(lab.root.version(lab.current()).resolve("juso_jibun.csv")));
            List<List<String>> alerts = Alerts.read(lab.root.dir);
            assertEquals(1, alerts.size());
            assertEquals(List.of("2026-12-04T03:00:00", "make", "REPAIRED"), alerts.get(0).subList(0, 3));
            assertEquals(good.length + tail.length, Files.size(lab.root.dir.resolve("failed/juso/juso_jibun.csv.20261204T030000")));
            last(lab, lab.current(), 0, "DONE");
        }
    }

    @Test
    void aBrokenJibunMiddleStopsAsFileAndTheNextMakeResumesWithoutRefetching() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.makeRecorded());
            Path jibun = lab.root.jibun();
            byte[] good = Files.readAllBytes(jibun);
            List<List<String>> rows = PyCsv.readAll(jibun);
            assertTrue(rows.size() >= 4, "묶음 셋 이상");
            List<String> mid = new ArrayList<>(rows.get(2));
            mid.set(2, "7");
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < rows.size(); i++) {
                b.append(PyCsv.line(i == 2 ? mid : rows.get(i)));
            }
            byte[] broken = b.toString().getBytes(StandardCharsets.UTF_8);
            Files.write(jibun, broken);
            lab.nextDay();
            IOException e = assertThrows(IOException.class, lab::makeRecorded);
            assertEquals("juso_jibun.csv: 가운데 검색어 묶음이 깨졌다(2번째 묶음). 고치지 않는다", e.getMessage());
            String id = newest(lab);
            last(lab, id, 1, "FILE");
            assertArrayEquals(broken, Files.readAllBytes(jibun), "자르지 않는다");
            assertFalse(Files.exists(lab.root.dir.resolve("failed/juso")));
            assertFalse(Files.exists(lab.root.failed(id)), "멈춤 기록이 없어 다음 make가 이어 받는다");
            // 사람이 고치면 다음 make는 받은 원문을 이어 받는다(다시 받지 않는다)
            Files.write(jibun, good);
            int before = lab.molit.total.get();
            lab.nextDay();
            assertEquals(0, lab.makeRecorded());
            assertTrue(lab.screen().contains("이어 받는 판 " + id + " "));
            assertEquals(before, lab.molit.total.get());
            last(lab, id, 0, "DONE");
        }
    }

    // ------------------------------------------------------------------ H1(#226)

    /** checked.txt: 확인한 날과 이 실험대 이력 표 해시. */
    static void checked(Lab lab, String day) throws IOException {
        Path f = lab.root.history().resolve(HistoryCheck.CHECKED);
        Files.createDirectories(f.getParent());
        Files.writeString(f, "확인한 날\t" + day + "\n표 해시\t" + HistoryCheck.sha256(Files.readAllBytes(lab.history)) + "\n",
                StandardCharsets.UTF_8);
    }

    static List<String> moved(Lab lab) throws IOException {
        Path d = lab.root.history().resolve(HistoryCheck.MOVED);
        if (!Files.exists(d)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(d)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void aDifferentHistoryFromThePersonsCommandMakesTheNextMakeCheckAgain() throws Exception {
        List<String[]> rows = HistoryLabTest.singlePageRows(2);
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            FakeCodego cg = lab.codego(HistoryLabTest.changed(rows));
            // 같음이 나왔던 날이 창 끝날 뒤라 make는 확인하지 않는 때다
            checked(lab, "2099-12-31");
            byte[] record = Files.readAllBytes(lab.root.history().resolve(HistoryCheck.CHECKED));
            // 사람이 친 history-check가 다름
            assertEquals(1, HistoryCheck.command(lab.settings()));
            String s = lab.screen();
            assertTrue(s.contains("\n확인 기록을 history/moved/checked_20261203T030000.txt로 옮겼다. 다음 make가 다시 확인한다\n"), s);
            assertFalse(Files.exists(lab.root.history().resolve(HistoryCheck.CHECKED)));
            assertEquals(List.of("checked_20261203T030000.txt"), moved(lab));
            assertArrayEquals(record, Files.readAllBytes(lab.root.history().resolve("moved/checked_20261203T030000.txt")));
            List<List<String>> alerts = Alerts.read(lab.root.dir);
            assertEquals(1, alerts.size());
            assertEquals(List.of("2026-12-03T03:00:00", "history-check", "HISTORY"), alerts.get(0).subList(0, 3));
            assertNull(lab.makeLast(), "사람 명령은 make_last.txt를 쓰지 않는다");
            HistoryLabTest.noCodes(s);
            // 다음 make는 다시 확인하고 멈춘다
            int calls = cg.total.get();
            lab.clock.advance(Duration.ofSeconds(1));
            assertEquals(1, lab.makeRecorded());
            assertTrue(cg.total.get() > calls, "다시 확인했다");
            String id = Root.newId(lab.clock);
            assertEquals("갈래\tHISTORY", failed(lab, id).get(3));
            last(lab, id, 1, "HISTORY");
            assertFalse(lab.screen().contains("확인 기록을"), "옮길 checked.txt가 없으면 할 일이 없다");
            assertEquals(1, Alerts.read(lab.root.dir).size(), "make의 다름은 알림 줄을 쓰지 않는다(make_last의 HISTORY로 알린다)");
            assertEquals(0, lab.molit.total.get());
        }
    }

    @Test
    void aDifferentHistoryInsideAMakeMovesTheRecordAndSameOrCannotLeaveIt() throws Exception {
        List<String[]> rows = HistoryLabTest.singlePageRows(2);
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            FakeCodego cg = lab.codego(HistoryLabTest.changed(rows));
            checked(lab, "2026-11-20");
            assertEquals(1, lab.makeRecorded());
            assertTrue(lab.screen().contains("\n확인 기록을 history/moved/checked_20261203T030000.txt로 옮겼다. 다음 make가 다시 확인한다\n"));
            assertEquals(List.of("checked_20261203T030000.txt"), moved(lab));
            last(lab, Root.newId(lab.clock), 1, "HISTORY");
            assertFalse(Files.exists(Alerts.file(lab.root.dir)));
            // 같은 초에 또 다름이 나와도 이름이 겹치지 않는다
            checked(lab, "2026-11-20");
            assertEquals(1, HistoryCheck.command(lab.settings()));
            assertEquals(List.of("checked_20261203T030000-2.txt", "checked_20261203T030000.txt"), moved(lab));
            // 같음: 새 기록을 쓰고 옮기지 않는다
            cg.behavior(FakeCodego.serving(HistoryLabTest.FROZEN));
            checked(lab, "2026-11-20");
            assertEquals(0, HistoryCheck.command(lab.settings()));
            assertTrue(text(lab.root.history().resolve(HistoryCheck.CHECKED)).startsWith("확인한 날\t2026-12-03\n"));
            assertEquals(2, moved(lab).size());
            // 못 받음: 기록을 그대로 둔다
            cg.behavior((page, n) -> new FakeCodego.Reply(500, new byte[0]));
            byte[] before = Files.readAllBytes(lab.root.history().resolve(HistoryCheck.CHECKED));
            assertEquals(3, HistoryCheck.command(lab.settings()));
            assertArrayEquals(before, Files.readAllBytes(lab.root.history().resolve(HistoryCheck.CHECKED)));
            assertEquals(2, moved(lab).size());
            assertEquals(1, Alerts.read(lab.root.dir).size(), "알림은 사람 명령의 다름 한 번");
        }
    }

    // ------------------------------------------------------------------ M2·M3

    @Test
    void onlyTheMakePathWritesItAndOldTempFilesAreCleaned() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            assertNull(lab.makeLast(), "make()만으로는 쓰지 않는다(Main의 make 길만 쓴다)");
            StringBuilder out = new StringBuilder();
            assertEquals(0, VersionTest.run(new String[] {"list", "--root", lab.root.dir.toString()}, out));
            assertEquals(0, VersionTest.run(new String[] {"prune", "--root", lab.root.dir.toString()}, out));
            assertNull(lab.makeLast());
            // 한 시간 넘은 임시 파일은 지우고, 새것은 두며, 이번 쓰기의 임시 파일은 남지 않는다
            Path old = lab.root.dir.resolve("make_last.123.tmp");
            Path fresh = lab.root.dir.resolve("make_last.456.tmp");
            Files.writeString(old, "x");
            Files.writeString(fresh, "y");
            Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
            lab.nextDay();
            assertEquals(0, lab.makeRecorded());
            assertFalse(Files.exists(old));
            assertTrue(Files.exists(fresh));
            Files.delete(fresh);
            noTemp(lab);
            // 두 번 써도 줄은 하나(앞 줄을 바꾼다)
            lab.nextDay();
            assertEquals(0, lab.makeRecorded());
            assertEquals(2, Files.readAllLines(MakeLast.file(lab.root), StandardCharsets.UTF_8).size());
            Matcher m = STAMP.matcher(text(MakeLast.file(lab.root)));
            assertTrue(m.find());
        }
    }
}
