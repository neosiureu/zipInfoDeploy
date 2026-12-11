package com.zipinfo.data.version;

import static com.zipinfo.data.version.WindowLabTest.quotaAfter300;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Window;
import com.zipinfo.data.Main;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.FakeMolit;
import com.zipinfo.data.fetch.TestClock;
import com.zipinfo.data.history.CodegoPages;
import com.zipinfo.data.history.FakeCodego;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 법정동 이력 확인(5단계 d판 4절): 언제 확인하는지, 같음·다름·못 받음에서 make가 무엇을 하는지, history-check 명령. */
class HistoryLabTest {
    static final Path FROZEN = Lab.FROZEN_CODEGO;
    static final String SAME_LINE = "얼린 이력 표와 같다. 확인한 날 %s을 history/checked.txt에 적었다(창 끝날이 이날까지인 판은 다시 확인하지 않는다)\n";

    @TempDir
    Path tmp;

    static String frozenHash() throws IOException {
        return HistoryCheck.sha256(Files.readAllBytes(Lab.REAL_HISTORY));
    }

    /** 이력 확인의 화면 줄에 쪽 이름·코드가 없다(판 ID·해시를 뺀 글에 다섯 자리 넘는 수가 없다). */
    static void noCodes(String screen) throws IOException {
        StringBuilder b = new StringBuilder();
        for (String line : screen.split("\n")) {
            if (Stream.of("창 끝날", "법정동", "받은 쪽", "얼린 이력", "지금 확인한 날", "멈춤").anyMatch(line::startsWith)) {
                b.append(line).append('\n');
            }
        }
        String t = b.toString();
        assertTrue(t.contains("법정동"), screen);
        for (String page : CodegoPages.pageNames(FROZEN)) {
            assertFalse(t.contains(page), "쪽 이름이 화면에 나왔다");
        }
        t = t.replaceAll("[0-9A-F]{64}", "").replaceAll("v[0-9]{8}-[0-9]{6}", "");
        assertFalse(Pattern.compile("[0-9]{5,}").matcher(t).find(), "코드 같은 수가 화면에 나왔다");
    }

    /** 얼린 이력 표에서 한 쪽(시도 통째 쪽이 아닌 쪽)에만 나오고 폐지일이 없는 현존 코드 n개: {코드, 쪽, 이름}. */
    static List<String[]> singlePageRows(int n) throws IOException {
        List<String[]> out = new ArrayList<>();
        List<List<String>> rows = PyCsv.readAll(Lab.REAL_HISTORY);
        for (List<String> r : rows.subList(1, rows.size())) {
            if (!r.get(6).contains(";") && !r.get(6).endsWith("_all") && r.get(4).equals("현존") && r.get(3).isEmpty()
                    && out.stream().noneMatch(x -> x[1].equals(r.get(6)))) {
                out.add(new String[] {r.get(0), r.get(6), r.get(1)});
            }
            if (out.size() == n) {
                break;
            }
        }
        assertEquals(n, out.size());
        return out;
    }

    static String renamed(String text, String code) {
        String t = text.replaceFirst("(<td class=\"table_left\">" + code + "</td>\\s*<td class=\"table_center01\">)", "$1새");
        assertFalse(t.equals(text));
        return t;
    }

    static String abolished(String text, String code) {
        String t = text.replaceFirst("(<td class=\"table_left\">" + code + "</td>\\s*<td class=\"table_center01\">[^<]*</td>\\s*"
                + "<td class=\"table_center01_11\"><center>)현존(</center></td>\\s*<td class=\"table_center01_11\">[^<]*</td>\\s*"
                + "<td class=\"table_center01_11\">[^<]*</td>\\s*<td class=\"table_center01_11\">)[^<]*(</td>)", "$1폐지$220261201$3");
        assertFalse(t.equals(text));
        return t;
    }

