package com.zipinfo.service.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 시험 C1의 돈 파일 쪽: 잘린 줄이 다음 줄을 먹지 않고, 파일에 쓰지 못해도 상한 셈에는 든다. */
class SpendTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-12-12T03:00:00Z"), ZoneOffset.UTC);

    @Test
    void cutLineDoesNotSwallowNextLine(@TempDir Path root) throws Exception {
        Spend s = new Spend(root, clock, BigDecimal.ONE);
        s.add("a", new BigDecimal("0.01"));
        Path f = Spend.file(root, s.day());
        // 전원이 나가 줄 끝 없이 잘린 줄
        Files.writeString(f, "2026-12-12T03:00:01Z\tb", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        Spend again = new Spend(root, clock, BigDecimal.ONE);
        assertEquals(0, new BigDecimal("0.01").compareTo(again.today()), "잘린 줄은 건너뛴다");
        again.add("c", new BigDecimal("0.02"));
        assertEquals(0, new BigDecimal("0.03").compareTo(new Spend(root, clock, BigDecimal.ONE).today()), "다음 줄은 잘린 줄과 붙지 않는다");
        System.out.println("C1 돈 파일: 잘린 줄은 건너뛰고 다음 줄은 센다");
    }

    @Test
    void costCountsEvenIfFileCannotBeWritten(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("service"));
        Files.writeString(root.resolve("service").resolve("spend"), "폴더 자리에 파일", StandardCharsets.UTF_8);
        Spend s = new Spend(root, clock, BigDecimal.ONE);
        assertThrows(IOException.class, () -> s.add("d", new BigDecimal("0.5")));
        assertEquals(0, new BigDecimal("0.5").compareTo(s.today()), "쓰지 못해도 메모리 합에는 든다");
        assertTrue(s.room(32), "0.5 + 0.015 × 33 = 0.995");
        assertFalse(s.room(33), "0.5 + 0.015 × 34 = 1.01");
        System.out.println("C1 돈 파일: 쓰지 못한 돈도 이 프로세스의 상한 셈에 든다");
    }
}
