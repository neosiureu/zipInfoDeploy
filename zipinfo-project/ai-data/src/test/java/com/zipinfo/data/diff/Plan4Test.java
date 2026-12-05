package com.zipinfo.data.diff;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.clean.Cleaner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** 가르기 핵심(4-2 설계 a판 2.2, 2.2.1): 수는 줄 수로만 정하고, 짝지을 줄은 원문 짝을 먼저 고른다. */
class Plan4Test {
    static Plan4.R r(String k, String v, String d, int ymd) {
        return new Plan4.R(k, v, d, ymd);
    }

    static Map<String, List<Plan4.OEntry>> o(String kv, String... sortAndCday) {
        Map<String, List<Plan4.OEntry>> m = new HashMap<>();
        List<Plan4.OEntry> l = new ArrayList<>();
        for (int i = 0; i < sortAndCday.length; i += 2) {
            l.add(new Plan4.OEntry(sortAndCday[i], sortAndCday[i + 1], 1));
        }
        m.put(kv, l);
        return m;
    }

    static int[] none(int n) {
        int[] x = new int[n];
        java.util.Arrays.fill(x, -1);
        return x;
    }

    @Test
    void sameRowsPreferTheRawPartnerSoTheChangedRowIsLeftOver() {
        // 옛 줄 둘이 같은 (열쇠, 값)이고, 새 줄 하나는 옛 둘째의 원문 짝에서 나왔다
        List<Plan4.R> old = List.of(r("K", "V", "D", 0), r("K", "V", "D", 0));
        List<Plan4.R> fresh = List.of(r("K", "V", "D", 20250301));
        Plan4.Labels L = Plan4.classify(old, fresh, new int[] {-1, 0}, new boolean[2], Map.of(), 20261011);
        assertArrayEquals(new int[] {Plan4.OTHER, Plan4.SAME}, L.oc, "원문 짝이 먼저 짝지어지고, 원문 짝이 없는 첫째가 남는다");
        assertArrayEquals(new int[] {1}, L.np);
        // 원문 짝이 없으면 page·pos 차례로 첫째부터 짝짓는다(수는 같다)
        Plan4.Labels M = Plan4.classify(old, fresh, none(2), new boolean[2], Map.of(), 20261011);
        assertArrayEquals(new int[] {Plan4.SAME, Plan4.OTHER}, M.oc);
    }

    @Test
    void sameRowsWithoutRawPartnersPairEqualDerivedColumnsFirst() {
        List<Plan4.R> old = List.of(r("K", "V", "D1", 0), r("K", "V", "D2", 0));
        List<Plan4.R> fresh = List.of(r("K", "V", "D2", 1), r("K", "V", "D1", 1));
        Plan4.Labels L = Plan4.classify(old, fresh, none(2), new boolean[2], Map.of(), 20261011);
        assertArrayEquals(new int[] {1, 0}, L.op, "다듬은 칸이 같은 것끼리");
        assertEquals(0, L.derived);
        // 원문 짝은 다듬은 칸이 달라도 먼저다(그 차이가 '다듬은 칸 다름'으로 센다)
        Plan4.Labels M = Plan4.classify(old, fresh, new int[] {0, 1}, new boolean[2], Map.of(), 20261011);
        assertArrayEquals(new int[] {0, 1}, M.op);
        assertEquals(2, M.derived);
    }

    @Test
    void cancelsTakeTheRowWhoseRawBecameCancelledAndTheEarliestDayFirst() {
        List<Plan4.R> old = List.of(r("K", "V", "D", 0), r("K", "V", "D", 0), r("K", "V", "D", 0));
        Map<String, List<Plan4.OEntry>> newO = o("K\u0002V", "02026-10-01", "26.10.01", "02026-11-20", "26.11.20");
        Plan4.Labels L = Plan4.classify(old, List.of(), none(3), new boolean[] {false, false, true}, newO, 20261011);
        assertArrayEquals(new int[] {Plan4.CANCEL, Plan4.OTHER, Plan4.CANCEL}, L.oc, "원문이 해제된 셋째 먼저, 그다음 첫째");
        assertEquals("26.10.01", L.ocd[2], "이른 날부터 쓴다");
        assertEquals("26.11.20", L.ocd[0]);
        assertNull(L.ocd[1]);
        assertEquals(0, newO.get("K\u0002V").get(0).left);
        assertEquals(0, newO.get("K\u0002V").get(1).left);
    }

