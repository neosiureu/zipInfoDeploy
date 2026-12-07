package com.zipinfo.data.version;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.replay.ReplayBuild;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * freeze(실제 자료 층 5-3 설계 c판 5절): 판 하나를 prep/out/v2/에 바이트 그대로 얼리고, 창 파일(창과 잠정 길이)과 해시 목록을 쓴다.
 * 줄인 판은 풀어서 쓰고 판 폴더는 고치지 않는다. 이미 있으면 멈추고, 남은 .part는 지우고 새로 쓰며, 해시가 다르면 아무것도 남기지 않는다.
 */
class FreezeLabTest {
    @TempDir
    Path tmp;

    static String freeze(Lab lab, Path exp, String... more) {
        List<String> a = new ArrayList<>(List.of("freeze", "--root", lab.root.dir.toString(), "--experiment", exp.toString()));
        a.addAll(List.of(more));
        return WindowLabTest.run(a.toArray(new String[0]));
    }

    Path exp() throws Exception {
        Path e = tmp.resolve("exp");
        Files.createDirectories(e.resolve("prep/out"));
        return e;
    }

    @Test
    void aDecemberVersionIsFrozenByteForByteWithTheRuleLength() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            String id = lab.current();
            Path e = exp();
            String s = freeze(lab, e, "--data", "v2");
            Path v = lab.root.version(id);
            VersionInfo info = VersionInfo.read(v.resolve(VersionInfo.NAME));
            assertTrue(s.startsWith("얼릴 판 " + id + " | 창 202312~202611 | 잠정 3달 202609~202611 | 파일 " + info.files.size()
                    + "개와 version.txt, window.txt → prep/out/v2\n"), s);
            Path v2 = e.resolve("prep/out/v2");
            info.verify(v2, null);
            assertArrayEquals(Files.readAllBytes(v.resolve(VersionInfo.NAME)), Files.readAllBytes(v2.resolve(VersionInfo.NAME)));
            assertEquals("202312~202611 3\n", Files.readString(v2.resolve(VersionWindow.FILE), StandardCharsets.UTF_8));
            List<String> names = new ArrayList<>(info.files.keySet());
            names.add(VersionInfo.NAME);
            names.add(VersionWindow.FILE);
            List<String> want = new ArrayList<>();
            for (String n : names) {
                want.add(ReplayBuild.sha256(v2.resolve(n)) + "  " + n + "  " + Files.size(v2.resolve(n)));
            }
            List<String> lines = Files.readAllLines(e.resolve("prep/expected_v2.txt"), StandardCharsets.UTF_8);
            assertEquals("# 실제 자료 층 5-3 얼린 자료 판 v2: 판 " + id + ", 창 202312~202611, 잠정 3달(window.txt). freeze가 썼다.", lines.get(0));
            assertEquals(want, lines.subList(2, lines.size()));
            for (String w : want) {
                assertTrue(s.contains("\n" + w + "\n"), w);
            }
            assertTrue(s.endsWith("해시 목록 prep/expected_v2.txt를 썼다(파일 " + want.size() + "개). 판 폴더는 고치지 않았다\n"), s);
            assertEquals(List.of("v2"), list(e.resolve("prep/out")));
            String again = freeze(lab, e, "--data", "v2");
            assertEquals("멈춤: 이미 있다(덮어쓰지 않는다): prep/out/v2 또는 prep/expected_v2.txt\n", again);
            Files.delete(e.resolve("prep/expected_v2.txt"));
            assertTrue(freeze(lab, e, "--data", "v2").startsWith("멈춤: 이미 있다"), "폴더만 있어도 멈춘다");
        }
    }

    /** 자바 묶음(상대 5-3 종합 검토 C): 해시 목록만 있고 폴더가 없어도 멈추고, 아무것도 쓰지 않는다(목록도 그대로다). */
    @Test
    void aListWithoutTheFolderStopsAndWritesNothing() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            Path e = exp();
            Path list = e.resolve("prep/expected_v2.txt");
            Files.writeString(list, "# 남은 목록\n", StandardCharsets.UTF_8);
            assertEquals("멈춤: 이미 있다(덮어쓰지 않는다): prep/out/v2 또는 prep/expected_v2.txt\n", freeze(lab, e, "--data", "v2"));
            assertEquals(List.of(), list(e.resolve("prep/out")), "v2도 v2.part도 만들지 않는다");
            assertEquals("# 남은 목록\n", Files.readString(list, StandardCharsets.UTF_8));
        }
    }

    static List<String> list(Path dir) throws Exception {
        try (var st = Files.list(dir)) {
            return st.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void aReducedVersionIsUnzippedIntoTheCopyOnly() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            String id = lab.current();
            Path v = lab.root.version(id);
            assertEquals(ReplayBuild.OUT_FILES.size(), Versions.zipFiles(v));
            Path e = exp();
            String s = freeze(lab, e, "--data", "v2");
            assertTrue(s.contains("해시 목록 prep/expected_v2.txt를 썼다"), s);
            VersionInfo.read(v.resolve(VersionInfo.NAME)).verify(e.resolve("prep/out/v2"), null);
            for (String n : ReplayBuild.OUT_FILES) {
                assertFalse(Files.exists(v.resolve(n)), "판 폴더는 줄인 그대로다: " + n);
                assertTrue(Files.exists(v.resolve(n + ".gz")), n);
            }
        }
    }

    @Test
    void aLeftoverPartIsReplacedAndABadFileLeavesNothing() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            Path e = exp();
            Files.createDirectories(e.resolve("prep/out/v2.part"));
            Files.writeString(e.resolve("prep/out/v2.part/junk.txt"), "x", StandardCharsets.UTF_8);
            String s = freeze(lab, e, "--data", "v2");
            assertTrue(s.contains("\n앞의 freeze가 남긴 v2.part를 지우고 새로 쓴다\n"), s);
            assertFalse(Files.exists(e.resolve("prep/out/v2/junk.txt")));
            assertEquals(List.of("v2"), list(e.resolve("prep/out")));
            Path v = lab.root.version(lab.current());
            Files.writeString(v.resolve("validity_v1.csv"), Files.readString(v.resolve("validity_v1.csv"), StandardCharsets.UTF_8) + "x\n",
                    StandardCharsets.UTF_8);
            String bad = freeze(lab, e, "--data", "v3");
            assertTrue(bad.contains("멈춤: 얼리지 못했다(validity_v1.csv의 SHA-256이 version.txt와 다르다). v3.part를 지웠고 아무것도 남기지 않았다\n"),
                    bad);
            assertEquals(List.of("v2"), list(e.resolve("prep/out")));
            assertFalse(Files.exists(e.resolve("prep/expected_v3.txt")));
        }
    }

    @Test
    void anOlderVersionById() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            assertEquals(0, lab.make());
            String first = lab.current();
            lab.nextDay();
            assertEquals(0, lab.make());
            assertFalse(first.equals(lab.current()));
            Path e = exp();
            String s = freeze(lab, e, "--data", "v2", "--id", first);
            assertTrue(s.startsWith("얼릴 판 " + first + " | "), s);
            assertTrue(Files.readString(e.resolve("prep/out/v2/version.txt"), StandardCharsets.UTF_8).contains("판\t" + first + "\n"));
        }
    }

    @Test
    void wrongArgumentsStop() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            Path e = exp();
            assertEquals("멈춤: 지금 판이 없다(--id로 얼릴 판을 준다)\n", freeze(lab, e, "--data", "v2"));
            assertEquals(0, lab.make());
            for (String bad : new String[] {"v1", "v0", "v01", "x", "v2/../x"}) {
                assertEquals("멈춤: --data는 v2·v3 같은 자료 판 이름이다(v1은 얼리지 않는다): " + bad + "\n", freeze(lab, e, "--data", bad), bad);
            }
            assertEquals("멈춤: --data이 없다\n", freeze(lab, e));
            assertEquals("멈춤: 모르는 인자: --foo\n", freeze(lab, e, "--data", "v2", "--foo", "1"));
            assertEquals("멈춤: 판 ID 꼴이 다르다: x\n", freeze(lab, e, "--data", "v2", "--id", "x"));
            assertEquals("멈춤: 다 만든 판이 아니다: v20990101-000000\n", freeze(lab, e, "--data", "v2", "--id", "v20990101-000000"));
            assertTrue(WindowLabTest.run("list", "--root", lab.root.dir.toString(), "--id", "x").startsWith("멈춤: 모르는 인자: --id"),
                    "--id는 freeze만의 칸이다");
            assertEquals(List.of(), list(e.resolve("prep/out")));
        }
    }
}
