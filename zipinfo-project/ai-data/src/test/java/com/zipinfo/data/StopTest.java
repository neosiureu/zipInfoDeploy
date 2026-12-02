package com.zipinfo.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 멈춰야 하는 입력(설계 b판 4.3). fixture/stops/cases.tsv에 갈래마다 자바가 낼 멈춤 글의 조각과 파이썬의 끝(prep build, clean_ref)이 있다.
 * 파이썬도 멈추는 갈래 일곱, 해제 줄의 계약 달(prep build는 지나가고 clean_ref는 멈춤), 자바가 더 엄격한 갈래 둘(DOCTYPE, ISO-8859-1)이다.
 * 자바는 모두 멈추고, 결과 폴더도 .part 폴더도 남기지 않는다.
 */
class StopTest {
    @Test
    void everyStopCaseStopsAndLeavesNothing(@TempDir Path tmp) throws Exception {
        Path stops = FixtureTest.FIXTURE.resolve("stops");
        List<String> lines = Files.readAllLines(stops.resolve("cases.tsv"), StandardCharsets.UTF_8);
        assertEquals("갈래\t자바 멈춤 글\tprep build\tclean_ref", lines.get(0));
        assertEquals(11, lines.size());
        for (String line : lines.subList(1, lines.size())) {
            String[] f = line.split("\t", -1);
            Path out = tmp.resolve(f[0]);
            String screen = FixtureTest.run(FixtureTest.buildArgs(stops.resolve(f[0]), FixtureTest.REAL_HISTORY, out), 1);
            assertTrue(screen.startsWith("멈춤: ") && screen.contains(f[1]), f[0] + ": " + screen);
            assertFalse(Files.exists(out), f[0]);
            assertFalse(Files.exists(tmp.resolve(f[0] + ".part")), f[0]);
        }
        assertTrue(String.join("\n", lines).contains("cancel_month\t해제 줄의 계약 달\t통과\tCancelMonth"),
                "해제 줄의 계약 달은 prep build에 없는 멈춤이다");
    }

    /** 남은 .part는 지우라고 하고, 폴더 이름 바꾸기·지우기는 잠깐의 거절(Windows의 다른 프로그램)만 다시 한다. */
    @Test
    void leftoverPartAndRetries(@TempDir Path tmp) throws Exception {
        Path b = FixtureTest.FIXTURE.resolve("b");
        Files.createDirectory(tmp.resolve("out.part"));
        String screen = FixtureTest.run(FixtureTest.buildArgs(b, b.resolve("history.csv"), tmp.resolve("out")), 1);
        assertTrue(screen.startsWith("멈춤: 앞서 멈춘 build의 out.part 폴더가 남아 있다"), screen);
        int[] n = {0};
        Main.retry(() -> {
            if (++n[0] < 3) {
                throw new AccessDeniedException("x");
            }
        });
        assertEquals(3, n[0]);
        n[0] = 0;
        assertThrows(NoSuchFileException.class, () -> Main.retry(() -> {
            n[0]++;
            throw new NoSuchFileException("x");
        }));
        assertEquals(1, n[0]);
    }
}
