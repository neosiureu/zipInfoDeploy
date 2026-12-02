package com.zipinfo.data.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.Stop;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * OS 잠금(3단계 설계 b판 3.2·7절): 다른 JVM이 잡은 동안은 멈추고, 그 JVM을 죽이면(OOM·재부팅과 같다) 다음 명령이 잡는다.
 * 파일이 있는지만 보는 잠금이면 죽은 뒤에도 잠금이 남아 이 시험이 떨어진다.
 */
class LockTest {
    @TempDir
    Path tmp;

    static String readQuietly(Path p) {
        try {
            return java.nio.file.Files.readString(p, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            return "(stderr를 읽지 못함)";
        }
    }

    @Test
    void aLockHeldByAnotherJvmStopsUsAndIsFreedWhenItDies() throws Exception {
        Path root = tmp.resolve("root");
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");
        String java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
        // 잠금 클래스가 든 폴더 하나만 넘긴다(시험 클래스 경로 전체는 Windows 명령 줄에 길 수 있다)
        String cp = Path.of(RootLock.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        ProcessBuilder pb = new ProcessBuilder(java, "-cp", cp, "com.zipinfo.data.version.RootLock", root.toString());
        // 자식의 stderr는 따로 둔다. JAVA_TOOL_OPTIONS가 있는 곳에서는 JVM이 알림 줄을 먼저 낸다(상대 a판 묶음 검토 작은 것 1)
        Path err = tmp.resolve("child_stderr.txt");
        pb.redirectError(err.toFile());
        Process p = pb.start();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.US_ASCII));
            String line;
            do {
                line = r.readLine();
            } while (line != null && !line.equals("LOCKED"));
            assertEquals("LOCKED", line, () -> "자식 JVM이 잠금을 잡지 못했다: " + readQuietly(err));
            Stop s = assertThrows(Stop.class, () -> RootLock.take(root));
            assertTrue(s.getMessage().startsWith("다른 명령이 자료 뿌리를 쓰고 있다"));
        } finally {
            p.destroyForcibly();
            assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        }
        // 죽은 프로세스의 잠금은 OS가 푼다. Windows는 곧바로 풀지 않을 수 있다(LockFileEx 문서: 푸는 데 걸리는 시간은
        // 시스템 자원에 달렸다. 3단계 b판 PC 시험에서 죽인 직후 잡기가 한 번 거절됐다). 30초까지 0.1초마다 다시 잡아 본다.
        // 리눅스에서는 첫 번째에 잡힌다. 파일이 있는지만 보는 잠금이면 끝내 못 잡아 떨어진다.
        RootLock l = null;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (l == null) {
            try {
                l = RootLock.take(root);
            } catch (Stop e) {
                assertTrue(System.nanoTime() < end, "자식 JVM이 죽은 뒤 30초가 지나도 잠금이 풀리지 않았다");
                Thread.sleep(100);
            }
        }
        l.close();
    }
}
