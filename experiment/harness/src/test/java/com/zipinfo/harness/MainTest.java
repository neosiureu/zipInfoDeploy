package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.data.ListingMeta;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
    /**
     * 자바 묶음: run은 카드 K05의 잠정 길이가 도구 자료의 잠정 길이와 다르면 모델을 부르지 않고 멈춘다. 설정에 data가 없으면 재생 창(두 달)이라
     * cards/v2(세 달)를 걸면 멈춘다. v2 폴더 없이 도는 지킴의 실제 길이다(키는 가짜, 요청 전에 멈춘다). 순서 2 결과와 얼린 매물·주소 파일이 있을 때만 돈다.
     */
    @Test
    void runStopsBeforeTheModelWhenTheCardsDisagreeWithTheData(@TempDir Path tmp) throws Exception {
        Path exp = Fixture.EXP;
        assumeTrue(Files.exists(exp.resolve("prep/out/replay_trades_v1.csv")) && Files.exists(exp.resolve("frozen/juso_road_v1.csv"))
                && Files.exists(exp.resolve("frozen/example_listings_v1.csv")));
        String key = ListingMeta.load(exp.resolve("frozen/example_listings_v1.csv")).stream().filter(m -> m.split().equals("연습"))
                .map(ListingMeta::key).findFirst().orElseThrow();
        ObjectNode qf = Fixture.M.createObjectNode().put("version", "check");
        qf.putArray("questions").addObject().put("id", "t1").put("key", key).put("qtype", "T1").put("split", "연습").put("text", "시험용 글");
        Path qfile = tmp.resolve("questions_check.json");
        Files.writeString(qfile, qf.toString(), StandardCharsets.UTF_8);
        ObjectNode n = (ObjectNode) Fixture.M.readTree(Files.readString(exp.resolve("harness/settings/pilot_v0.json"), StandardCharsets.UTF_8));
        ((ObjectNode) n.get("files")).put("questions", qfile.toString()).put("cards", "cards/v2").put("out", tmp.resolve("runs").toString());
        // 지킴이 망가져 요청이 나가더라도 한 번, 짧게 끝나게 한다(가짜 키라 돈은 들지 않는다)
        n.put("timeout_seconds", 10);
        ((ObjectNode) n.get("retry")).put("max_attempts", 1).put("base_seconds", 1).put("max_seconds", 1);
        Path sfile = tmp.resolve("pilot_cards_v2.json");
        Files.writeString(sfile, n.toString(), StandardCharsets.UTF_8);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int code = Main.run(new String[] {"run", sfile.toString()}, new PrintStream(b, true, StandardCharsets.UTF_8), exp, "fake-key");
        String out = b.toString(StandardCharsets.UTF_8);
        assertEquals(2, code, out);
        assertEquals("멈춤: 카드(cards/v2) K05의 잠정 길이(3달)가 자료 판 v1의 잠정 길이(2달)와 다르다. 모델을 부르지 않았다" + System.lineSeparator(), out);
        assertFalse(Files.exists(tmp.resolve("runs")), "기록 폴더를 만들지 않는다");
    }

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
