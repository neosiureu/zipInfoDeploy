package com.zipinfo.data;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.replay.ReplayBuild;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 합성 원문(설계 b판 4.3)을 자바로 다듬어 파이썬 clean_ref가 쓴 다섯 파일과 바이트로 댄다.
 * a는 진짜 이력 위, b는 작은 합성 이력 위다. 시험 자료는 experiment/clean_ref/fixture.py가 만들었다.
 */
class FixtureTest {
    static final Path FIXTURE = Path.of("src/test/resources/fixture");
    static final Path REAL_HISTORY = Path.of("../../experiment/frozen/codego/codego_history_v1.csv");

    static String[] buildArgs(Path dir, Path history, Path out) {
        return new String[] {"build", "--snap", dir.resolve("raw.snapshot").toString(), "--codes",
                dir.resolve("codes.txt").toString(), "--listings", dir.resolve("listings.csv").toString(), "--history",
                history.toString(), "--juso", dir.resolve("juso.csv").toString(), "--out", out.toString()};
    }

    static String run(String[] args, int wantCode) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = Main.run(args, new PrintStream(buf, true, StandardCharsets.UTF_8));
        // 화면의 줄끝은 운영체제를 따른다(Windows의 println은 CRLF). 화면 글은 LF로 맞춰 댄다. 파일은 늘 LF다.
        String screen = buf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(wantCode, code, screen);
        return screen;
    }

    void sameAsPython(Path dir, Path history, Path tmp) throws Exception {
        Path out = tmp.resolve("out");
        String screen = run(buildArgs(dir, history, out), 0);
        List<String> lines = new ArrayList<>();
        for (String n : ReplayBuild.OUT_FILES) {
            byte[] want = Files.readAllBytes(dir.resolve("expected").resolve(n));
            byte[] got = Files.readAllBytes(out.resolve(n));
            assertArrayEquals(want, got, dir.getFileName() + "/" + n);
            lines.add(ReplayBuild.sha256(out.resolve(n)) + "  " + n + "  " + got.length);
        }
        assertTrue(screen.contains(String.join("\n", lines)), screen);
        assertFalse(Files.exists(tmp.resolve("out.part")));
        // compare 명령도 모두 같다고 한다
        String cmp = run(new String[] {"compare", dir.resolve("expected").toString(), out.toString()}, 0);
        assertTrue(cmp.contains("대기: 모두 같음(5개)"), cmp);
    }

    @Test
    void fixtureAOnTheRealHistory(@TempDir Path tmp) throws Exception {
        sameAsPython(FIXTURE.resolve("a"), REAL_HISTORY, tmp);
    }

    @Test
    void fixtureBOnASmallHistory(@TempDir Path tmp) throws Exception {
        Path b = FIXTURE.resolve("b");
        sameAsPython(b, b.resolve("history.csv"), tmp);
    }

    @Test
    void buildMakesMissingParentFolders(@TempDir Path tmp) throws Exception {
        Path b = FIXTURE.resolve("b");
        Path out = tmp.resolve("new_parent").resolve("sub").resolve("out");
        run(buildArgs(b, b.resolve("history.csv"), out), 0);
        assertArrayEquals(Files.readAllBytes(b.resolve("expected").resolve("summary_v1.txt")),
                Files.readAllBytes(out.resolve("summary_v1.txt")));
    }

    @Test
    void buildRefusesAnExistingFolder(@TempDir Path tmp) throws Exception {
        Path a = FIXTURE.resolve("a");
        Files.createDirectory(tmp.resolve("out"));
        String screen = run(buildArgs(a, REAL_HISTORY, tmp.resolve("out")), 1);
        assertTrue(screen.startsWith("멈춤: 결과 폴더가 이미 있다"), screen);
    }

    @Test
    void compareReportsLineAndColumnWithoutValues(@TempDir Path tmp) throws Exception {
        Path a = FIXTURE.resolve("a");
        Path out = tmp.resolve("out");
        run(buildArgs(a, REAL_HISTORY, out), 0);
        // 거래 파일의 둘째 줄 이름 칸(값은 화면에 나오면 안 된다)을 바꾼다. 이름 하나에 줄바꿈이 있어 물리 줄은 34다
        Path trades = out.resolve("replay_trades_v1.csv");
        List<String> ls = new ArrayList<>(List.of(Files.readString(trades, StandardCharsets.UTF_8).split("\n", -1)));
        String[] f = ls.get(1).split(",", -1);
        f[11] = "바꾼이름";
        ls.set(1, String.join(",", f));
        Files.writeString(trades, String.join("\n", ls), StandardCharsets.UTF_8);
        String cmp = run(new String[] {"compare", a.resolve("expected").toString(), out.toString()}, 1);
        assertTrue(cmp.contains("다름 replay_trades_v1.csv: 줄 34·34, 다른 줄 1, 처음 2(name)"), cmp);
        assertFalse(cmp.contains("바꾼이름"), "값은 화면에 내지 않는다");
        assertTrue(Files.readString(out.resolve("diff_replay_trades_v1.tsv"), StandardCharsets.UTF_8).contains("바꾼이름"));
        assertTrue(cmp.contains("대기: 다름 1개(댄 파일 5개)"), cmp);
    }
}
