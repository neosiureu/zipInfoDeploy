package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.reflex.Setup;
import com.zipinfo.ai.reflex.Variant;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.ai.tools.ToolSpecs;
import com.zipinfo.ai.tools.Tools;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 실제 자료 층 5-3(설계 c판 4.4·6.3): 얼린 자료 판 v2의 폴더(prep/out/v2/)가 있을 때만 돈다(PC에는 있다). 목록(prep/expected_v2.txt)은 git에 있고
 * 폴더는 git 밖이라, 폴더가 없는 복제에서는 건너뛴다(자바 묶음, 상대 5-3 종합 검토 A). 폴더가 있는데 목록이 없거나 다르면 실패다.
 * <ul>
 * <li>v2 창 검사: 묶음의 달이 모두 창 안이고, 묶음이 36달 × 시군구 28 × API 6을 꼭 채운다. 검사 줄에 창과 잠정(창 파일의 길이)을 찍는다.</li>
 * <li>v2 정답 교차 대조: prep/out/v2/answers_check_v1.json의 부르기를 v2 도구 자료의 자바 도구에 넣어 댄다. T5 건수의 12달은 창의 마지막 12달이다.
 *     대는 것은 도구 결과뿐이라 잠정 길이와 상관없다.</li>
 * <li>설정 files.data가 v2면 Inputs가 v2 도구 자료(창 파일의 잠정 길이)와 v2 지문 열쇠를 쓰고, run은 카드 K05의 잠정 길이가 다르면 모델을 부르지 않고 멈춘다.
 *     지나가는 쪽(cards/v2)은 지킴 함수로만 보고, Main.run은 멈추는 쪽(cards/v1)만 부른다(지나가면 가짜 키로 요청이 나가고 기록 폴더가 생긴다).</li>
 * <li>v2 판 짓기(자바 묶음): cards/v2와 v2로 지은 B0+ 판의 시스템 글에 K05의 "마지막 세 달"이 들고, trade_stats 설명의 계약 월이 v2 창이다.</li>
 * </ul>
 */
class V2DataCheckTest {
    static final Path EXP = Path.of("..").toAbsolutePath().normalize();
    static final String DATA = "v2";

    @TempDir
    Path tmp;

    static boolean haveV2() {
        return Files.isDirectory(DataVersion.dir(EXP, DATA));
    }

    @Test
    void v2WindowOnTheRealData() throws Exception {
        assumeTrue(haveV2(), "얼린 v2 폴더가 있을 때만 돈다");
        DataSet data = DataVersion.load(EXP, DATA);
        Window w = DataVersion.window(EXP, DATA);
        assertEquals(w, data.window());
        Set<String> keys = new TreeSet<>();
        Set<String> months = new TreeSet<>();
        Set<String> codes = new TreeSet<>();
        Set<String> apis = new TreeSet<>();
        List<String> lines = Files.readAllLines(DataVersion.dir(EXP, DATA).resolve("replay_bundles_v1.csv"), StandardCharsets.UTF_8);
        assertEquals("api,resp,ym,items,kept,dropped,unresolved", lines.get(0));
        for (String l : lines.subList(1, lines.size())) {
            String[] f = l.split(",", -1);
            keys.add(f[0] + "|" + f[1] + "|" + f[2]);
            apis.add(f[0]);
            codes.add(f[1]);
            months.add(f[2]);
            assertTrue(data.window().covers(f[2]), l);
            assertNotNull(data.trades().received(f[0], f[1], f[2]), l);
        }
        assertEquals(Tools.months(data.window().first(), data.window().last()), new ArrayList<>(months));
        assertEquals(List.of(6048, 6048, 28, 6), List.of(lines.size() - 1, keys.size(), codes.size(), apis.size()));
        System.out.println("v2 창 검사: " + DataVersion.checkLine(w) + ", 이력 " + data.window().historyStart() + "~" + data.window().historyEnd()
                + ", 묶음 " + keys.size() + "개가 " + months.size() + "달 × 시군구 " + codes.size() + " × API " + apis.size() + "을 채움");
    }

    @Test
    void v2AnswersMatchTheJavaTools() throws Exception {
        Path answers = DataVersion.dir(EXP, DATA).resolve("answers_check_v1.json");
        Path listingsCsv = EXP.resolve("frozen/example_listings_v1.csv");
        assumeTrue(haveV2() && Files.exists(answers) && Files.exists(listingsCsv), "얼린 v2 폴더와 v2 정답 대조 파일이 있을 때만 돈다");
        DataSet data = DataVersion.load(EXP, DATA);
        List<String> all = Tools.months(data.window().first(), data.window().last());
        List<String> recent = all.subList(all.size() - 12, all.size());
        List<String> bad = new ArrayList<>();
        System.out.println("v2 " + AnswersCrossCheckTest.crossCheck(data, answers, EXP.resolve("prep/out/listings_input_v1.json"), listingsCsv,
                recent.get(0), recent.get(11), bad) + " (T5 건수 " + recent.get(0) + "~" + recent.get(11) + ")");
        bad.stream().limit(20).forEach(System.out::println);
        assertEquals(List.of(), bad);
    }

