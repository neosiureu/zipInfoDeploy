package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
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
 * 실제 자료 층 5-3(설계 c판 4.4·6.3): 얼린 자료 판 v2(prep/out/v2/, 해시 목록 prep/expected_v2.txt)가 있을 때만 돈다(PC 순서 7).
 * <ul>
 * <li>v2 창 검사: 묶음의 달이 모두 창 안이고, 묶음이 36달 × 시군구 28 × API 6을 꼭 채운다. 검사 줄에 창 파일의 잠정과 엔진의 잠정을 함께 찍는다.</li>
 * <li>v2 정답 교차 대조: prep/out/v2/answers_check_v1.json의 부르기를 v2 도구 자료의 자바 도구에 넣어 댄다. T5 건수의 12달은 창의 마지막 12달이다.
 *     대는 것은 도구 결과뿐이라 잠정 길이와 상관없다.</li>
 * <li>설정 files.data가 v2면 Inputs가 v2 도구 자료와 v2 지문 열쇠를 쓰고, run은 잠정 길이가 엔진과 다르면 모델을 부르지 않고 멈춘다.</li>
 * </ul>
 */
class V2DataCheckTest {
    static final Path EXP = Path.of("..").toAbsolutePath().normalize();
    static final String DATA = "v2";

    @TempDir
    Path tmp;

    @Test
    void v2WindowOnTheRealData() throws Exception {
        assumeTrue(Files.exists(DataVersion.expected(EXP, DATA)), "얼린 v2가 있을 때만 돈다");
        DataSet data = DataVersion.load(EXP, DATA);
        DataVersion.WindowFile wf = DataVersion.window(EXP, DATA);
        assertEquals(wf.window(), data.window());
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
        System.out.println("v2 창 검사: " + DataVersion.checkLine(wf) + ", 이력 " + data.window().historyStart() + "~" + data.window().historyEnd()
                + ", 묶음 " + keys.size() + "개가 " + months.size() + "달 × 시군구 " + codes.size() + " × API " + apis.size() + "을 채움");
    }

    @Test
    void v2AnswersMatchTheJavaTools() throws Exception {
        Path answers = DataVersion.dir(EXP, DATA).resolve("answers_check_v1.json");
        Path listingsCsv = EXP.resolve("frozen/example_listings_v1.csv");
        assumeTrue(Files.exists(DataVersion.expected(EXP, DATA)) && Files.exists(answers) && Files.exists(listingsCsv),
                "얼린 v2와 v2 정답 대조 파일이 있을 때만 돈다");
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
    void inputsReadV2AndTheRunGuardStops() throws Exception {
        assumeTrue(Files.exists(DataVersion.expected(EXP, DATA)) && Files.exists(EXP.resolve("frozen/juso_road_v1.csv")),
                "얼린 v2와 주소 얼린 파일이 있을 때만 돈다");
        RunSettings s = Fixture.settings(n -> ((ObjectNode) n.get("files")).put("data", DATA).put("out", tmp.resolve("runs").toString()));
        Inputs in = Inputs.load(EXP, s);
        DataVersion.WindowFile wf = DataVersion.window(EXP, DATA);
        assertEquals(wf.window(), in.data().window());
        assertTrue(in.digests().data().containsKey(DATA + "/" + DataVersion.WINDOW_FILE), in.digests().data().keySet().toString());
        assertTrue(in.digests().data().containsKey("listings_input_v1.json"));
        assertFalse(in.digests().data().containsKey("replay_trades_v1.csv"), "v1 재생 파일은 지문에 넣지 않는다");
        // run 지킴은 길이가 다를 때만 본다. 같으면 run이 모델을 부르므로(가짜 키) 여기서 그친다.
        assumeTrue(wf.provMonths() != Window.PROV_MONTHS, "잠정 길이가 엔진과 같으면 run 지킴은 보지 않는다");
        Path file = tmp.resolve("settings_v2.json");
        Files.writeString(file, Fixture.settingsJson(n -> ((ObjectNode) n.get("files")).put("data", DATA).put("out", tmp.resolve("runs").toString())),
                StandardCharsets.UTF_8);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = Main.run(new String[] {"run", file.toString()}, new PrintStream(buf, true, StandardCharsets.UTF_8), EXP, "fake-key");
        String screen = buf.toString(StandardCharsets.UTF_8);
        assertEquals(2, code, screen);
        assertTrue(screen.contains("의 잠정 길이(" + wf.provMonths() + "달)가 엔진의 잠정 길이(2달)와 다르다. 모델을 부르지 않았다"), screen);
        assertFalse(Files.exists(tmp.resolve("runs")), "기록 폴더를 만들지 않는다");
        System.out.println("v2 run 지킴: " + screen.strip());
    }
}
