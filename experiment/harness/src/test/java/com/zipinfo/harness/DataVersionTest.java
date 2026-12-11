package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.cards.Cards;
import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Hashes;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.reflex.Memory;
import com.zipinfo.ai.tools.DataSet;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 실제 자료 층 5-3(설계 c판 4절): 설정 files.data, 얼린 자료 판(prep/out/v2/)을 읽는 길, 창 파일의 꼴, 검사 줄.
 * 자바 묶음: 창 파일의 잠정 길이가 ai-core Window로 가고, run 지킴은 카드 K05의 잠정 길이를 창 파일과 댄다.
 * 작은 v2 흉내는 임시 experiment 폴더에 Fixture의 재생 파일과 창 파일, 해시 목록을 둔다(법정동 이력은 저장소의 얼린 표).
 */
class DataVersionTest {
    @TempDir
    Path tmp;

    static RunSettings withData(Object data) throws IOException {
        return Fixture.settings(n -> {
            ObjectNode f = (ObjectNode) n.get("files");
            if (data == null) {
                f.putNull("data");
            } else if (data instanceof Integer i) {
                f.put("data", i);
            } else {
                f.put("data", (String) data);
            }
        });
    }

    @Test
    void theDataFieldIsOptionalAndNamesADataVersion() throws Exception {
        assertNull(Fixture.settings(n -> { }).files().data(), "칸이 없으면 v1이다");
        assertEquals("v2", withData("v2").files().data());
        assertEquals("v10", withData("v10").files().data());
        for (Object bad : new Object[] {"v1", "v0", "v01", "V2", "2", "v2/../x", "v2 ", "", null, 2}) {
            assertThrows(IllegalArgumentException.class, () -> withData(bad), String.valueOf(bad));
        }
        assertThrows(IllegalArgumentException.class, () -> Fixture.settings(n -> ((ObjectNode) n.get("files")).put("datas", "v2")));
    }

    @Test
    void theWindowFileLine() {
        Window w = DataVersion.parse("202312~202611 3\r\n", "x");
        assertEquals(new Window("202312", "202611", 3), w);
        assertEquals("202609", w.provFrom());
        assertEquals("202411", DataVersion.parse("202402~202501 3", "x").provFrom(), "해가 바뀜");
        assertEquals("202312", DataVersion.parse("202312~202611 36", "x").provFrom());
        for (String bad : new String[] {"202312~202611", "202312~202611 0", "202312~202611 03", "202312~202611  3", "202312~202611 3 3",
                "202312-202611 3", "202312~202611 37", "202313~202611 3", "202611~202312 3", "202312~202611 1000", "", null}) {
            assertThrows(IllegalArgumentException.class, () -> DataVersion.parse(bad, "x"), String.valueOf(bad));
        }
    }

    /** 작은 v2 흉내: Fixture의 재생 파일 셋, 창 파일, 해시 목록 둘, 매물 입력, 얼린 이력 표. 돌려주는 것은 experiment 폴더. */
    Path mimic(String windowText) throws IOException {
        return mimic(tmp, windowText);
    }

    static Path mimic(Path base, String windowText) throws IOException {
        Path exp = base.resolve("exp");
        Path src = base.resolve("src");
        Files.createDirectories(src);
        Fixture.data(src);
        Path v2 = exp.resolve("prep/out/v2");
        Files.createDirectories(v2);
        Files.copy(src.resolve("trades.csv"), v2.resolve("replay_trades_v1.csv"));
        Files.copy(src.resolve("bundles.csv"), v2.resolve("replay_bundles_v1.csv"));
        Files.copy(src.resolve("validity.csv"), v2.resolve("validity_v1.csv"));
        Files.writeString(v2.resolve("window.txt"), windowText, StandardCharsets.UTF_8);
        StringBuilder list = new StringBuilder("# 시험 흉내\n");
        for (String n : DataVersion.names()) {
            list.append(Hashes.sha256(v2.resolve(n))).append("  ").append(n).append("  ").append(Files.size(v2.resolve(n))).append('\n');
        }
        Files.writeString(exp.resolve("prep/expected_v2.txt"), list.toString(), StandardCharsets.UTF_8);
        Files.writeString(exp.resolve("prep/out/listings_input_v1.json"), "[]\n", StandardCharsets.UTF_8);
        Files.writeString(exp.resolve("prep/expected_v1.txt"),
                Hashes.sha256(exp.resolve("prep/out/listings_input_v1.json")) + "  listings_input_v1.json  3\n", StandardCharsets.UTF_8);
        Files.createDirectories(exp.resolve("frozen/codego"));
        Files.copy(Fixture.EXP.resolve("frozen/codego/codego_history_v1.csv"), exp.resolve("frozen/codego/codego_history_v1.csv"));
        return exp;
    }

