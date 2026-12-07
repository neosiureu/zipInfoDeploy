package com.zipinfo.ai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.tools.Tools;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 실제 자료 층 1-②: 창 값. 지운 상수(Tools.FIRST_MONTH·LAST_MONTH, Checker.PROV_FROM·PROV_TO, History.WIN_START·WIN_END)가 하던 셈과
 * 재생 창(DataFiles.WINDOW_V1)의 셈이 같은지 본다. 옛 식은 8820241의 글자 그대로 이 시험에 적었다.
 */
class WindowTest {
    /** 8820241의 상수. */
    static final String OLD_FIRST = "202311";
    static final String OLD_LAST = "202610";
    static final String OLD_PROV_FROM = "202609";
    static final String OLD_PROV_TO = "202610";
    static final String OLD_WIN_START = "20231101";
    static final String OLD_WIN_END = "20261031";
    static final Path HISTORY = Path.of("..", "..", "experiment", "frozen", "codego", "codego_history_v1.csv");

    static String sha256(String s) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void theReplayWindowGivesTheOldValues() {
        Window w = DataFiles.WINDOW_V1;
        assertEquals(List.of(OLD_FIRST, OLD_LAST, OLD_PROV_FROM, OLD_PROV_TO), List.of(w.first(), w.last(), w.provFrom(), w.provTo()));
        assertEquals(List.of(OLD_WIN_START, OLD_WIN_END), List.of(w.historyStart(), w.historyEnd()));
        assertEquals(36, Tools.months(w.first(), w.last()).size());
        assertEquals(2, w.provMonths());
    }

    @Test
    void badWindowsAreRefused() {
        String[][] bad = {{null, "202610"}, {"202311", null}, {"2023-11", "202610"}, {"202311", "202613"}, {"202300", "202610"}, {"20231", "202610"},
                {"202610", "202609"}, {"202610", "202610"}};
        for (String[] b : bad) {
            assertThrows(IllegalArgumentException.class, () -> new Window(b[0], b[1], 2), b[0] + "~" + b[1]);
        }
        assertEquals("202609", new Window("202609", "202610", 2).provFrom());
    }

    /** 자바 묶음: 잠정 길이는 창마다의 값이다(기본값 없음). 1 이상, 창의 달 수 이하. */
    @Test
    void theProvisionalLengthIsPerWindow() {
        Window v2 = new Window("202312", "202611", 3);
        assertEquals(List.of("202609", "202611"), List.of(v2.provFrom(), v2.provTo()));
        assertTrue(v2.provisional("202609", "202609") && v2.provisional("202610", "202610") && !v2.provisional("202601", "202608"));
        assertEquals("202611", new Window("202312", "202611", 1).provFrom());
        assertEquals("202312", new Window("202312", "202611", 36).provFrom());
        assertEquals("202611", new Window("202611", "202611", 1).provFrom(), "한 달 창");
        for (int n : new int[] {0, -1, 37}) {
            assertThrows(IllegalArgumentException.class, () -> new Window("202312", "202611", n), String.valueOf(n));
        }
        assertTrue(!new Window("202312", "202611", 3).equals(new Window("202312", "202611", 2)), "길이가 다르면 다른 창이다");
    }

    @Test
    void derivedValuesAcrossYearsAndFebruary() {
        assertEquals("202612", new Window("202601", "202701", 2).provFrom());
        assertEquals("20240229", new Window("202301", "202402", 2).historyEnd());
        assertEquals("20230228", new Window("202201", "202302", 2).historyEnd());
        assertEquals("20260430", new Window("202311", "202604", 2).historyEnd());
        assertEquals("20201231", new Window("202001", "202012", 2).historyEnd());
        assertEquals("20200101", new Window("202001", "202012", 2).historyStart());
    }

    @Test
    void coversAndProvisionalMatchTheOldRulesOverAWideRange() {
        Window w = DataFiles.WINDOW_V1;
        List<String> months = Tools.months("202201", "202712");
        assertEquals(72, months.size());
        int covered = 0;
        int prov = 0;
        for (String m : months) {
            // 옛 Tools 189·ReflexRule 58: m < FIRST_MONTH || m > LAST_MONTH 이면 창 밖
            boolean old = !(m.compareTo(OLD_FIRST) < 0 || m.compareTo(OLD_LAST) > 0);
            assertEquals(old, w.covers(m), m);
            covered += old ? 1 : 0;
            for (String e : months) {
                // 옛 Checker.prov: start ≤ PROV_TO && end ≥ PROV_FROM (start > end인 쌍까지 모두 댄다)
                boolean oldProv = m.compareTo(OLD_PROV_TO) <= 0 && e.compareTo(OLD_PROV_FROM) >= 0;
                assertEquals(oldProv, w.provisional(m, e), m + "~" + e);
                prov += oldProv ? 1 : 0;
            }
        }
        assertEquals(36, covered);
        assertTrue(prov > 0 && prov < months.size() * months.size());
    }

