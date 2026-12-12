package com.zipinfo.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.Window;
import com.zipinfo.service.engine.Locks;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 시험 B2(7-1 설계 g판 4.7·7절): 켜질 때 지킴과 {@code Main check}의 끝 코드.
 * 얼린 것을 temp에 베낀 experiment와 지어낸 자료 뿌리로 본다. 화면 글에 키 값이 나오지 않는지도 본다.
 */
class ChecksTest {
    static final String ID = "v20261201-000000";
    @TempDir
    Path tmp;

    /** 일꾼이 읽는 얼린 것만 베낀 experiment. crlf면 글 파일의 줄 끝을 CRLF로(사용자 PC처럼). */
    Path experiment(boolean crlf) throws Exception {
        Path exp = tmp.resolve("exp");
        for (String rel : List.of(Locks.SETTINGS_FILE, Locks.VARIANTS_FILE, Locks.TEMPLATES_FILE)) {
            copy(Frozen.EXP.resolve(rel), exp.resolve(rel), crlf);
        }
        try (Stream<Path> s = Files.list(Frozen.EXP.resolve(Locks.CARDS_DIR))) {
            for (Path p : s.toList()) {
                copy(p, exp.resolve(Locks.CARDS_DIR).resolve(p.getFileName()), crlf);
            }
        }
        return exp;
    }