    @Test
    void aDataVersionLoadsWithItsWindow() throws Exception {
        Path exp = mimic("202312~202611 3\n");
        DataSet d = DataVersion.load(exp, "v2");
        assertEquals(new Window("202312", "202611", 3), d.window());
        assertEquals("202609", d.window().provFrom(), "엔진이 창 파일의 길이(세 달)로 센다");
        assertTrue(d.trades().received("apt_trade", "41591", "202610") != null);
        assertEquals(d.window(), DataVersion.window(exp, "v2"));
        assertEquals("창 202312~202611, 잠정 3달 202609~202611", DataVersion.checkLine(d.window()));
        Map<String, String> digests = new TreeMap<>();
        DataVersion.digests(exp, "v2", digests);
        assertEquals(List.of("v2/replay_bundles_v1.csv", "v2/replay_trades_v1.csv", "v2/validity_v1.csv", "v2/window.txt"),
                List.copyOf(digests.keySet()));
        assertEquals(Hashes.sha256(exp.resolve("prep/out/v2/window.txt")), digests.get("v2/window.txt"));
    }

    @Test
    void inputsTakeTheToolDataFromTheDataVersion() throws Exception {
        Path exp = mimic("202312~202611 3\n");
        // 같은 Fixture 재생 파일을 v1 자리(prep/out/)에도 둔다: 칸이 없으면 v1 창, v2면 창 파일의 창이다
        Path out = exp.resolve("prep/out");
        Path src = tmp.resolve("src");
        Files.copy(src.resolve("trades.csv"), out.resolve("replay_trades_v1.csv"));
        Files.copy(src.resolve("bundles.csv"), out.resolve("replay_bundles_v1.csv"));
        Files.copy(src.resolve("validity.csv"), out.resolve("validity_v1.csv"));
        StringBuilder v1 = new StringBuilder("# 시험 흉내\n");
        for (String n : Inputs.PREP) {
            v1.append(Hashes.sha256(out.resolve(n))).append("  ").append(n).append("  ").append(Files.size(out.resolve(n))).append('\n');
        }
        Files.writeString(exp.resolve("prep/expected_v1.txt"), v1.toString(), StandardCharsets.UTF_8);
        assertEquals(DataFiles.WINDOW_V1, Inputs.dataSet(exp, Fixture.settings(n -> { })).window());
        assertEquals(new Window("202312", "202611", 3), Inputs.dataSet(exp, withData("v2")).window());
    }

    @Test
    void aChangedFileOrAMissingLineStops() throws Exception {
        Path exp = mimic(tmp.resolve("a"), "202312~202611 3\n");
        Path trades = exp.resolve("prep/out/v2/replay_trades_v1.csv");
        String t = Files.readString(trades, StandardCharsets.UTF_8);
        assertTrue(t.contains(",24000,"));
        Files.writeString(trades, t.replace(",24000,", ",24001,"), StandardCharsets.UTF_8);
        IOException h = assertThrows(IOException.class, () -> DataVersion.load(exp, "v2"), "읽히지만 해시가 다른 재생 파일");
        assertTrue(h.getMessage().startsWith("replay_trades_v1.csv의 SHA-256이 다르다"), h.getMessage());
        Path e = mimic(tmp.resolve("b"), "202312~202611 3\n");
        Files.writeString(e.resolve("prep/out/v2/window.txt"), "202312~202611 2\n", StandardCharsets.UTF_8);
        IOException x = assertThrows(IOException.class, () -> DataVersion.window(e, "v2"));
        assertTrue(x.getMessage().contains("window.txt"), x.getMessage());
        String list = Files.readString(e.resolve("prep/expected_v2.txt"), StandardCharsets.UTF_8);
        Files.writeString(e.resolve("prep/expected_v2.txt"), list.replaceAll("(?m)^.*window\\.txt.*\\n", ""), StandardCharsets.UTF_8);
        x = assertThrows(IOException.class, () -> DataVersion.load(e, "v2"));
        assertTrue(x.getMessage().contains("window.txt이 없다"), x.getMessage());
        Files.delete(e.resolve("prep/expected_v2.txt"));
        x = assertThrows(IOException.class, () -> DataVersion.load(e, "v2"));
        assertTrue(x.getMessage().contains("해시 목록"), x.getMessage());
    }

    @Test
    void aWindowFileWithoutTheLengthStops() throws Exception {
        Path exp = mimic("202312~202611\n");
        IllegalArgumentException x = assertThrows(IllegalArgumentException.class, () -> DataVersion.load(exp, "v2"));
        assertTrue(x.getMessage().contains("v2/window.txt의 꼴"), x.getMessage());
    }