    /** 두 코드를 고친 쪽: 하나는 이름, 하나는 폐지. */
    static FakeCodego.Behavior changed(List<String[]> rows) {
        FakeCodego.Behavior frozen = FakeCodego.serving(FROZEN);
        return (page, n) -> {
            FakeCodego.Reply r = frozen.reply(page, n);
            String text = new String(r.body(), StandardCharsets.UTF_8);
            if (page.equals(rows.get(0)[1])) {
                return FakeCodego.Reply.page(renamed(text, rows.get(0)[0]));
            }
            if (page.equals(rows.get(1)[1])) {
                return FakeCodego.Reply.page(abolished(text, rows.get(1)[0]));
            }
            return r;
        };
    }

    // ------------------------------------------------------------------ 때

    @Test
    void theCheckIsDueWhenTheWindowEndsAfterTheCheckedDay() throws Exception {
        assertFalse(HistoryCheck.due(DataFiles.WINDOW_V1, HistoryCheck.FROZEN_DAY), "얼린 창(끝 10/31)은 확인할 때가 아니다(import)");
        Window dec = new Window("202312", "202611", 3);
        assertEquals(LocalDate.of(2026, 11, 30), HistoryCheck.endDay(dec));
        assertTrue(HistoryCheck.due(dec, HistoryCheck.FROZEN_DAY));
        assertTrue(HistoryCheck.due(dec, LocalDate.of(2026, 11, 29)));
        assertFalse(HistoryCheck.due(dec, LocalDate.of(2026, 11, 30)));
        assertFalse(HistoryCheck.due(dec, LocalDate.of(2026, 12, 3)));
        assertTrue(HistoryCheck.due(new Window("202401", "202612", 3), LocalDate.of(2026, 12, 3)));

        Path dir = tmp.resolve("history");
        Files.createDirectories(dir);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        HistoryCheck hc = new HistoryCheck(dir, Lab.REAL_HISTORY, FROZEN, TestClock.kst3am(), ms -> { }, 0,
                new PrintStream(buf, true, StandardCharsets.UTF_8));
        assertEquals(new HistoryCheck.Checked(HistoryCheck.FROZEN_DAY, "얼린 날 2026-11-10, 확인 기록 없음"), hc.checked());
        Path f = dir.resolve(HistoryCheck.CHECKED);
        Files.writeString(f, "확인한 날\t2026-12-04\n표 해시\t" + frozenHash() + "\n", StandardCharsets.UTF_8);
        assertEquals(new HistoryCheck.Checked(LocalDate.of(2026, 12, 4), "2026-12-04, history/checked.txt"), hc.checked());
        Files.writeString(f, "확인한 날\t2026-12-04\r\n표 해시\t" + frozenHash() + "\r\n", StandardCharsets.UTF_8);
        assertEquals(LocalDate.of(2026, 12, 4), hc.checked().day(), "줄끝 CRLF도 읽는다");
        Files.writeString(f, "확인한 날\t2026-12-04\n표 해시\t" + "0".repeat(64) + "\n", StandardCharsets.UTF_8);
        assertEquals(new HistoryCheck.Checked(HistoryCheck.FROZEN_DAY, "얼린 날 2026-11-10, 확인 기록이 다른 이력 표의 것"), hc.checked());
        Files.writeString(f, "확인한 날\t2026-12-4\n표 해시\t" + frozenHash() + "\n", StandardCharsets.UTF_8);
        assertEquals(new HistoryCheck.Checked(HistoryCheck.FROZEN_DAY, "얼린 날 2026-11-10, 확인 기록을 읽지 못함"), hc.checked());
        Files.writeString(f, "확인한 날\t2026-11-01\n표 해시\t" + frozenHash() + "\n", StandardCharsets.UTF_8);
        assertEquals(new HistoryCheck.Checked(HistoryCheck.FROZEN_DAY, "얼린 날 2026-11-10"), hc.checked());
        assertEquals("", buf.toString(StandardCharsets.UTF_8));
    }