    static void copy(Path from, Path to, boolean crlf) throws Exception {
        Files.createDirectories(to.getParent());
        byte[] b = Files.readAllBytes(from);
        if (crlf) {
            b = new String(b, StandardCharsets.UTF_8).replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);
        }
        Files.write(to, b);
    }

    /** 지금 판 하나가 있는 자료 뿌리(version.txt만 둔다. check는 그것만 읽는다). 부를 때마다 새 폴더다. */
    Path root(boolean withVersion) throws Exception {
        Path root = tmp.resolve("root" + System.nanoTime());
        Files.createDirectories(root);
        if (withVersion) {
            Path v = root.resolve("versions").resolve(ID);
            Files.createDirectories(v);
            Files.writeString(v.resolve("version.txt"), "판\t" + ID + "\n창\t202312~202611\n파일\treplay_trades_v1.csv\t" + "0".repeat(64) + "\t1\n",
                    StandardCharsets.UTF_8);
            Files.writeString(root.resolve("current"), ID + "\n", StandardCharsets.UTF_8);
        }
        return root;
    }

    static Map<String, String> env(boolean model, boolean juso) {
        Map<String, String> e = new HashMap<>();
        if (model) {
            e.put(Checks.MODEL_KEY_ENV, "sk-ant-가짜값-1234");
        }
        if (juso) {
            e.put("JUSO_KEY", "가짜도로명키-5678");
        }
        return e;
    }

    @Test
    void allGood() throws Exception {
        Checks.Report r = Checks.run(experiment(false), root(true), env(true, true));
        assertTrue(r.ok(), String.valueOf(r.problems()));
        assertEquals(List.of(), r.warnings());
        assertTrue(r.info().stream().anyMatch(s -> s.contains(ID) && s.contains("잠정 3달")));
    }

    @Test
    void crlfCopyPasses() throws Exception {
        assertTrue(Checks.run(experiment(true), root(true), env(true, true)).ok(), "사용자 PC처럼 CRLF여도 지문이 같다");
    }

    @Test
    void warningsKeepExitZero() throws Exception {
        Checks.Report noJuso = Checks.run(experiment(false), root(true), env(true, false));
        assertTrue(noJuso.ok());
        assertEquals(1, noJuso.warnings().size());
        Checks.Report noVersion = Checks.run(experiment(false), root(false), env(true, true));
        assertTrue(noVersion.ok());
        assertTrue(noVersion.warnings().get(0).startsWith("판이 없다"));
    }

    /** 지금 판을 읽지 못해도 경고다(serve는 켜지고 판 없음으로 돈다, 상대 검토 7-1 중간 판). */
    @Test
    void unreadableVersionIsWarning() throws Exception {
        Path root = root(false);
        Files.writeString(root.resolve("current"), "v20261208-000000\n", StandardCharsets.UTF_8);
        Checks.Report r = Checks.run(experiment(false), root, env(true, true));
        assertTrue(r.ok());
        assertTrue(r.warnings().stream().anyMatch(s -> s.startsWith("지금 판을 읽지 못했다")));
    }

    @Test
    void problems() throws Exception {
        assertFalse(Checks.run(experiment(false), root(true), env(false, true)).ok(), "모델 키 변수 없음");
        Path exp = experiment(false);
        Files.writeString(exp.resolve(Locks.SETTINGS_FILE), Files.readString(exp.resolve(Locks.SETTINGS_FILE)) + " ");
        Checks.Report changed = Checks.run(exp, root(true), env(true, true));
        assertFalse(changed.ok());
        assertTrue(changed.problems().get(0).contains("설정 파일의 지문이 다르다"));
    }

    @Test
    void extraCardFileChangesFolderPrint() throws Exception {
        Path exp = experiment(false);
        Files.writeString(exp.resolve(Locks.CARDS_DIR).resolve("notes.txt"), "x");
        Checks.Report r = Checks.run(exp, root(true), env(true, true));
        assertFalse(r.ok());
        assertTrue(r.problems().get(0).contains("카드 v2 폴더의 지문이 다르다"));
    }

    @Test
    void addressFileTail() throws Exception {
        Path exp = experiment(false);
        Path root = root(true);
        Path road = root.resolve("juso").resolve("juso_road.csv");
        Files.createDirectories(road.getParent());
        String head = String.join(",", AddressBook.HEADER) + "\n";
        String row = "가나시 마바로 1,1,1,T,1,9999110100,99000,가나시 마바로 1,가나시,다라구,가동,,0,12,0,1\n";
        Files.writeString(road, head + row + row.substring(0, 20), StandardCharsets.UTF_8);
        Checks.Report tail = Checks.run(exp, root, env(true, true));
        assertTrue(tail.ok(), "고칠 수 있는 꼬리는 경고");
        assertTrue(tail.warnings().stream().anyMatch(s -> s.contains("꼬리가 깨졌다")));
        Files.writeString(road, "다른 머리줄\n" + row, StandardCharsets.UTF_8);
        Checks.Report middle = Checks.run(exp, root, env(true, true));
        assertFalse(middle.ok(), "고칠 수 없게 깨진 주소 파일은 막힘");
    }

    @Test
    void k05ProblemText() {
        assertNull(Checks.k05Problem(ID, new Window("202312", "202611", 3), 3));
        assertTrue(Checks.k05Problem(ID, new Window("202312", "202611", 2), 3).contains("다르다"));
    }

    @Test
    void mainCheckExitCodesAndNoKeysOnScreen() throws Exception {
        Path exp = experiment(false);
        Path root = root(true);
        String[] args = {"check", "--experiment", exp.toString(), "--root", root.toString()};
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        assertEquals(0, Main.run(args, env(true, true), new PrintStream(b, true, StandardCharsets.UTF_8)));
        String screen = b.toString(StandardCharsets.UTF_8);
        assertTrue(screen.contains("지킴 끝: 켜도 된다"));
        ByteArrayOutputStream b2 = new ByteArrayOutputStream();
        assertEquals(1, Main.run(args, env(false, false), new PrintStream(b2, true, StandardCharsets.UTF_8)));
        String screen2 = b2.toString(StandardCharsets.UTF_8);
        assertTrue(screen2.contains("멈춤: 모델 키 변수") && screen2.contains("경고: 도로명주소 키 변수"));
        for (String s : List.of(screen, screen2)) {
            assertFalse(s.contains("가짜값") || s.contains("가짜도로명키"), "화면에 키 값이 나오지 않는다");
        }
        assertEquals(2, Main.run(new String[] {"check", "--experiment", exp.toString()}, env(true, true), new PrintStream(new ByteArrayOutputStream())));
        assertEquals(2, Main.run(new String[] {"serve"}, env(true, true), new PrintStream(new ByteArrayOutputStream())));
        assertEquals(2, Main.run(new String[0], env(true, true), new PrintStream(new ByteArrayOutputStream())));
        System.out.println("B2 check: 끝 코드 0(경고 포함)·1·2, 화면에 키 값 없음");
    }
}