    @Test
    void cancelComesBeforeCorrectionAndOnlyMatchesTheSameValue() {
        // 같은 열쇠의 새 줄(값이 다름)이 있어도, 새로 생긴 O 줄이 그 (열쇠, 값)에 있으면 해제가 먼저다
        List<Plan4.R> old = List.of(r("K", "V1", "D", 0));
        List<Plan4.R> fresh = List.of(r("K", "V2", "D", 20250301));
        Plan4.Labels L = Plan4.classify(old, fresh, none(1), new boolean[1], o("K\u0002V1", "02026-11-01", "26.11.01"), 20261011);
        assertArrayEquals(new int[] {Plan4.CANCEL}, L.oc);
        assertArrayEquals(new int[] {Plan4.OTHER}, L.nc);
        // 값이 다른 O 줄과는 짝짓지 않는다 → 정정
        Plan4.Labels M = Plan4.classify(old, fresh, none(1), new boolean[1], o("K\u0002V9", "02026-11-01", "26.11.01"), 20261011);
        assertArrayEquals(new int[] {Plan4.FIX}, M.oc);
        assertArrayEquals(new int[] {Plan4.FIX}, M.nc);
    }

    @Test
    void correctionsPreferTheRawPartnerThenOrder() {
        List<Plan4.R> old = List.of(r("K", "V1", "D", 0), r("K", "V2", "D", 0));
        List<Plan4.R> fresh = List.of(r("K", "V3", "D", 1), r("K", "V4", "D", 1));
        Plan4.Labels L = Plan4.classify(old, fresh, new int[] {1, -1}, new boolean[2], Map.of(), 20261011);
        assertArrayEquals(new int[] {Plan4.FIX, Plan4.FIX}, L.oc);
        assertArrayEquals(new int[] {1, 0}, L.op);
    }

    @Test
    void lateReportsStartThirtyDaysBeforeTheFreezeDay() {
        List<Plan4.R> fresh = List.of(r("K1", "V", "D", 20261011), r("K2", "V", "D", 20261010), r("K3", "V", "D", 20261031));
        Plan4.Labels L = Plan4.classify(List.of(), fresh, new int[0], new boolean[0], Map.of(), 20261011);
        assertArrayEquals(new int[] {Plan4.LATE, Plan4.OTHER, Plan4.LATE}, L.nc);
    }

    @Test
    void cancelDaysAndWindowsAreRead() {
        assertEquals(LocalDate.of(2026, 11, 25), Plan4.cday("26.11.25"));
        assertEquals(LocalDate.of(2026, 1, 5), Plan4.cday(" 26.1.5 "));
        assertNull(Plan4.cday(""));
        assertNull(Plan4.cday("26.02.30"));
        assertNull(Plan4.cday("오늘"));
        assertEquals(36, Plan4.months("202311~202610").size());
        assertEquals(List.of("202512", "202601"), Plan4.months("202512~202601"));
        assertNull(Plan4.months("202311-202610"));
        assertEquals("0.1040", Plan4.pct(758, 729167, 4), "반올림(758 ÷ 729,167 = 0.103954…%)");
        assertEquals("100.00", Plan4.pct(1, 1, 2));
        assertEquals(20261011, Plan4.ymd(LocalDate.of(2026, 11, 10).minusDays(30)));
    }

    @Test
    void rowTagsAreExactlyTheRawTagsTheCleanerReads() throws IOException {
        // 상대 4-2 검토: 다듬기가 읽는 원문 칸이 바뀌면 ROW_TAGS도 함께 바꿔야 그 밖 갈래((가)·(라))가 맞는다.
        // Cleaner는 원문 칸을 get(f, "이름")과 NAME_FIELD로만 읽는다. cdealDay는 해제 줄에만 쓰여 ROW_TAGS에 넣지 않는다.
        String src = Files.readString(Path.of("src/main/java/com/zipinfo/data/clean/Cleaner.java"), StandardCharsets.UTF_8);
        Set<String> read = new TreeSet<>();
        Matcher m = Pattern.compile("get\\(f, \"([A-Za-z]+)\"\\)").matcher(src);
        int literal = 0;
        while (m.find()) {
            read.add(m.group(1));
            literal++;
        }
        int all = src.split("get\\(f, ", -1).length - 1;
        int byName = src.split("get\\(f, NAME_FIELD\\.get\\(", -1).length - 1;
        assertEquals(all, literal + byName, "원문 칸을 다른 꼴로 읽는 곳이 생기면 이 시험을 고친다");
        assertTrue(byName > 0);
        read.addAll(Cleaner.NAME_FIELD.values());
        assertTrue(read.remove("cdealDay"));
        assertEquals(read, new TreeSet<>(Plan4.ROW_TAGS));
    }

    @Test
    void theStopLineIsAboveOneInAThousandAndTheThirdMonthLineAboveOnePercent() {
        assertEquals(false, Plan4.overGate(1, 1000), "꼭 0.1%는 넘지 않는다");
        assertEquals(true, Plan4.overGate(1, 999));
        assertEquals(true, Plan4.overGate(758, 729167), "4단계 화면의 어림(0.1039…%)");
        assertEquals(false, Plan4.overGate(729, 729167));
        assertEquals(false, Plan4.overThird(175, 17500), "꼭 1%는 넘지 않는다");
        assertEquals(true, Plan4.overThird(176, 17500));
    }
}
