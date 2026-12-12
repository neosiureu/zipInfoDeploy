package com.zipinfo.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * 시험 B3(7-1 설계 g판 3·7절): 일꾼 잠금 파일의 runtimeClasspath 판이 하네스 잠금 파일과 같다.
 * 그래야 운영에서 엔진이 도는 라이브러리 판이 5-4에서 잰 것과 같다. 검증 파일(verification-metadata.xml)도 ai-core 사본과 바이트로 같아야 한다.
 */
class LockTest {

    static Set<String> runtime(Path lockfile) throws Exception {
        Set<String> out = new TreeSet<>();
        for (String line : Files.readAllLines(lockfile, StandardCharsets.UTF_8)) {
            if (line.startsWith("#") || !line.contains("=")) {
                continue;
            }
            String[] kv = line.split("=", 2);
            if (List.of(kv[1].split(",")).contains("runtimeClasspath")) {
                out.add(kv[0]);
            }
        }
        return out;
    }

    @Test
    void runtimeSameAsHarness() throws Exception {
        Set<String> mine = runtime(Path.of("gradle.lockfile"));
        Set<String> harness = runtime(Frozen.EXP.resolve("harness/gradle.lockfile"));
        assertTrue(!mine.isEmpty());
        assertEquals(harness, mine, "runtimeClasspath의 판");
        assertEquals(-1L, Files.mismatch(Path.of("gradle/verification-metadata.xml"),
                Path.of("../ai-core/gradle/verification-metadata.xml")), "검증 파일이 ai-core 사본");
        System.out.println("B3 runtimeClasspath " + mine.size() + "개가 하네스 잠금 파일과 같음, 검증 파일은 ai-core와 같음");
    }
}
