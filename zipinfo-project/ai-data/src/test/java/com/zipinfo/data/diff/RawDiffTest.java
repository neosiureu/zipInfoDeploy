package com.zipinfo.data.diff;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 원문 항목 짝짓기(4단계 설계 a판 3.2). */
class RawDiffTest {
    /** 실제 매매 항목을 닮은 합성 항목(값은 지어낸 것). */
    static Map<String, String> trade(String day, String floor, String amount) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("dealAmount", amount);
        m.put("cdealType", "");
        m.put("cdealDay", "");
        m.put("excluUseAr", "84.97");
        m.put("dealYear", "2026");
        m.put("dealMonth", "10");
        m.put("dealDay", day);
        m.put("floor", floor);
        m.put("jibun", "12-3");
        m.put("aptNm", "합성apt");
        m.put("rgstDate", "");
        return m;
    }

    static Map<String, String> with(Map<String, String> m, String... kv) {
        Map<String, String> c = new LinkedHashMap<>(m);
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] == null) {
                c.remove(kv[i]);
            } else {
                c.put(kv[i], kv[i + 1]);
            }
        }
        return c;
    }

    static List<String> pairs(RawDiff.Match m) {
        List<String> out = new ArrayList<>();
        for (int[] p : m.pairs()) {
            out.add(p[0] + "-" + p[1]);
        }
        return out;
    }

    @Test
    void sameItemsAreCountedWithTheirMultiplicityAndFieldOrderDoesNotMatter() {
        Map<String, String> e = trade("5", "3", "12,345");
        Map<String, String> f = trade("6", "4", "23,456");
        Map<String, String> fReordered = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(f.keySet());
        java.util.Collections.reverse(keys);
        for (String k : keys) {
            fReordered.put(k, f.get(k));
        }
        RawDiff.Match m = RawDiff.match(List.of(e, e, f), List.of(e, fReordered, fReordered), RawDiff.PAIR_LIMIT);
        assertEquals(2, m.same(), "E 하나, F 하나가 같다(칸 차례는 보지 않는다)");
        assertTrue(m.pairs().isEmpty());
        assertEquals(List.of(1), m.onlyOld(), "두 번째 E는 옛에만");
        assertEquals(List.of(2), m.onlyNew(), "두 번째 F는 새에만");
        assertArrayEquals(new int[] {0, -1, 1}, m.partnerA(), "같은 것끼리도 짝을 남긴다(앞의 것부터)");
        assertArrayEquals(new int[] {0, 2, -1}, m.partnerB());
    }

    @Test
    void oneOrTwoChangedFieldsPairAndThreeDoNot() {
        Map<String, String> a = trade("5", "3", "12,345");
        Map<String, String> b = trade("6", "4", "23,456");
        Map<String, String> c = trade("7", "5", "34,567");
        Map<String, String> d = trade("8", "6", "45,678");
        // a: 등기일 채움(칸 하나), b: 해제(칸 둘), c: 칸 셋 바뀜, d: rgstDate 칸이 새로 생김(없던 칸)
        Map<String, String> dOld = with(d, "rgstDate", null);
        List<Map<String, String>> old = List.of(a, b, c, dOld);
        List<Map<String, String>> fresh = List.of(with(a, "rgstDate", "26.11.25"), with(b, "cdealType", "O", "cdealDay", "26.11.20"),
                with(c, "dealDay", "17", "floor", "15", "dealAmount", "99,999"), d);
        RawDiff.Match m = RawDiff.match(old, fresh, RawDiff.PAIR_LIMIT);
        assertEquals(0, m.same());
        assertEquals(List.of("0-0", "3-3", "1-1"), pairs(m), "칸 하나짜리(a, d)를 먼저, 칸 둘짜리(b)를 그다음에 짝짓는다");
        assertEquals(List.of(2), m.onlyOld());
        assertEquals(List.of(2), m.onlyNew());
        // 가르기(4-2)에 쓰는 짝: 같음·칸 하나·칸 둘 모두 서로를 가리키고, 짝 없는 것은 -1
        assertArrayEquals(new int[] {0, 1, -1, 3}, m.partnerA());
        assertArrayEquals(new int[] {0, 1, -1, 3}, m.partnerB());
        assertEquals(List.of("rgstDate"), RawDiff.changedTags(a, fresh.get(0)));
        assertEquals(List.of("cdealDay", "cdealType"), RawDiff.changedTags(b, fresh.get(1)));
        assertEquals(List.of("rgstDate"), RawDiff.changedTags(dOld, d), "없던 칸이 생긴 것도 바뀐 칸이다");
        assertEquals(1, RawDiff.differ(Map.of("cdealType", ""), Map.of(), 2), "빈 글과 칸 없음은 다르다");
    }

    @Test
    void theEarliestMatchingNewItemWinsAndOneFieldBeatsTwo() {
        Map<String, String> a = trade("5", "3", "12,345");
        // 새 항목 0은 a와 칸 둘이 다르고, 1은 a와 floor 하나, 2는 a와 dealAmount 하나가 다르다(이름 차례로는 dealAmount가 앞).
        List<Map<String, String>> fresh = List.of(with(a, "floor", "9", "dealDay", "9"), with(a, "floor", "4"),
                with(a, "dealAmount", "12,346"));
        RawDiff.Match m = RawDiff.match(List.of(a), fresh, RawDiff.PAIR_LIMIT);
        assertEquals(List.of("0-1"), pairs(m), "칸 하나만 다른 것 가운데 앞의 것(칸 이름 차례가 아니다)");
        assertEquals(List.of(0, 2), m.onlyNew());
    }

    @Test
    void twoFieldPairingIsSkippedAndCountedWhenTheLeftoversAreTooMany() {
        Map<String, String> a = trade("5", "3", "12,345");
        Map<String, String> b = trade("6", "4", "23,456");
        List<Map<String, String>> old = List.of(a, b);
        List<Map<String, String>> fresh = List.of(with(a, "cdealType", "O", "cdealDay", "26.11.20"),
                with(b, "cdealType", "O", "cdealDay", "26.11.21"));
        RawDiff.Match full = RawDiff.match(old, fresh, RawDiff.PAIR_LIMIT);
        assertEquals(List.of("0-0", "1-1"), pairs(full));
        assertFalse(full.skipped());
        RawDiff.Match capped = RawDiff.match(old, fresh, 3);
        assertTrue(capped.skipped(), "남은 2×2=4가 3보다 크다");
        assertTrue(capped.pairs().isEmpty());
        assertEquals(List.of(0, 1), capped.onlyOld());
        assertEquals(List.of(0, 1), capped.onlyNew());
    }
}