    @Test
    void inputsReadV2AndTheRunGuardChecksTheCards() throws Exception {
        assumeTrue(haveV2() && Files.exists(EXP.resolve("frozen/juso_road_v1.csv")), "얼린 v2 폴더와 주소 얼린 파일이 있을 때만 돈다");
        RunSettings s = Fixture.settings(n -> ((ObjectNode) n.get("files")).put("data", DATA).put("cards", "cards/v2")
                .put("out", tmp.resolve("runs").toString()));
        Inputs in = Inputs.load(EXP, s);
        Window w = DataVersion.window(EXP, DATA);
        assertEquals(w, in.data().window(), "엔진이 창 파일의 잠정 길이를 쓴다");
        assertTrue(in.digests().data().containsKey(DATA + "/" + DataVersion.WINDOW_FILE), in.digests().data().keySet().toString());
        assertTrue(in.digests().data().containsKey("listings_input_v1.json"));
        assertFalse(in.digests().data().containsKey("replay_trades_v1.csv"), "v1 재생 파일은 지문에 넣지 않는다");
        assertNull(DataVersion.cardsMismatch(in, s), "카드 v2와 잠정 길이가 같다");
        // 카드 v1(두 달)과 v2 자료 판이면 run이 모델을 부르지 않고 멈춘다(가짜 키라도 요청 전에 멈춘다)
        assumeTrue(w.provMonths() != 2, "v2의 잠정 길이가 두 달이면 카드 v1과 같아 지킴을 보지 않는다");
        Path file = tmp.resolve("settings_v2_cards_v1.json");
        Files.writeString(file, Fixture.settingsJson(n -> {
            ((ObjectNode) n.get("files")).put("data", DATA).put("cards", "cards/v1").put("out", tmp.resolve("runs").toString());
            // 지킴이 망가져 요청이 나가더라도 한 번, 짧게 끝나게 한다(가짜 키라 돈은 들지 않는다)
            n.put("timeout_seconds", 10);
            ((ObjectNode) n.get("retry")).put("max_attempts", 1).put("base_seconds", 1).put("max_seconds", 1);
        }), StandardCharsets.UTF_8);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = Main.run(new String[] {"run", file.toString()}, new PrintStream(buf, true, StandardCharsets.UTF_8), EXP, "fake-key");
        String screen = buf.toString(StandardCharsets.UTF_8);
        assertEquals(2, code, screen);
        assertTrue(screen.contains("멈춤: 카드(cards/v1) K05의 잠정 길이(2달)가 자료 판 v2의 잠정 길이(" + w.provMonths() + "달)와 다르다"), screen);
        assertFalse(Files.exists(tmp.resolve("runs")), "기록 폴더를 만들지 않는다");
        System.out.println("v2 run 지킴: " + screen.strip());
    }

    @Test
    void aV2VariantIsBuiltWithTheV2CardsAndWindow() throws Exception {
        assumeTrue(haveV2() && Files.exists(EXP.resolve("frozen/juso_road_v1.csv")), "얼린 v2 폴더와 주소 얼린 파일이 있을 때만 돈다");
        RunSettings s = Fixture.settings(n -> ((ObjectNode) n.get("files")).put("data", DATA).put("cards", "cards/v2")
                .put("variants", "variants/variants_v1.json").put("out", tmp.resolve("runs").toString()));
        Inputs in = Inputs.load(EXP, s);
        Window w = in.data().window();
        Variant c11 = in.variants().stream().filter(v -> v.id().equals("c11")).findFirst().orElseThrow();
        assertEquals(Variant.CardMode.PROMPT, c11.cards());
        Setup setup = Setup.of(c11, in.data(), in.cards(), in.lists(), in.memory(), s.maxTurns());
        assertTrue(setup.system().contains("기간에 자료의 마지막 세 달 가운데 한 달이라도 들면 잠정이다."), "시스템 글에 K05 v2");
        assertFalse(setup.system().contains("마지막 두 달"));
        ToolSpecs.Spec stats = setup.specs().stream().filter(x -> x.name().equals("trade_stats")).findFirst().orElseThrow();
        assertTrue(stats.description().contains("(계약 월 " + w.first() + "~" + w.last() + ")"), stats.description());
        System.out.println("v2 판 짓기 검사: c11 시스템 글에 K05 '마지막 세 달', trade_stats 계약 월 " + w.first() + "~" + w.last() + ", "
                + DataVersion.checkLine(w));
    }
}
