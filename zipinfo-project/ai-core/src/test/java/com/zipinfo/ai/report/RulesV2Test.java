package com.zipinfo.ai.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 순서 11d 검사기 v2의 글 규칙 둘(잠정 기간 말 Checker.periodOk, 방향 자리 뒤 갈래 Checker.afterKind)을 파이썬 채점(prep numerals, ver=2)과
 * 같은 예문 묶음으로 시험한다. 묶음의 v1 칸은 파이썬만 본다.
 * <ul>
 * <li>experiment/prep/tests/data/rules_v2.json: 재생 창(잠정 두 달)</li>
 * <li>experiment/prep/tests/data/rules_v2_prov3.json(자바 묶음): 묶음의 window 칸(202312~202611 3, 잠정 세 달). prov_claim도 댄다.</li>
 * </ul>
 */
class RulesV2Test {
    static final ObjectMapper M = new ObjectMapper();
    static final Path SET = Path.of("..", "..", "experiment", "prep", "tests", "data", "rules_v2.json");
    static final Path SET_PROV3 = Path.of("..", "..", "experiment", "prep", "tests", "data", "rules_v2_prov3.json");

    @Test
    void everyCaseGivesTheSameAnswerAsPython() throws Exception {
        assertEquals(39, check(SET, DataFiles.WINDOW_V1));
    }

    @Test
    void theThreeMonthWindowGivesTheSameAnswerAsPython() throws Exception {
        JsonNode doc = M.readTree(Files.readString(SET_PROV3));
        Matcher m = Pattern.compile("([0-9]{6})~([0-9]{6}) ([0-9]+)").matcher(doc.get("window").asText());
        assertTrue(m.matches());
        Window w = new Window(m.group(1), m.group(2), Integer.parseInt(m.group(3)));
        assertEquals(new Window("202312", "202611", 3), w);
        assertEquals(18, check(SET_PROV3, w));
    }

    /** 묶음의 예문마다 기간 말·수사·방향 자리 뒤 갈래(와 있으면 prov_claim)를 대 보고, 예문 수를 돌려준다. */
    static int check(Path set, Window window) throws Exception {
        assertTrue(Files.exists(set), "예문 묶음이 없다: " + set.toAbsolutePath());
        JsonNode doc = M.readTree(Files.readString(set));
        int n = 0;
        for (JsonNode c : doc.get("cases")) {
            String name = c.get("name").asText();
            String text = c.get("text").asText();
            Set<Integer> lengths = new HashSet<>();
            boolean anyProv = false;
            for (JsonNode s : c.get("stat_claims")) {
                String a = s.path("start_month").asText(null);
                String b = s.path("end_month").asText(null);
                Integer m = NumeralsV1.monthsOf(a, b);
                if (m != null) {
                    lengths.add(m);
                }
                if (a != null && b != null) {
                    anyProv |= window.provisional(a, b);
                }
            }
            String blanked = KoText.PLACEHOLDER.matcher(text).replaceAll(" ");
            List<List<Object>> periods = new ArrayList<>();
            int numerals = 0;
            for (NumeralsV1.Hit h : NumeralsV1.scan(blanked)) {
                if (!h.period()) {
                    numerals++;
                } else {
                    List<Object> p = new ArrayList<>();
                    p.add(h.months());
                    p.add(Checker.periodOk(h, blanked, lengths, anyProv, window.provMonths()));
                    periods.add(p);
                }
            }
            Map<String, Integer> after = new HashMap<>();
            Matcher pm = KoText.PLACEHOLDER.matcher(text);
            while (pm.find()) {
                if (pm.group(2) != null) {
                    after.merge(Checker.afterKind(text.substring(pm.end())), 1, Integer::sum);
                }
            }
            JsonNode w = c.get("want");
            List<List<Object>> want = new ArrayList<>();
            for (JsonNode p : w.get("periods")) {
                List<Object> x = new ArrayList<>();
                x.add(p.get(0).isNull() ? null : p.get(0).asInt());
                x.add(p.get(1).asBoolean());
                want.add(x);
            }
            Map<String, Integer> wantAfter = new HashMap<>();
            w.get("after").properties().forEach(e -> wantAfter.put(e.getKey(), e.getValue().asInt()));
            assertEquals(want, periods, name);
            assertEquals(w.get("numerals").asInt(), numerals, name);
            assertEquals(wantAfter, after, name);
            if (w.has("prov_claim")) {
                assertEquals(w.get("prov_claim").asBoolean(), anyProv, name);
            }
            n++;
        }
        return n;
    }
}