    @Test
    void theRunGuardComparesTheCardsWithTheDataVersion() throws Exception {
        Path exp = mimic("202312~202611 3\n");
        DataSet v2 = DataVersion.load(exp, "v2");
        RunSettings withV1Cards = Fixture.settings(n -> ((ObjectNode) n.get("files")).put("data", "v2").put("cards", "cards/v1"));
        DataSet replay = Fixture.data(Files.createDirectories(tmp.resolve("replay")));
        assertEquals(DataFiles.WINDOW_V1, replay.window());
        assertNull(DataVersion.cardsMismatch(inputs(replay, "v1"), Fixture.settings(n -> { })), "재생 창(두 달)과 v1 카드");
        assertNull(DataVersion.cardsMismatch(inputs(replay, "v0"), Fixture.settings(n -> { })), "재생 창(두 달)과 v0 카드");
        assertEquals("멈춤: 카드(cards/v2) K05의 잠정 길이(3달)가 자료 판 v1의 잠정 길이(2달)와 다르다. 모델을 부르지 않았다",
                DataVersion.cardsMismatch(inputs(replay, "v2"), Fixture.settings(n -> ((ObjectNode) n.get("files")).put("cards", "cards/v2"))));
        assertEquals("멈춤: 카드(cards/v1) K05의 잠정 길이(2달)가 자료 판 v2의 잠정 길이(3달)와 다르다. 모델을 부르지 않았다",
                DataVersion.cardsMismatch(inputs(v2, "v1"), withV1Cards));
        assertNull(DataVersion.cardsMismatch(inputs(v2, "v2"), withV1Cards), "길이가 같으면 지나간다(카드는 Inputs의 것을 본다)");
        Path v = exp.resolve("prep/out/v2");
        Files.writeString(v.resolve("window.txt"), "202312~202611 2\n", StandardCharsets.UTF_8);
        String list = Files.readString(exp.resolve("prep/expected_v2.txt"), StandardCharsets.UTF_8);
        Files.writeString(exp.resolve("prep/expected_v2.txt"), list.replaceAll("(?m)^[0-9A-F]{64}(  window\\.txt  )[0-9]+$",
                Hashes.sha256(v.resolve("window.txt")) + "$1" + Files.size(v.resolve("window.txt"))), StandardCharsets.UTF_8);
        assertNull(DataVersion.cardsMismatch(inputs(DataVersion.load(exp, "v2"), "v1"), withV1Cards), "두 달 자료 판과 v1 카드");
        assertFalse(Files.exists(exp.resolve("harness")), "지킴은 아무것도 쓰지 않는다");
    }

    /**
     * #250(7-0 설계 d판 7절): K05 핵심에 "마지막 N 달"이 둘이면 길이를 읽지 못하고(0) run 지킴이 "읽지 못함"으로 멈춘다.
     * 12/07에 짚은 변이(found == 1을 found >= 1로)가 이 시험으로 죽는다: 그러면 뒤의 "두"를 읽어 재생 창 두 달과 같아 지나간다.
     */
    @Test
    void twoLengthPhrasesInK05AreUnreadableAndTheRunGuardStops() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("cards_two"));
        try (java.util.stream.Stream<Path> s = Files.list(Fixture.EXP.resolve("cards/v2"))) {
            for (Path p : s.toList()) {
                Files.copy(p, dir.resolve(p.getFileName()));
            }
        }
        Path k05 = dir.resolve("K05.md");
        String text = Files.readString(k05, StandardCharsets.UTF_8);
        assertTrue(text.contains("자료의 마지막 세 달"));
        Files.writeString(k05, text.replace("자료의 마지막 세 달", "자료의 마지막 세 달(마지막 두 달이 아니다)"), StandardCharsets.UTF_8);
        Cards two = Cards.load(dir);
        assertEquals(3, DataVersion.cardProvMonths(Cards.load(Fixture.EXP.resolve("cards/v2"))));
        assertEquals(0, DataVersion.cardProvMonths(two), "말이 둘이면 0");
        DataSet replay = Fixture.data(Files.createDirectories(tmp.resolve("replay")));
        assertEquals(2, replay.window().provMonths());
        Inputs in = new Inputs(replay, Map.of(), Map.of(), List.of(), List.of(), two, null, Memory.EMPTY,
                Fixture.digests("CODE", "CARDS"));
        assertEquals("멈춤: 카드(cards/v2) K05의 잠정 길이(읽지 못함)가 자료 판 v1의 잠정 길이(2달)와 다르다. 모델을 부르지 않았다",
                DataVersion.cardsMismatch(in, Fixture.settings(n -> ((ObjectNode) n.get("files")).put("cards", "cards/v2"))));
    }

    static Inputs inputs(DataSet data, String cards) throws IOException {
        return new Inputs(data, Map.of(), Map.of(), List.of(), List.of(), Cards.load(Fixture.EXP.resolve("cards/" + cards)), null, Memory.EMPTY,
                Fixture.digests("CODE", "CARDS"));
    }
}
