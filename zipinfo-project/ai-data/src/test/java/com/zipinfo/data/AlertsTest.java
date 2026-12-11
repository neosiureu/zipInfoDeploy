package com.zipinfo.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.fetch.TestClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 알림 줄 alerts.tsv(7-0 설계 d판 4절, 시험 A1). */
class AlertsTest {
    @TempDir
    Path tmp;

    @Test
    void linesAreAppendedWithKstSecondsAndCleanedText() throws Exception {
        TestClock clock = TestClock.kst3am();
        Path root = tmp.resolve("root");
        assertEquals(List.of(), Alerts.read(root), "파일이 없으면 빈 목록");
        Alerts.append(root, clock, "make", "REPAIRED", "앞\t뒤\r\n다음 줄");
        clock.advance(Duration.ofSeconds(61));
        Alerts.append(root, clock, "service", "JUSO_KEY", " 키 ");
        assertEquals("2026-12-03T03:00:00\tmake\tREPAIRED\t앞 뒤 다음 줄\n2026-12-03T03:01:01\tservice\tJUSO_KEY\t키\n",
                Files.readString(Alerts.file(root), StandardCharsets.UTF_8));
        assertEquals(List.of(List.of("2026-12-03T03:00:00", "make", "REPAIRED", "앞 뒤 다음 줄"),
                List.of("2026-12-03T03:01:01", "service", "JUSO_KEY", "키")), Alerts.read(root));
    }

    @Test
    void aNewLineStandsApartFromABrokenTailAndReadersDropBadLines() throws Exception {
        TestClock clock = TestClock.kst3am();
        Path root = tmp.resolve("root");
        Alerts.append(root, clock, "make", "REPAIRED", "하나");
        // 앞 줄이 쓰다 깨진 채 남음(줄바꿈 없음)
        Files.writeString(Alerts.file(root), "2026-12-03T03:00:00\tservice\tPAU", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        Alerts.append(root, clock, "service", "PAUSED", "둘");
        String text = Files.readString(Alerts.file(root), StandardCharsets.UTF_8);
        assertTrue(text.endsWith("\tPAU\n2026-12-03T03:00:00\tservice\tPAUSED\t둘\n"), text);
        // 칸 수가 틀린 줄, 시각이 빈 줄, 줄바꿈 없는 꼬리(칸 셋에서 끊김)
        Files.writeString(Alerts.file(root), "a\tb\tc\td\te\n\t\t\t\n2026-12-03T03:00:00\tmake\tHIST", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);
        assertEquals(List.of(List.of("2026-12-03T03:00:00", "make", "REPAIRED", "하나"),
                List.of("2026-12-03T03:00:00", "service", "PAUSED", "둘")), Alerts.read(root));
        // 깨진 꼬리 뒤에 또 쓰면 그 줄도 따로 선다(깨진 꼬리는 칸이 셋이라 버린다).
        // 글 칸 안에서 끊긴 꼬리는 칸이 넷이라 짧은 글로 읽힌다: 알림이 하나 더 보일 뿐 다른 줄을 흐리지 않는다.
        Alerts.append(root, clock, "make", "HISTORY", "셋");
        assertEquals(3, Alerts.read(root).size());
        assertEquals(List.of("2026-12-03T03:00:00", "make", "HISTORY", "셋"), Alerts.read(root).get(2));
    }
}
