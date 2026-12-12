package com.zipinfo.service.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 기록(7-1 설계 g판 4.8): 자리, 같은 일 ID는 새로 만들지 않음, 30일 지우기(날짜 꼴이 아닌 것은 건드리지 않음). */
class RunLogTest {
    @Test
    void placeAndPrune(@TempDir Path root) throws Exception {
        LocalDate today = LocalDate.parse("2026-12-12");
        Path f = RunLog.file(root, today, "job-1");
        assertEquals(root.resolve("service/runs/2026-12-12/job-1.jsonl"), f);
        try (RunLog log = RunLog.create(f, Clock.systemUTC())) {
            log.write(Map.of("type", "x"));
        }
        assertThrows(FileAlreadyExistsException.class, () -> RunLog.create(f, Clock.systemUTC()));
        for (String d : new String[] {"2026-11-12", "2026-11-11", "2026-10-01"}) {
            try (RunLog log = RunLog.create(RunLog.file(root, LocalDate.parse(d), "j"), Clock.systemUTC())) {
                log.write(Map.of("type", "x"));
            }
        }
        Files.createDirectories(RunLog.dir(root).resolve("notes"));
        assertEquals(2, RunLog.prune(root, today, RunLog.KEEP_DAYS));
        assertTrue(Files.exists(RunLog.dir(root).resolve("2026-11-12")), "30일째는 남긴다");
        assertFalse(Files.exists(RunLog.dir(root).resolve("2026-11-11")));
        assertTrue(Files.exists(RunLog.dir(root).resolve("notes")), "날짜 꼴이 아닌 것은 건드리지 않는다");
        assertTrue(Files.exists(f));
    }
}
