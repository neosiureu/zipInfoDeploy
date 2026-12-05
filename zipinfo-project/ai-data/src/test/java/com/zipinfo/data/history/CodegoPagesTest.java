package com.zipinfo.data.history;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** code.go.kr 쪽 읽기(5단계 d판 4절): 파이썬 codego.py와 같은 표를 바이트까지 같게 뽑는다. */
class CodegoPagesTest {
    static final Path FROZEN = Path.of("../../experiment/frozen/codego");

    @TempDir
    Path tmp;

    static List<Path> pages() throws IOException {
        try (Stream<Path> s = Files.list(FROZEN)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".html")).sorted().toList();
        }
    }

    @Test
    void theFrozenPagesGiveTheFrozenHistoryByteForByte() throws IOException {
        assertEquals(24, pages().size());
        byte[] want = Files.readAllBytes(FROZEN.resolve("codego_history_v1.csv"));
        assertArrayEquals(want, CodegoPages.csv(CodegoPages.build(FROZEN)), "가장 센 시험: 얼린 24쪽 → 얼린 이력 표");
    }

    /** 얼린 쪽 하나를 바꿔 읽는다. */
    String page(int i) throws IOException {
        return Files.readString(pages().get(i), StandardCharsets.UTF_8);
    }

    @Test
    void aBrokenPageStopsWithoutCodesInTheMessage() throws IOException {
        String p = page(0);
        CodegoPages.Page ok = CodegoPages.parse("x", p);
        assertTrue(ok.rows().size() > 0);
        assertEquals(ok.total(), ok.rows().size());
        // 총 건수가 없음, cnt가 다름, 쪽 넘김, 조회 조건이 전체가 아님, 줄 하나가 빠짐(코드 칸 수와 다름)
        List<String> broken = List.of(
                p.replaceFirst("총 <strong>", "총 <b>"),
                p.replaceFirst("var cnt\\s*=\\s*(\\d+);", "var cnt = 9999;"),
                p.replaceFirst("paging-item([^']*)'>1<", "paging-item$1'>1<</a> paging-item'>2<"),
                p.replaceFirst("name=\"disuseAt\" value=\"ALL\" checked", "name=\"disuseAt\" value=\"0\" checked"),
                p.replaceFirst("<td class=\"table_center01\">", "<td class=\"table_center02\">"));
        for (String b : broken) {
            CodegoPages.PageError e = assertThrows(CodegoPages.PageError.class, () -> CodegoPages.parse("x", b));
            assertFalse(Pattern.compile("[0-9]{5}").matcher(e.getMessage().replace("9999", "")).find(), e.getMessage());
        }
        // 이름 칸에 알 수 없는 글자
        String amp = p.replaceFirst("<td class=\"table_center01\">([^<&]*)</td>", "<td class=\"table_center01\">$1 &amp; x</td>");
        assertThrows(CodegoPages.PageError.class, () -> CodegoPages.parse("x", amp));
    }

    @Test
    void aCodeThatDiffersBetweenTwoPagesStops() throws IOException {
        Path d = tmp.resolve("pages");
        Files.createDirectories(d);
        for (Path p : pages()) {
            Files.copy(p, d.resolve(p.getFileName()));
        }
        assertArrayEquals(Files.readAllBytes(FROZEN.resolve("codego_history_v1.csv")), CodegoPages.csv(CodegoPages.build(d)));
        // 같은 코드가 여러 쪽에 나오는 쪽(시도 통째 쪽)에서 한 줄의 생성일을 바꾼다
        Path all = null;
        for (Path p : pages()) {
            if (p.getFileName().toString().endsWith("_all.html")) {
                all = d.resolve(p.getFileName());
            }
        }
        assertTrue(all != null);
        String t = Files.readString(all, StandardCharsets.UTF_8);
        String changed = t.replaceFirst("(<td class=\"table_center01_11\">)(\\d{4})(\\d{4})(</td>)", "$1" + "1999" + "$3$4");
        assertFalse(changed.equals(t));
        Files.writeString(all, changed, StandardCharsets.UTF_8);
        // 한 쪽에만 나오는 코드면 표만 달라지고, 두 쪽에 나오는 코드면 멈춘다. 어느 쪽이든 얼린 표와 같지 않다.
        boolean differs;
        try {
            differs = !java.util.Arrays.equals(Files.readAllBytes(FROZEN.resolve("codego_history_v1.csv")),
                    CodegoPages.csv(CodegoPages.build(d)));
        } catch (CodegoPages.PageError e) {
            differs = true;
        }
        assertTrue(differs);
    }
}
