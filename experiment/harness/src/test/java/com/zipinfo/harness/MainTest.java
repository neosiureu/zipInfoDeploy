package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MainTest {
    @Test
    void withoutACommandItPrintsHowToUseIt() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int code = Main.run(new String[0], new PrintStream(b, true, StandardCharsets.UTF_8), Path.of(".."), null);
        assertEquals(2, code);
        String out = b.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("plan|run|summary"), out);
    }

    @Test
    void memoryTakesASettingsFileAVariantAndAPath() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int code = Main.run(new String[] {"memory", "settings/pilot_v0.json", "c09"}, new PrintStream(b, true, StandardCharsets.UTF_8), Path.of(".."), null);
        assertEquals(2, code);
        assertTrue(b.toString(StandardCharsets.UTF_8).contains("memory <설정 파일> <채울 판> <얼릴 파일>"), b.toString(StandardCharsets.UTF_8));
    }

    @Test
    void verifyTakesASettingsFileAndAResultFile() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int code = Main.run(new String[] {"verify", "settings/pilot_v0.json"}, new PrintStream(b, true, StandardCharsets.UTF_8), Path.of(".."), null);
        assertEquals(2, code);
        assertTrue(b.toString(StandardCharsets.UTF_8).contains("verify <설정 파일> <결과 파일>"), b.toString(StandardCharsets.UTF_8));
        // 셋이면 명령으로 받는다(설정 파일이 없어 읽기에서 멈추고, 아무것도 쓰지 않는다)
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        int code2 = Main.run(new String[] {"verify", "settings/no_such_settings.json", "no_such_result.tsv"}, new PrintStream(c, true, StandardCharsets.UTF_8),
                Path.of(".."), null);
        assertEquals(2, code2);
        assertTrue(c.toString(StandardCharsets.UTF_8).startsWith("멈춤(설정이나 파일): "), c.toString(StandardCharsets.UTF_8));
        assertFalse(Files.exists(Path.of("..").resolve("no_such_result.tsv")));
    }

    @Test
    void aMissingSettingsFileIsReportedNotThrown() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int code = Main.run(new String[] {"plan", "settings/없는_설정.json"}, new PrintStream(b, true, StandardCharsets.UTF_8), Path.of(".."), null);
        assertEquals(2, code);
        assertTrue(b.toString(StandardCharsets.UTF_8).startsWith("멈춤(설정이나 파일): "));
    }
}