    @Test
    void kindsCountEachCodeOnceInOrder() {
        List<List<String>> a = List.of(
                List.of("1", "가", "", "", "현존", "0", "p"),     // 같음
                List.of("2", "나", "", "", "현존", "0", "p"),     // 폐지로(이름도 바뀌었지만 폐지로 센다)
                List.of("3", "다", "", "", "폐지", "0", "p"),     // 현존으로
                List.of("4", "라", "", "", "현존", "0", "p"),     // 이름
                List.of("5", "마", "", "", "현존", "0", "p"),     // 그 밖(쪽)
                List.of("6", "바", "", "", "현존", "0", "p"));    // 없어짐
        List<List<String>> b = List.of(
                List.of("1", "가", "", "", "현존", "0", "p"),
                List.of("2", "나2", "", "20261201", "폐지", "0", "p"),
                List.of("3", "다", "", "", "현존", "0", "p"),
                List.of("4", "라2", "", "", "현존", "0", "p"),
                List.of("5", "마", "", "", "현존", "0", "p;q"),
                List.of("7", "사", "20261201", "", "현존", "0", "p"));  // 새
        List<List<String>> lines = new ArrayList<>();
        Map<String, Integer> k = HistoryCheck.kinds(a, b, lines);
        assertEquals(Map.of("새 코드", 1, "없어진 코드", 1, "폐지로 바뀜", 1, "현존으로 바뀜", 1, "이름 바뀜", 1, "그 밖 칸 바뀜", 1), k);
        assertEquals(6, lines.size());
        assertEquals(List.of("폐지로 바뀜", "2", "나", "", "", "현존", "0", "p", "나2", "", "20261201", "폐지", "0", "p"), lines.get(0));
        assertEquals(List.of("새 코드", "7", "", "", "", "", "", "", "사", "20261201", "", "현존", "0", "p"), lines.get(5));
    }

    // ------------------------------------------------------------------ make와 함께

