package com.zipinfo.data.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.data.Main;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.FakeMolit;
import com.zipinfo.data.fetch.TestClock;
import com.zipinfo.data.juso.FakeJuso;
import com.zipinfo.data.replay.Inputs;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 3단계 명령을 Main으로(PC 실행 순서와 같은 길). 키는 env 지도로 넘긴다. */
class CommandTest {
    @TempDir
    Path tmp;

    static String run(Map<String, String> env, int want, String... args) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = Main.run(args, new PrintStream(buf, true, StandardCharsets.UTF_8), env);
        String s = buf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(want, code, s);
        return s;
    }

    /** 얼린 매물 주소 파일 하나만 든 실험 폴더(가상 주소). */
    Path experiment() throws Exception {
        Path e = tmp.resolve("experiment");
        Files.createDirectories(e.resolve("frozen"));
        List<String> row = new ArrayList<>(List.of("가상시 가상동 1", "1", "1", "2026-11-10T22:00:00+09:00", "1"));
        for (String f : AddressBook.FIELDS) {
            row.add(FakeJuso.item(1).get(f).toString());
        }
        Files.writeString(e.resolve("frozen/juso_road_v1.csv"), PyCsv.line(AddressBook.HEADER) + PyCsv.line(row),
                StandardCharsets.UTF_8);
        return e;
    }

    @Test
    void probeCallsEachApiOnceAndShowsNoCodeQueryOrKey() throws Exception {
        Path codes = Lab.FIXTURE.resolve("b/codes.txt");
        try (FakeMolit m = new FakeMolit(q -> FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code())));
             FakeJuso j = new FakeJuso(FakeJuso.pages(1))) {
            Path root = tmp.resolve("root");
            Map<String, String> env = Map.of("MOLIT_SERVICE_KEY", FakeMolit.KEY, "JUSO_KEY", FakeJuso.KEY);
            String s = run(env, 0, "probe", "--root", root.toString(), "--codes", codes.toString(), "--experiment",
                    experiment().toString(), "--molit-base", m.base(), "--juso-url", j.url());
            String ym = LocalDate.now(ZoneId.of("Asia/Seoul")).minusMonths(2).toString().substring(0, 7).replace("-", "");
            assertTrue(s.startsWith("시험 호출: 코드 목록의 첫 코드, 달 " + ym + ", numOfRows=1\n"), s);
            assertTrue(s.contains("- apt_trade ok resultCode=000 totalCount=5 "), s);
            assertTrue(s.contains("    칸 4개: aptNm, dealAmount, sggCd, umdNm\n"), s);
            assertTrue(s.contains("- 도로명주소 ok totalCount=1 이 쪽 결과 1개 (시도 1번)\n"), s);
            assertEquals(6, m.total.get());
            assertEquals(1, j.calls("가상시 가상동 1"));
            for (String c : Inputs.codes(codes)) {
                assertFalse(s.contains(c), "지역 코드를 내지 않는다");
            }
            assertFalse(s.contains("가상시"), "검색어를 내지 않는다");
            assertFalse(s.contains("GOOD") || s.contains(FakeJuso.KEY), "키를 내지 않는다");
            Path day;
            try (var ls = Files.list(root.resolve("calls"))) {
                day = ls.findFirst().orElseThrow();
            }
            List<String> lines = Files.readAllLines(day, StandardCharsets.UTF_8);
            assertEquals(7, lines.size());
            assertTrue(lines.stream().allMatch(l -> l.endsWith(",probe")));
            assertTrue(s.contains("오늘 하루 기록(probe 포함): {apt_rent=1, apt_trade=1, juso=1, offi_rent=1, offi_trade=1, rh_rent=1, rh_trade=1}"), s);
            // 키가 틀리면 상태를 내고 1로 끝난다
            String bad = run(Map.of("MOLIT_SERVICE_KEY", "WRONG", "JUSO_KEY", "WRONG"), 1, "probe", "--root", root.toString(),
                    "--codes", codes.toString(), "--experiment", tmp.resolve("experiment").toString(), "--molit-base", m.base(),
                    "--juso-url", j.url());
            assertTrue(bad.contains("- apt_trade auth resultCode=30 "), bad);
            assertTrue(bad.contains("- 도로명주소 오류: 도로명주소 오류 E0001: 승인되지 않은 KEY 입니다."), bad);
        }
    }

    /** 상대 a판 묶음 검토: 꼴이 깨진 키를 넣어도 probe·make 화면에 키가 나오지 않는다(JVM 스택 추적도 없다). */
    @Test
    void brokenKeysNeverReachTheScreen() throws Exception {
        Path codes = Lab.FIXTURE.resolve("b/codes.txt");
        Path e = experiment();
        try (FakeMolit m = new FakeMolit(q -> FakeMolit.Reply.ok(FakeMolit.okXml(5, q.page(), q.rows(), q.code())));
             FakeJuso j = new FakeJuso(FakeJuso.pages(1))) {
            int n = 0;
            for (String bad : List.of("SECRETabc%2", "SECRET%2Babc def", "\"SECRET%2Babc\"")) {
                Path root = tmp.resolve("root" + (n++));
                Map<String, String> env = Map.of("MOLIT_SERVICE_KEY", bad, "JUSO_KEY", FakeJuso.KEY);
                for (String cmd : List.of("probe", "make")) {
                    String s = run(env, 1, cmd, "--root", root.toString(), "--codes", codes.toString(), "--experiment",
                            e.toString(), "--molit-base", m.base(), "--juso-url", j.url());
                    assertTrue(s.endsWith("멈춤: 환경 변수 MOLIT_SERVICE_KEY의 꼴을 주소에 쓸 수 없다(따옴표나 빈칸이 섞였거나 %가 깨졌을 수 있다). "
                            + "키를 다시 넣는다\n"), cmd + ": " + s.replace("SECRET", "*"));
                    assertFalse(s.contains("SECRET"), cmd + ": 키가 화면에 나왔다");
                }
                assertFalse(Files.exists(root.resolve("versions")), "키가 깨졌으면 .part도 만들지 않는다");
            }
            assertEquals(0, m.total.get());
            // 도로명주소 키는 늘 인코딩하므로 꼴이 깨져도 주소는 만들어진다. 서버가 거절하고, 화면에 키는 없다
            String s = run(Map.of("MOLIT_SERVICE_KEY", FakeMolit.KEY, "JUSO_KEY", "SECRET%2 \"x"), 1, "probe", "--root",
                    tmp.resolve("rootj").toString(), "--codes", codes.toString(), "--experiment", e.toString(), "--molit-base",
                    m.base(), "--juso-url", j.url());
            assertTrue(s.contains("- 도로명주소 오류: 도로명주소 오류 E0001: 승인되지 않은 KEY 입니다.\n"), s.replace("SECRET", "*"));
            assertFalse(s.contains("SECRET"));
            // 호스트 없는 주소: 부르기가 글 없이 멈춘다
            String h = run(Map.of("MOLIT_SERVICE_KEY", "SECRET%2Babc", "JUSO_KEY", "SECRETJ"), 1, "probe", "--root",
                    tmp.resolve("rooth").toString(), "--codes", codes.toString(), "--experiment", e.toString(), "--molit-base",
                    "http:///x", "--juso-url", "http:///y");
            assertTrue(h.endsWith("멈춤: 국토부 주소로 부를 수 없다(주소 꼴)\n"), h.replace("SECRET", "*"));
            assertFalse(h.contains("SECRET"));
        }
    }

    /** 마지막 그물: 잡지 못한 예외도 스택 추적 없이 한 줄로, 키를 가린 뒤에 낸다. */
    @Test
    void theLastNetCatchesUnexpectedErrorsAndHidesKeys() throws Exception {
        Map<String, String> env = Map.of("MOLIT_SERVICE_KEY", " SECRET%2Babc def ", "JUSO_KEY", "SECRETJUSO/+=");
        String t = Main.scrub("at serviceKey=SECRET%2Babc def&x=1 and SECRET%2Babc def, confmKey=SECRETJUSO%2F%2B%3D, "
                + "SECRETJUSO/+= and " + java.net.URLEncoder.encode("SECRETJUSO/+=", StandardCharsets.UTF_8), env);
        assertFalse(t.contains("SECRET"), t);
        assertEquals("", Main.scrub(null, env));
        assertEquals("짧은 값 a는 그대로", Main.scrub("짧은 값 a는 그대로", Map.of("JUSO_KEY", "a")));
        // 해시는 맞지만 값이 깨진 판(묶음 파일의 수 칸이 글자): 엔진처럼 열다 NumberFormatException이 난다
        Path root = tmp.resolve("root");
        String id = "v20261203-030000";
        Path v = root.resolve("versions").resolve(id);
        Files.createDirectories(v);
        Files.writeString(v.resolve("replay_trades_v1.csv"), PyCsv.line(com.zipinfo.ai.data.TradeStore.TRADE_HEADER),
                StandardCharsets.UTF_8);
        Files.writeString(v.resolve("replay_bundles_v1.csv"), PyCsv.line(com.zipinfo.ai.data.TradeStore.BUNDLE_HEADER)
                + "apt_trade,11000,202601,x,0,0,0\n", StandardCharsets.UTF_8);
        Files.writeString(v.resolve("validity_v1.csv"), PyCsv.line(com.zipinfo.ai.data.ValidityTable.HEADER),
                StandardCharsets.UTF_8);
        Files.writeString(v.resolve("cancels_v1.csv"), "x\n", StandardCharsets.UTF_8);
        Files.writeString(v.resolve("summary_v1.txt"), "x\n", StandardCharsets.UTF_8);
        List<String[]> lines = new ArrayList<>();
        lines.add(new String[] {"판", id});
        lines.add(new String[] {"창", "202311~202610"});
        Files.writeString(v.resolve("version.txt"), VersionInfo.text(lines, v, com.zipinfo.data.replay.ReplayBuild.OUT_FILES),
                StandardCharsets.UTF_8);
        Files.writeString(root.resolve("current"), id + "\n", StandardCharsets.UTF_8);
        Path e = tmp.resolve("exp");
        Files.createDirectories(e.resolve("frozen/codego"));
        Files.copy(Lab.REAL_HISTORY, e.resolve("frozen/codego/codego_history_v1.csv"));
        String s = run(env, 1, "store", "--root", root.toString(), "--experiment", e.toString());
        assertTrue(s.startsWith("멈춤(뜻밖의 오류): NumberFormatException: "), s);
        assertEquals(1, s.lines().count(), "스택 추적 없이 한 줄");
        // version.txt의 수 칸이 깨지면 그 판만 읽지 못했다고 하고 list는 돈다
        Files.writeString(v.resolve("version.txt"), "판\t" + id + "\n파일\traw.zip\tAB\tx\n", StandardCharsets.UTF_8);
        assertTrue(run(Map.of(), 0, "list", "--root", root.toString()).contains("- " + id + " | version.txt를 읽지 못했다"));
    }

    @Test
    void missingKeysAndUnknownOptionsStopBeforeAnything() throws Exception {
        Path root = tmp.resolve("root");
        String s = run(Map.of(), 1, "make", "--root", root.toString(), "--codes", Lab.FIXTURE.resolve("b/codes.txt").toString(),
                "--experiment", experiment().toString());
        assertEquals("멈춤: 환경 변수 MOLIT_SERVICE_KEY가 비어 있다\n", s);
        assertFalse(Files.exists(root.resolve("versions")), "키가 없으면 .part도 만들지 않는다");
        assertTrue(run(Map.of(), 1, "list", "--root", root.toString(), "--x", "1").startsWith("멈춤: 모르는 인자: --x"));
        assertTrue(run(Map.of(), 1, "use", "--root", root.toString(), "--id", "v1").startsWith("멈춤: 판 ID 꼴이 아니다"));
        assertTrue(run(Map.of(), 2, "nothing").startsWith("쓰는 법: "));
        assertTrue(run(Map.of(), 0, "list", "--root", root.toString()).startsWith("지금 판: 없음\n바로 앞 판: 없음\nhold: 없음\n판 0개\n"));
    }

    @Test
    void importAndStoreThroughMain() throws Exception {
        // import는 얼린 원문의 창(202311~202610)이라, 같은 창인 11월 make의 원문을 들인다
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY, TestClock.kstNov())) {
            assertEquals(0, lab.make());
            Path raw = lab.root.version(lab.current()).resolve("raw.zip");
            Path e = tmp.resolve("exp");
            Files.createDirectories(e.resolve("frozen/codego"));
            Files.copy(lab.fixture.resolve("listings.csv"), e.resolve("frozen/example_listings_v1.csv"));
            Files.copy(Lab.REAL_HISTORY, e.resolve("frozen/codego/codego_history_v1.csv"));
            Files.copy(lab.fixture.resolve("juso.csv"), e.resolve("frozen/juso_jibun_v1.csv"));
            Path root = tmp.resolve("root");
            String s = run(Map.of(), 0, "import", "--root", root.toString(), "--codes", lab.fixture.resolve("codes.txt").toString(),
                    "--experiment", e.toString(), "--snap", raw.toString());
            assertTrue(s.contains("확인: 묶음(기대) 1080,"), s);
            assertTrue(s.contains("지금 판: v"), s);
            String id = new Root(root).read(new Root(root).current());
            for (String n : com.zipinfo.data.replay.ReplayBuild.OUT_FILES) {
                assertEquals(com.zipinfo.data.replay.ReplayBuild.sha256(lab.root.version(lab.current()).resolve(n)),
                        com.zipinfo.data.replay.ReplayBuild.sha256(root.resolve("versions").resolve(id).resolve(n)), n);
            }
            String st = run(Map.of(), 0, "store", "--root", root.toString(), "--experiment", e.toString());
            assertTrue(st.startsWith("판 " + id + "을 열었다: 창 202311~202610, 묶음 1080, 거래 "), st);
            assertTrue(st.contains("실험 폴더에 prep/out이 없어 DataFiles.load와 대지 않았다"), st);
        }
    }
}