    /** 얼린 이력 파일로 셈한 두 값. 8820241의 History.load(csv)로 센 값을 박았다(상대 1-② a판 검토 4). */
    @Test
    void theFrozenHistoryGivesTheOldEngineValues() throws IOException {
        History h = History.load(HISTORY, DataFiles.WINDOW_V1);
        List<String> names = new ArrayList<>(h.names());
        Collections.sort(names);
        assertEquals(577, names.size());
        assertEquals("9419A65630E835B27CBE36BC2B611824D8F9E80A8C287AEC727655537EB0773C", sha256(String.join("\n", names) + "\n"));
        Map<String, String> sgg = new HashMap<>();
        List<String[]> rows = new ArrayList<>();
        Csv.read(HISTORY, History.HEADER, r -> {
            if (r.get(0).endsWith("00000")) {
                sgg.put(r.get(0).substring(0, 5), r.get(1));
            } else {
                rows.add(new String[] {r.get(0), r.get(1)});
            }
        });
        StringBuilder q = new StringBuilder();
        int dong = 0;
        int ri = 0;
        for (String[] r : rows) {
            String s5 = r[0].substring(0, 5);
            String path = r[1].substring(sgg.get(s5).length() + 1);
            boolean d = h.hasDong(s5, path);
            boolean u = h.hasRiUnder(s5, path);
            dong += d ? 1 : 0;
            ri += u ? 1 : 0;
            q.append(s5).append('\t').append(path).append('\t').append(d).append('\t').append(u).append('\n');
        }
        assertEquals(List.of(1397, 1174, 42), List.of(rows.size(), dong, ri));
        assertEquals("D301C9F6FBA17FC0567851E40A3ACF9AD51E129D56863E5ED18CBF8BB6F607B9", sha256(q.toString()));
    }

    /**
     * 얼린 이력 파일에는 창 두 끝에서 122일 안쪽의 날짜가 없다(가장 가까운 것이 2026-07-01). 그래서 끝 날짜가 조금 틀어져도 위 값은 같게 나온다.
     * 끝 앞뒤의 날마다 생긴 날·없어진 날을 넣은 가짜 이력으로 옛 식(History 41줄)과 댄다.
     */
    @Test
    void historyWindowEdgesMatchTheOldRuleDayByDay(@TempDir Path dir) throws IOException {
        DateTimeFormatter f = DateTimeFormatter.BASIC_ISO_DATE;
        List<String> days = new ArrayList<>();
        for (LocalDate d = LocalDate.of(2023, 10, 25); !d.isAfter(LocalDate.of(2023, 11, 7)); d = d.plusDays(1)) {
            days.add(d.format(f));
        }
        for (LocalDate d = LocalDate.of(2026, 10, 25); !d.isAfter(LocalDate.of(2026, 11, 7)); d = d.plusDays(1)) {
            days.add(d.format(f));
        }
        List<String> lines = new ArrayList<>();
        lines.add(String.join(",", History.HEADER));
        lines.add("4159000000,경기도 화성시,,,현존,4100000000,41_590");
        List<String[]> want = new ArrayList<>();
        int n = 0;
        for (String day : days) {
            for (boolean created : new boolean[] {true, false}) {
                n++;
                String code = String.format("41590%05d", n);
                String path = "가" + n + "동";
                String c = created ? day : "";
                String a = created ? "" : day;
                lines.add(code + ",경기도 화성시 " + path + "," + c + "," + a + ",현존,4159000000,41_590");
                boolean old = (c.isEmpty() || c.compareTo(OLD_WIN_END) <= 0) && (a.isEmpty() || a.compareTo(OLD_WIN_START) > 0);
                want.add(new String[] {path, Boolean.toString(old)});
            }
        }
        Path csv = dir.resolve("history.csv");
        Files.write(csv, lines, StandardCharsets.UTF_8);
        History h = History.load(csv, DataFiles.WINDOW_V1);
        int in = 0;
        for (String[] x : want) {
            assertEquals(Boolean.parseBoolean(x[1]), h.hasDong("41590", x[0]), x[0]);
            in += Boolean.parseBoolean(x[1]) ? 1 : 0;
        }
        // 생긴 날: 2026-10-31까지 들고 11-01부터 빠진다. 없어진 날: 2023-11-01까지는 빠지고 11-02부터 든다.
        assertEquals(56, want.size());
        assertEquals(28 - 7 + 28 - 8, in);
    }
}