    @Test
    void aDecemberMakeChecksOnceAndTheNextMonthChecksAgain() throws Exception {
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            FakeCodego cg = lab.codego(FakeCodego.serving(FROZEN));
            assertEquals(0, lab.make());
            String id = lab.current();
            String s = lab.screen();
            assertTrue(s.startsWith("새 판 " + id + " (창 202312~202611)\n"
                    + "창 끝날 2026-11-30이 확인한 날(얼린 날 2026-11-10, 확인 기록 없음)보다 뒤라 받기 전에 법정동 이력을 확인한다\n"
                    + "법정동 이력 확인: code.go.kr 24쪽을 얼린 쪽과 같은 조건으로 받는다\n"
                    + "받은 쪽 24, 표 줄 1426, 표 해시 " + frozenHash() + "\n"
                    + String.format(SAME_LINE, "2026-12-03")), s);
            assertTrue(s.contains("\n확인: 묶음(기대) 1080, 묶음(응답 있음) 1080,"), s);
            noCodes(s);
            assertEquals(24, cg.total.get());
            for (String page : CodegoPages.pageNames(FROZEN)) {
                assertEquals(1, cg.calls(page));
            }
            Path h = lab.root.history();
            assertTrue(Files.readString(h.resolve("checked.txt"), StandardCharsets.UTF_8).startsWith(
                    "확인한 날\t2026-12-03\n표 해시\t" + frozenHash() + "\n쪽\t24\n줄\t1426\n시각\t2026-12-03T03:00:"));
            assertArrayEquals(Files.readAllBytes(Lab.REAL_HISTORY), Files.readAllBytes(h.resolve("last/table.csv")));
            try (Stream<Path> st = Files.list(h.resolve("last"))) {
                assertEquals(25, st.count(), "받은 24쪽과 표");
            }
            // 다음 날: 창 끝날(11/30)이 확인한 날(12/03)보다 앞이라 확인하지 않는다
            lab.nextDay();
            assertEquals(0, lab.make());
            s = lab.screen();
            assertFalse(s.contains("법정동"), s);
            assertEquals(24, cg.total.get());
            // 1월: 창 끝날 12/31이 확인한 날보다 뒤라 다시 확인한다
            lab.clock.advance(Duration.ofDays(32));
            assertEquals(0, lab.make());
            s = lab.screen();
            assertTrue(s.contains("창 끝날 2026-12-31이 확인한 날(2026-12-03, history/checked.txt)보다 뒤라 받기 전에 법정동 이력을 확인한다\n"), s);
            assertTrue(s.contains(String.format(SAME_LINE, "2027-01-05")), s);
            assertEquals(48, cg.total.get());
        }
    }

    @Test
    void aDifferentTableStopsTheMakeBeforeAnyPartAndShowsOnlyCounts() throws Exception {
        List<String[]> rows = singlePageRows(2);
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            FakeCodego cg = lab.codego(changed(rows));
            assertEquals(1, lab.make());
            String id = Root.newId(lab.clock);
            String s = lab.screen();
            assertTrue(s.startsWith("새 판 " + id + " (창 202312~202611)\n"), s);
            assertTrue(s.contains("\n얼린 이력 표와 다르다: 새 코드 0, 없어진 코드 0, 폐지로 바뀜 1, 현존으로 바뀜 0, 이름 바뀜 1, 그 밖 칸 바뀜 0. "
                    + "값은 history/last/changes.tsv에 있다(보내지 않는다)\n"
                    + "멈춤: 법정동 이력이 얼린 표와 달라 받지 않았다(새 이력은 사람이 보고 정한다). 지금 판은 그대로다(failed/" + id + ".txt)\n"), s);
            assertTrue(s.endsWith("(failed/" + id + ".txt)\n"), "보관 정리도 돌지 않는다: " + s);
            noCodes(s);
            for (String[] r : rows) {
                assertFalse(s.contains(r[2]), "이름이 화면에 나왔다");
            }
            assertEquals(0, lab.molit.total.get(), "국토부는 부르지 않았다");
            assertEquals(List.of(), lab.root.parts(), ".part를 만들지 않았다");
            assertTrue(Files.readString(lab.root.failed(id), StandardCharsets.UTF_8).contains("까닭\t법정동 이력이 얼린 표와 달라"));
            assertTrue(Files.readString(lab.root.failed(id), StandardCharsets.UTF_8).endsWith("\n갈래\tHISTORY\n"));
            assertFalse(Files.exists(lab.root.history().resolve("checked.txt")));
            List<String> changes = Files.readAllLines(lab.root.history().resolve("last/changes.tsv"), StandardCharsets.UTF_8);
            assertEquals(3, changes.size());
            assertTrue(changes.get(0).startsWith("갈래\tcode\t옛 name\t"));
            assertTrue(changes.stream().anyMatch(l -> l.startsWith("이름 바뀜\t" + rows.get(0)[0] + "\t" + rows.get(0)[2] + "\t")));
            assertTrue(changes.stream().anyMatch(l -> l.startsWith("폐지로 바뀜\t" + rows.get(1)[0] + "\t")));
            assertEquals(null, lab.current(), "지금 판이 없던 뿌리는 그대로 없다");
            // 사람이 정하기 전까지는 make마다 다시 확인하고 멈춘다
            lab.clock.advance(Duration.ofSeconds(1));
            assertEquals(1, lab.make());
            assertEquals(48, cg.total.get());
        }
    }

    @Test
    void aFailedCallOrABrokenPageStopsForTheNextMakeWithoutAPart() throws Exception {
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            List<String> names = CodegoPages.pageNames(FROZEN);
            FakeCodego.Behavior frozen = FakeCodego.serving(FROZEN);
            FakeCodego cg = lab.codego((page, n) -> page.equals(names.get(2)) ? new FakeCodego.Reply(500, new byte[0])
                    : frozen.reply(page, n));
            String stop = "멈춤(이어받기): 법정동 이력을 확인하지 못해 받지 않았다. 지금 판은 그대로다. 다음 make가 다시 확인한다\n";
            assertEquals(3, lab.make());
            String s = lab.screen();
            assertTrue(s.endsWith("법정동 이력 확인: code.go.kr 24쪽을 얼린 쪽과 같은 조건으로 받는다\n"
                    + "법정동 이력을 확인하지 못했다: 3번째 쪽: 응답 500\n" + stop), s);
            assertEquals(5, cg.total.get(), "두 쪽, 그리고 셋째 쪽을 세 번");
            // 쪽 꼴이 다름(쪽 넘김), UTF-8이 아님, 연결 끊김, 한 코드가 두 쪽에 다르게 나옴(둘째 쪽 자리에 첫 쪽을 고쳐 줌)
            String firstText = Files.readString(FROZEN.resolve(names.get(0) + ".html"), StandardCharsets.UTF_8);
            String firstCode = CodegoPages.parse("x", firstText).rows().get(0).code();
            List<FakeCodego.Behavior> bad = List.of(
                    (page, n) -> FakeCodego.Reply.page(new String(frozen.reply(page, n).body(), StandardCharsets.UTF_8)
                            .replaceFirst("paging-item([^']*)'>1<", "paging-item$1'>1<</a> paging-item'>2<")),
                    (page, n) -> new FakeCodego.Reply(200, new byte[] {(byte) 0xFF}),
                    (page, n) -> FakeCodego.Reply.drop(),
                    (page, n) -> page.equals(names.get(1)) ? FakeCodego.Reply.page(renamed(firstText, firstCode))
                            : frozen.reply(page, n));
            // 끊김의 예외 갈래 이름은 OS와 JDK에 따라 다를 수 있어 이름 꼴만 본다
            List<String> why = List.of(Pattern.quote("쪽 꼴이 다르다: 1번째 쪽: 쪽 넘김이 있다(2쪽)"),
                    Pattern.quote("1번째 쪽: 답이 UTF-8로 읽히지 않는다"), Pattern.quote("1번째 쪽: 통신 오류(") + "[A-Za-z]+\\)",
                    Pattern.quote("표를 만들지 못했다: 한 코드가 두 쪽에 다르게 나온다: 1번째 쪽, 2번째 쪽"));
            for (int i = 0; i < bad.size(); i++) {
                cg.behavior(bad.get(i));
                lab.clock.advance(Duration.ofSeconds(1));
                assertEquals(3, lab.make());
                s = lab.screen();
                assertTrue(Pattern.compile("법정동 이력을 확인하지 못했다: " + why.get(i) + "\n" + Pattern.quote(stop) + "\\z").matcher(s).find(), s);
                noCodes(s);
            }
            assertEquals(0, lab.molit.total.get());
            assertEquals(List.of(), lab.root.parts());
            assertFalse(Files.exists(lab.root.dir.resolve("failed")), "다시 확인하는 멈춤이라 failed를 쓰지 않는다");
            assertFalse(Files.exists(lab.root.history().resolve("checked.txt")));
            // 고쳐지면 다음 make가 확인하고 받는다
            cg.behavior(frozen);
            lab.nextDay();
            assertEquals(0, lab.make());
            assertTrue(lab.screen().contains(String.format(SAME_LINE, "2026-12-04")));
        }
    }

    @Test
    void aResumedPartIsNotCheckedAgain() throws Exception {
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            FakeCodego cg = lab.codego(FakeCodego.serving(FROZEN));
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(quotaAfter300(lab));
            assertEquals(3, lab.make());
            assertEquals(24, cg.total.get());
            String part = lab.root.parts().get(0);
            Files.delete(lab.root.history().resolve("checked.txt"));
            lab.screen();
            lab.molit.behavior(normal);
            lab.nextDay();
            assertEquals(0, lab.make());
            String s = lab.screen();
            assertTrue(s.startsWith("이어 받는 판 " + part + " (창 202312~202611)\n"), s);
            assertFalse(s.contains("법정동"), "이어받기는 .part를 만들 때 확인을 지났다");
            assertEquals(24, cg.total.get());
        }
    }

    @Test
    void importNeverChecks() throws Exception {
        try (Lab lab = Lab.b(tmp, TestClock.kstNov())) {
            assertEquals(0, lab.make());
            Path raw = lab.root.version(lab.current()).resolve("raw.zip");
            lab.historyChecked = false;
            Files.delete(lab.root.history().resolve("checked.txt"));
            lab.clock.advance(Duration.ofDays(30));
            assertEquals(0, lab.importZip(raw), "얼린 창이라 확인하지 않는다(부르면 실험대가 깨진다)");
        }
    }

    // ------------------------------------------------------------------ 명령

    static String run(int want, String... args) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = Main.run(args, new PrintStream(buf, true, StandardCharsets.UTF_8),
                Map.of("MOLIT_SERVICE_KEY", FakeMolit.KEY, "JUSO_KEY", "x"));
        String s = buf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(want, code, s);
        return s;
    }

    /** 얼린 쪽 둘과 그 둘로 만든 이력 표만 든 실험 폴더(실제 기다림 1초로 짧게). */
    Path twoPageExperiment() throws IOException {
        Path e = tmp.resolve("exp");
        Path c = e.resolve("frozen/codego");
        Files.createDirectories(c);
        for (String page : CodegoPages.pageNames(FROZEN).subList(0, 2)) {
            Files.copy(FROZEN.resolve(page + ".html"), c.resolve(page + ".html"));
        }
        Files.write(c.resolve("codego_history_v1.csv"), CodegoPages.csv(CodegoPages.build(c)));
        return e;
    }

    @Test
    void historyCheckThroughMain() throws Exception {
        Path e = twoPageExperiment();
        Path root = tmp.resolve("root");
        try (FakeCodego cg = new FakeCodego(FakeCodego.serving(FROZEN))) {
            String s = run(0, "history-check", "--root", root.toString(), "--experiment", e.toString(), "--codego-base", cg.base());
            String today = LocalDate.now(java.time.Clock.systemUTC().withZone(com.zipinfo.data.fetch.CallLog.KST)).toString();
            assertTrue(s.startsWith("지금 확인한 날: 얼린 날 2026-11-10, 확인 기록 없음\n"
                    + "법정동 이력 확인: code.go.kr 2쪽을 얼린 쪽과 같은 조건으로 받는다\n받은 쪽 2, 표 줄 "), s);
            assertTrue(s.endsWith(String.format(SAME_LINE, today)), s);
            noCodes(s);
            assertEquals(2, cg.total.get());
            assertTrue(Files.exists(root.resolve("history/checked.txt")));
            // 다시 치면 확인 기록을 읽고 또 확인한다(명령은 때와 상관없이 한 번 확인한다)
            s = run(0, "history-check", "--root", root.toString(), "--experiment", e.toString(), "--codego-base", cg.base());
            assertTrue(s.startsWith("지금 확인한 날: " + today + ", history/checked.txt\n"), s);
            // 못 받으면 3
            cg.behavior((page, n) -> new FakeCodego.Reply(200, new byte[] {(byte) 0xFF}));
            s = run(3, "history-check", "--root", root.toString(), "--experiment", e.toString(), "--codego-base", cg.base());
            assertTrue(s.endsWith("법정동 이력을 확인하지 못했다: 1번째 쪽: 답이 UTF-8로 읽히지 않는다\n"), s);
            // 다르면 1(쪽 하나의 이름을 바꿈)
            String first = CodegoPages.pageNames(e.resolve("frozen/codego")).get(0);
            String code = CodegoPages.parse("x", Files.readString(FROZEN.resolve(first + ".html"), StandardCharsets.UTF_8)).rows()
                    .get(0).code();
            FakeCodego.Behavior frozen = FakeCodego.serving(FROZEN);
            cg.behavior((page, n) -> page.equals(first)
                    ? FakeCodego.Reply.page(renamed(new String(frozen.reply(page, n).body(), StandardCharsets.UTF_8), code))
                    : frozen.reply(page, n));
            s = run(1, "history-check", "--root", root.toString(), "--experiment", e.toString(), "--codego-base", cg.base());
            assertTrue(s.contains("\n얼린 이력 표와 다르다: 새 코드 0, 없어진 코드 0, 폐지로 바뀜 0, 현존으로 바뀜 0, 이름 바뀜 1, 그 밖 칸 바뀜 0. "), s);
            noCodes(s);
            // #226(7-0 설계 d판 6절): 확인 기록을 옮기고, 사람 명령이라 알림 줄을 쓴다. make_last.txt는 make만 쓴다
            assertTrue(s.contains("\n확인 기록을 history/moved/checked_"), s);
            assertFalse(Files.exists(root.resolve("history/checked.txt")));
            List<List<String>> alerts = com.zipinfo.data.Alerts.read(root);
            assertEquals(1, alerts.size());
            assertEquals(List.of("history-check", "HISTORY"), alerts.get(0).subList(1, 3));
            assertFalse(Files.exists(root.resolve(MakeLast.NAME)));
        }
    }

    @Test
    void makeThroughMainChecksBeforeFetching() throws Exception {
        // Main의 make도 확인을 건다: 다른 표면 국토부를 부르기 전에 멈춘다
        Path e = twoPageExperiment();
        Files.writeString(e.resolve("frozen/example_listings_v1.csv"), "x\n", StandardCharsets.UTF_8);
        Path root = tmp.resolve("root");
        String first = CodegoPages.pageNames(e.resolve("frozen/codego")).get(0);
        String code = CodegoPages.parse("x", Files.readString(FROZEN.resolve(first + ".html"), StandardCharsets.UTF_8)).rows()
                .get(0).code();
        FakeCodego.Behavior frozen = FakeCodego.serving(FROZEN);
        try (FakeCodego cg = new FakeCodego((page, n) -> page.equals(first)
                ? FakeCodego.Reply.page(renamed(new String(frozen.reply(page, n).body(), StandardCharsets.UTF_8), code))
                : frozen.reply(page, n));
             FakeMolit m = new FakeMolit(q -> FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code())))) {
            String s = run(1, "make", "--root", root.toString(), "--codes", Lab.FIXTURE.resolve("b/codes.txt").toString(),
                    "--experiment", e.toString(), "--molit-base", m.base(), "--codego-base", cg.base());
            assertTrue(s.contains("보다 뒤라 받기 전에 법정동 이력을 확인한다\n법정동 이력 확인: code.go.kr 2쪽을 "), s);
            assertTrue(s.contains("\n멈춤: 법정동 이력이 얼린 표와 달라 받지 않았다(새 이력은 사람이 보고 정한다). "), s);
            assertEquals(2, cg.total.get());
            assertEquals(0, m.total.get());
            assertFalse(Files.exists(root.resolve("versions")), ".part를 만들지 않았다");
            // Main의 make는 make_last.txt를 쓴다(7-0 설계 d판 3절)
            List<String> last = Files.readAllLines(root.resolve(MakeLast.NAME), StandardCharsets.UTF_8);
            assertEquals(MakeLast.HEADER, last.get(0));
            assertTrue(last.get(1).endsWith("\t1\tHISTORY"), last.get(1));
            assertFalse(Files.exists(com.zipinfo.data.Alerts.file(root)), "make의 다름은 알림 줄을 쓰지 않는다");
        }
    }

    /** 시험 시계 값이 바뀌면 위 시험의 날짜 글도 바뀐다. */
    @Test
    void theLabClockIsTheThirdOfDecemberKst() {
        assertEquals(Instant.parse("2026-12-02T18:00:00Z"), TestClock.kst3am().instant());
    }
}
