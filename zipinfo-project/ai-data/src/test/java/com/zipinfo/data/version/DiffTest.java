package com.zipinfo.data.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.Main;
import com.zipinfo.data.replay.ReplayBuild;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** diff 명령(4단계 설계 a판 3절): 가짜 국토부로 판 둘을 만들고 댄다. */
class DiffTest {
    @TempDir
    Path tmp;

    /** 시험 자료 b에 쓰는 지명·값(화면에 나오면 안 된다). */
    static final List<String> SECRET = List.of("가상apt", "가상rh", "가상offi", "나리", "다동", "가동", "나동", "가면", "12-3", "12,345",
            "84.97", "20,000", "25.04.01");
    static final Pattern CODE = Pattern.compile("2222[0-9]");

    static String run(int want, String... args) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = Main.run(args, new PrintStream(buf, true, StandardCharsets.UTF_8), Map.of());
        String s = buf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(want, code, s);
        return s;
    }

    static String diff(Lab lab, int want, String oldId, String newId) {
        return run(want, "diff", "--root", lab.root.dir.toString(), "--old", oldId, "--new", newId);
    }

    static void assertNoCodesOrNames(String screen) {
        for (String s : SECRET) {
            assertFalse(screen.contains(s), "화면에 값이 나왔다: " + s + "\n" + screen);
        }
        assertFalse(CODE.matcher(screen).find(), "화면에 지역 코드가 나왔다\n" + screen);
    }

    /** 쪽 하나(항목들). */
    static byte[] page(List<Map<String, String>> items) {
        StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><response><header>"
                + "<resultCode>000</resultCode><resultMsg>OK</resultMsg></header><body><items>");
        for (Map<String, String> it : items) {
            s.append("<item>");
            it.forEach((k, v) -> s.append('<').append(k).append('>').append(v).append("</").append(k).append('>'));
            s.append("</item>");
        }
        s.append("</items><numOfRows>1000</numOfRows><pageNo>1</pageNo><totalCount>").append(items.size())
                .append("</totalCount></body></response>");
        return s.toString().getBytes(StandardCharsets.UTF_8);
    }

    static Map<String, String> item(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    static List<Map<String, String>> items(byte[] xml) {
        return com.zipinfo.data.raw.SnapshotZip.parsePage(xml, "시험");
    }

    static Map<String, String> with(Map<String, String> m, String... kv) {
        Map<String, String> c = new LinkedHashMap<>(m);
        for (int i = 0; i < kv.length; i += 2) {
            c.put(kv[i], kv[i + 1]);
        }
        return c;
    }

    static void put(Lab lab, String key, List<Map<String, String>> items) {
        TreeMap<Integer, byte[]> p = new TreeMap<>();
        p.put(1, page(items));
        lab.pages.put(key, p);
    }

    /** 판 폴더 안 파일 이름과 SHA-256(diff 앞뒤로 같아야 한다). */
    static Map<String, String> snapshot(Path dir) throws IOException {
        Map<String, String> m = new TreeMap<>();
        try (Stream<Path> w = Files.walk(dir)) {
            for (Path p : w.filter(Files::isRegularFile).toList()) {
                m.put(dir.relativize(p).toString(), ReplayBuild.sha256(p));
            }
        }
        return m;
    }

    @Test
    void twoMakesAreComparedItemByItemAndTheScreenShowsOnlyCounts() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            String k1 = "apt_trade|22220|202503";
            String k2 = "apt_trade|22222|202503";
            String k3 = "rh_trade|22220|202503";
            String k4 = "apt_rent|22221|202505";
            String k5 = "apt_trade|22221|202505";
            String k6 = "offi_trade|22222|202505";
            Map<String, String> e = item("dealAmount", "30,000", "cdealType", "", "cdealDay", "", "excluUseAr", "59.9", "dealYear", "2025",
                    "dealMonth", "5", "dealDay", "9", "floor", "5", "buildYear", "2015", "jibun", "12-3", "umdNm", "가동", "aptNm",
                    "가상apt", "landCd", "1", "aptSeq", "11111-2");
            Map<String, String> o = item("dealAmount", "15,000", "cdealType", "", "cdealDay", "", "excluUseAr", "30.5", "dealYear", "2025",
                    "dealMonth", "5", "dealDay", "11", "floor", "9", "buildYear", "2018", "jibun", "12-3", "umdNm", "나동", "offiNm",
                    "가상offi");
            put(lab, k5, List.of(e, e));
            put(lab, k6, List.of(o));
            assertEquals(0, lab.make());
            String v1 = lab.current();
            // 얼린 날 뒤에 생길 만한 바뀜을 흉내 낸다.
            Map<String, String> a = items(lab.pages.get(k1).get(1)).get(0);
            put(lab, k1, List.of(with(a, "rgstDate", "25.05.01")));                                  // 등기일 칸이 생김(칸 하나)
            Map<String, String> c = items(lab.pages.get(k2).get(1)).get(0);
            put(lab, k2, List.of(with(c, "dealDay", "6", "floor", "7", "dealAmount", "20,000"),     // 늦은 신고(칸 셋이 다른 새 항목)
                    with(c, "cdealType", "O", "cdealDay", "25.04.01")));                              // 해제(칸 둘)
            List<Map<String, String>> r = items(lab.pages.get(k3).get(1));
            put(lab, k3, List.of(with(r.get(0), "dealDay", "6", "floor", "7", "dealAmount", "20,000"), r.get(0), r.get(1), r.get(2)));
            put(lab, k4, List.of(item("deposit", "10,000", "monthlyRent", "0", "excluUseAr", "84.97", "dealYear", "2025", "dealMonth", "5",
                    "dealDay", "5", "floor", "3", "buildYear", "2010", "jibun", "12-3", "umdNm", "가동", "aptNm", "가상apt")));
            put(lab, k5, List.of(e));                                                                 // 겹친 둘 가운데 하나가 빠짐
            lab.pages.remove(k6);                                                                     // 있다가 빔
            lab.nextDay();
            assertEquals(0, lab.make());
            String v2 = lab.current();
            Map<String, String> before1 = snapshot(lab.root.version(v1));
            Map<String, String> before2 = snapshot(lab.root.version(v2));
            String s = diff(lab, 0, v1, v2);
            assertNoCodesOrNames(s);
            assertTrue(s.startsWith("대 보기(읽기만): 옛 판 " + v1 + " → 새 판 " + v2 + "\n"), s);
            assertTrue(s.contains("- 옛 판: 다 만든 판 | make | 받은 시각 "), s);
            assertTrue(s.contains("원문 묶음 648/648 댐\n"), s);
            assertTrue(s.contains("[원문] 묶음: 옛 648, 새 648, 옛에만 0, 새에만 0 | 모두 같음 642, 바뀜 4, 비었다가 생김 1, 있다가 빔 1\n"), s);
            assertTrue(s.contains("[원문] 항목: 옛 9, 새 9 | 같음 4, 바뀜 2, 옛에만 3, 새에만 3\n"), s);
            assertTrue(s.contains("[원문] 바뀐 칸(항목 수, 많은 차례): cdealDay+cdealType 1, rgstDate 1\n"), s);
            assertTrue(s.contains("[원문] 칸 둘 짝짓기를 건너뛴 묶음: 0\n"), s);
            assertTrue(s.contains("apt_trade 옛에만 [] 새에만 [rgstDate]"), s);
            assertTrue(s.contains("rh_trade 같음(12개)"), s);
            assertTrue(s.contains("[다섯 파일] 해시: 두 판 모두 version.txt와 같다(읽은 바이트로 댐)\n"), s);
            assertTrue(s.contains("[다섯 파일] replay_trades(page·pos 뺀 줄): 옛 6, 새 5 | 같음 2, 옛에만 4, 새에만 3\n"), s);
            assertTrue(s.contains("[다섯 파일] cancels: 옛 0, 새 1 | 같음 0, 옛에만 0, 새에만 1\n"), s);
            assertTrue(s.contains("[다섯 파일] replay_bundles: 옛 648, 새 648 | 수가 바뀐 묶음 4(items 4, kept 3, dropped 1, unresolved 0),"
                    + " 옛에만 0, 새에만 0\n"), s);
            assertTrue(s.contains("[다섯 파일] validity: 옛 864, 새 864 | 같음 859, 건수만 바뀜 1, 판정 바뀜 4(1→0 1, 0→1 1), 옛에만 0, 새에만 0\n"), s);
            assertTrue(s.contains("[다섯 파일] validity 갈래 바뀜: one→true_zero 2, true_zero→one 2\n"), s);
            // 원문 zip은 받은 시각이 달라 늘 다르다(입력 snap). 나머지는 바뀐 셈이다.
            assertTrue(s.contains("[다섯 파일] summary에서 값이 다른 줄 6개\n  입력 snap: "), s);
            assertTrue(s.contains("\n  남긴 거래: 6 → 5\n  뺀 거래: 3 → 4\n  뺀 까닭 해제(O): 없음 → 1\n  도로명주소 리 겹침 정함: 1 → 0\n"
                    + "  해제 줄 파일: 0 → 1\n"), s);
            assertTrue(s.contains("[다섯 파일] 지번 검색 사본 줄: 옛 3, 새 3\n"), s);
            assertTrue(s.contains("[달마다] 원문(옛 새 같음 바뀜 옛에만 새에만) | 거래(옛에만 새에만) | 해제(옛에만 새에만) | 다른 묶음 | 판정 바뀐 유효성 줄\n"), s);
            assertTrue(s.contains("\n202503 6 7 3 2 1 2 | 2 2 | 0 1 | 1 | 0\n"), s);
            assertTrue(s.contains("\n202505 3 2 1 0 2 1 | 2 1 | 0 0 | 3 | 4\n"), s);
            assertTrue(s.contains("\n202312 0 0 0 0 0 0 | 0 0 | 0 0 | 0 | 0\n"), s);
            assertTrue(s.contains("\napt_trade 4 4 1 2 1 1 | 2 1 | 0 1 | 2 | 0\n"), s);
            // 가르기(4-2): 셈 대기가 모두 맞고, 자세한 것에 plan4.tsv가 더해진다
            assertTrue(s.contains("\n[가르기] 셈 대기: API마다 두 식 맞음, 같음 − 다듬은 칸 다름 = replay_trades 같음 맞음, 해제 + 정정 + 그 밖 빠짐"
                    + " + 다듬은 칸 다름 = 옛에만 맞음, 정정 + 늦은 신고 + 그 밖 더해짐 + 다듬은 칸 다름 = 새에만 맞음, 새로 생긴 해제 줄 = cancels"
                    + " 새에만 맞음\n"), s);
            assertTrue(s.endsWith("자세한 것(값이 들어 있어 보내지 않는다): diffs/" + v1 + "_" + v2 + " 파일 8개\n대 보기 끝\n"), s);
            // 판 폴더는 그대로이고, 자세한 것은 판 밖에 있다(코드와 값이 든다)
            assertEquals(before1, snapshot(lab.root.version(v1)));
            assertEquals(before2, snapshot(lab.root.version(v2)));
            Path d = lab.root.dir.resolve("diffs").resolve(v1 + "_" + v2);
            String rawItems = Files.readString(d.resolve("raw_items.tsv"), StandardCharsets.UTF_8);
            assertTrue(rawItems.contains("바뀜\tapt_trade\t22222\t202503\tcdealDay+cdealType\t"), rawItems);
            assertEquals(1 + 2 + 3 + 3, rawItems.lines().count(), "머리줄 + 바뀜 2 + 옛에만 3 + 새에만 3");
            assertFalse(Files.exists(d.resolveSibling(v1 + "_" + v2 + ".part")));
            // 다시 치면 새로 쓴다
            assertEquals(s.replaceAll("받은 시각 [^|]*", ""), diff(lab, 0, v1, v2).replaceAll("받은 시각 [^|]*", ""));
            // 같은 판끼리는 모두 같다
            String same = diff(lab, 0, v2, v2);
            assertTrue(same.contains("[원문] 항목: 옛 9, 새 9 | 같음 9, 바뀜 0, 옛에만 0, 새에만 0\n"), same);
            assertTrue(same.contains("[다섯 파일] summary에서 값이 다른 줄 0개\n"), same);
        }
    }

    @Test
    void aStoppedMakeIsComparedByItsRawZipOnly() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("stops/juso_missing"), Lab.REAL_HISTORY)) {
            lab.jusoKey = "";
            assertEquals(1, lab.make());
            String part = lab.root.parts().get(0);
            assertTrue(Files.exists(lab.root.part(part).resolve("raw.zip")));
            lab.jusoKey = com.zipinfo.data.juso.FakeJuso.KEY;
            lab.nextDay();
            assertEquals(0, lab.make());
            String v = lab.current();
            for (String[] pair : List.of(new String[] {part, v}, new String[] {v, part})) {
                String s = diff(lab, 0, pair[0], pair[1]);
                assertNoCodesOrNames(s);
                assertTrue(s.contains("멈춘 make의 .part(원문만 댄다. version.txt가 없어 해시는 대지 않는다)"), s);
                assertTrue(s.contains("[다섯 파일] 한쪽이 멈춘 make의 .part라 원문만 댔다\n"), s);
                assertTrue(s.contains("바뀜 0, 비었다가 생김 0, 있다가 빔 0\n"), s);
                assertTrue(Pattern.compile("\\[원문\\] 항목: 옛 (\\d+), 새 \\1 \\| 같음 \\1, 바뀜 0, 옛에만 0, 새에만 0\n").matcher(s).find(), s);
                assertTrue(s.contains("| - - | - - | - | -\n"), s);
                assertTrue(s.contains(" 파일 0개\n대 보기 끝\n"), s);
            }
        }
    }

    @Test
    void aShrunkOldVersionIsReadThroughGzipAndATamperedFileStops() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            String v1 = lab.current();
            lab.nextDay();
            assertEquals(0, lab.make());
            lab.nextDay();
            assertEquals(0, lab.make());
            String v3 = lab.current();
            Path old = lab.root.version(v1);
            assertTrue(Files.exists(old.resolve("replay_trades_v1.csv.gz")), "보관 정리가 지난 판을 줄였다");
            assertFalse(Files.exists(old.resolve("replay_trades_v1.csv")));
            String s = diff(lab, 0, v1, v3);
            assertTrue(s.contains("[다섯 파일] replay_trades(page·pos 뺀 줄): 옛 3, 새 3 | 같음 3, 옛에만 0, 새에만 0\n"), s);
            assertTrue(s.contains("[다섯 파일] summary에서 값이 다른 줄 1개\n  입력 snap: "), s);
            assertTrue(s.contains("[원문] 항목: 옛 6, 새 6 | 같음 6, 바뀜 0, 옛에만 0, 새에만 0\n"), s);
            // 판 파일이 version.txt와 다르면 멈춘다(꼴이 맞는 줄을 더해도. 자세한 것은 남기지 않는다)
            Path cancels = lab.root.version(v3).resolve("cancels_v1.csv");
            Files.writeString(cancels, Files.readString(cancels, StandardCharsets.UTF_8)
                    + "apt_trade,22222,202503,5,매매,12-3,가상apt,84.97,3,2010,다동,12345,,,25.04.01\n", StandardCharsets.UTF_8);
            String bad = diff(lab, 1, v1, v3);
            assertTrue(bad.endsWith("멈춤: 새 판 " + v3 + "의 cancels_v1.csv이 version.txt와 다르다(크기나 SHA-256)\n"), bad);
            assertFalse(Files.exists(lab.root.dir.resolve("diffs").resolve(v1 + "_" + v3 + ".part")));
            // 원문 zip이 다르면 시작 전에 멈춘다
            Path raw = old.resolve("raw.zip");
            byte[] z = Files.readAllBytes(raw);
            z[z.length - 1] ^= 1;
            Files.write(raw, z);
            String badRaw = diff(lab, 1, v1, v3);
            assertTrue(badRaw.startsWith("멈춤: 옛 판 " + v1 + ": raw.zip의 SHA-256이 version.txt와 다르다"), badRaw);
        }
    }

    @Test
    void diffTakesTheRootLockAndNeedsKnownIds() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            String v = lab.current();
            try (RootLock l = RootLock.take(lab.root.dir)) {
                assertTrue(diff(lab, 1, v, v).startsWith("멈춤: 다른 명령이 자료 뿌리를 쓰고 있다"));
            }
            assertTrue(diff(lab, 1, v, "v20000101-000000").startsWith("멈춤: 그런 판이 없다(list로 본다): v20000101-000000"));
            assertTrue(diff(lab, 1, "../x", v).startsWith("멈춤: 판 ID 꼴이 아니다: ../x"));
            assertTrue(run(1, "diff", "--root", lab.root.dir.toString(), "--old").startsWith("멈춤: 인자 수가 맞지 않는다"));
            assertTrue(run(1, "diff", "--root", lab.root.dir.toString(), "--old", v, "--neww", v).startsWith("멈춤: --new이 없다"));
            assertFalse(Files.exists(lab.root.dir.resolve("diffs")), "멈춘 diff는 자세한 것을 쓰지 않는다");
        }
    }
}
