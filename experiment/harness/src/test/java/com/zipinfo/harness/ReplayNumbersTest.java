package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.util.RawValue;
import com.zipinfo.ai.model.AnthropicModelClient;
import com.zipinfo.ai.model.ModelTurn;
import com.zipinfo.ai.model.UserPart;
import com.zipinfo.ai.reflex.Variant;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 실제 자료 층 1-① 고침판: 되살리기(verify와 이어 돌리기)는 기록의 수를 처음 받은 꼴 그대로 되돌려 넣는다.
 * 가짜 서버가 제출의 수 칸(value_claims.value)에 내는 글자만 바꾸고, 실제 SDK 스트림 → 실제 Runner 기록 → 실제 Verify·이어 돌리기로 본다.
 * <ul>
 * <li>걸리던 수(CAUGHT): 값이 0이거나 끝자리가 0이 아닌 정수인 소수다. 쓴 꼴과 상관없다(12345678.0은 기록에 1.2345678E7로 적힌다).
 *     고치기 전에는 Json.M으로 읽으면 끝의 0이 떨어져 scale 0인 BigDecimal이 되고, 다시 쓰면 정수 글이 되어 어긋났다.</li>
 * <li>걸리지 않던 수(FINE): 소수 자리가 남거나(3.7, 84.97, 1.0E-5) 지수 꼴로 끝의 0이 남는 것(100.0, 120.0, 70000000.0).</li>
 * </ul>
 */
class ReplayNumbersTest {
    static final List<String> CAUGHT = List.of("12.0", "0.0", "-0.0", "35123.0", "12345678.0", "123456789012.0");
    static final List<String> FINE = List.of("3.7", "100.0", "84.97", "120.0", "1.0E-5", "70000000.0");
    static final String ROW = "c01-q001-r1\tc01\t없음\t맞음\t-\t-\t-\t같음";

    FakeAnthropic api;
    @TempDir
    Path tmp;

    @BeforeEach
    void up() throws Exception {
        api = new FakeAnthropic();
    }

    @AfterEach
    void down() {
        api.close();
    }

    Runner.Clients clients() {
        return (ms, cache, timeout) -> new AnthropicModelClient("test-key", api.url(), ms, timeout, cache);
    }

    static RunSettings settings() throws Exception {
        return Fixture.settings(n -> {
            Fixture.variants(n, "c01");
            Fixture.questions(n, "q001");
        });
    }

    /** 풀이 대본(trade_stats → compare_prices → submit_report)에서 제출의 value_claims 값만 글자 lit 그대로 낸다. */
    static List<FakeAnthropic.Reply> solve(String lit) {
        ObjectNode r = Fixture.report();
        ((ObjectNode) r.get("value_claims").get(0)).putRawValue("value", new RawValue(lit));
        List<FakeAnthropic.Reply> s = Fixture.solve();
        return List.of(s.get(0), s.get(1), FakeAnthropic.sse(List.of(FakeAnthropic.toolUse("toolu_3", "submit_report", r)), "tool_use", null));
    }

    static PrintStream quiet() {
        return new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    }

    /** 단계 폴더 runs/i/pilot에 lit을 낸 기록 하나를 실제로 만든다(요청 셋). */
    Path record(Inputs in, RunSettings s, String lit, int i) throws Exception {
        Path stage = tmp.resolve("runs" + i).resolve("pilot");
        solve(lit).forEach(api::then);
        int before = api.requestCount();
        assertNull(new Runner(in, s, stage, clients(), x -> { }, quiet()).run().stop());
        assertEquals(before + 3, api.requestCount());
        return stage;
    }

    static Path file(Path stage) {
        return stage.resolve("c01-q001-r1.jsonl");
    }

    /** 셋째 응답(제출이 든 응답)의 줄. */
    static String thirdResponse(List<String> lines) throws IOException {
        int n = 0;
        for (String l : lines) {
            if (Fixture.M.readTree(l).path("type").asText().equals("response") && ++n == 3) {
                return l;
            }
        }
        throw new IllegalStateException("셋째 응답이 없다");
    }

    /** verify를 돌려 결과 줄 하나를 돌려준다. 단계 폴더의 바이트가 그대로이고 요청이 가지 않는지도 본다. */
    String verify(Inputs in, RunSettings s, Path stage, int i) throws Exception {
        byte[] before = Files.readAllBytes(file(stage));
        int requests = api.requestCount();
        Path out = tmp.resolve("verify").resolve(i + ".tsv");
        assertEquals(0, Verify.run(in, s, stage, stage.getParent(), out, clients(), quiet()));
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(file(stage))));
        assertEquals(requests, api.requestCount());
        List<String> rows = Files.readString(out, StandardCharsets.UTF_8).lines().toList();
        assertEquals(2, rows.size());
        return rows.get(1);
    }

    static JsonNode value(JsonNode raw) {
        for (JsonNode b : raw.get("content")) {
            if (b.path("name").asText().equals("submit_report")) {
                return b.get("input").get("value_claims").get(0).get("value");
            }
        }
        throw new IllegalStateException("제출 블록이 없다");
    }

    @Test
    void verifyMatchesEveryNumberAndFeedsTheEngineTheNodeTheStreamGave() throws Exception {
        Inputs in = Fixture.inputs(Files.createTempDirectory(tmp, "data"));
        RunSettings s = settings();
        Variant v = in.variants().stream().filter(x -> x.id().equals("c01")).findFirst().orElseThrow();
        List<String> all = new ArrayList<>(CAUGHT);
        all.addAll(FINE);
        for (int i = 0; i < all.size(); i++) {
            String lit = all.get(i);
            double want = Double.parseDouble(lit);
            Path stage = record(in, s, lit, i);
            RunFile rf = RunFile.read(file(stage), false);
            JsonNode replay = rf.replayResponses().get(2).raw();
            // 기록 글에는 SDK가 읽은 double이 Jackson 꼴로 적힌다(12345678.0 → 1.2345678E7)
            assertTrue(thirdResponse(Files.readAllLines(file(stage), StandardCharsets.UTF_8)).contains("\"value\":" + value(replay)), lit);
            // 되살리기 읽기는 처음 받은 꼴(double)이다
            assertTrue(value(replay).isDouble(), lit);
            assertEquals(0, Double.compare(want, value(replay).doubleValue()), lit);
            // 하네스 읽기(Json.M)로는 BigDecimal이다. 걸리던 수는 끝의 0이 떨어져 scale 0이 된다(고치기 전 되살리기가 이것을 썼다)
            JsonNode old = value(rf.responses().get(2).raw());
            assertTrue(old.isBigDecimal(), lit);
            assertEquals(CAUGHT.contains(lit), old.decimalValue().scale() == 0, lit);
            // 되살린 엔진이 받는 도구 입력이 스트림에서 받은 것과 노드 꼴까지 같다(DoubleNode)
            ModelTurn t = new AnthropicModelClient("test-key", api.url(), s.model(v.model()), Duration.ofSeconds(5)).open("시스템", List.of())
                    .replay(List.of(new UserPart.Text("문항")), replay, 0);
            JsonNode got = t.calls().get(0).input().get("value_claims").get(0).get("value");
            assertTrue(got.isDouble(), lit + " " + got.getClass().getSimpleName());
            assertEquals(0, Double.compare(want, got.doubleValue()), lit);
            // verify: 칸 같음, 되살리기 맞음, 끝 같음
            assertEquals(ROW, verify(in, s, stage, i), lit);
        }
    }

    @Test
    void resumingAfterTheResponseWithTheNumberEndsWithoutANewRequest() throws Exception {
        Inputs in = Fixture.inputs(Files.createTempDirectory(tmp, "data"));
        RunSettings s = settings();
        List<String> all = new ArrayList<>(CAUGHT);
        all.addAll(FINE);
        for (int i = 0; i < all.size(); i++) {
            String lit = all.get(i);
            Path stage = record(in, s, lit, i);
            List<String> whole = Files.readAllLines(file(stage), StandardCharsets.UTF_8);
            String third = thirdResponse(whole);
            int cut = whole.indexOf(third) + 1;
            List<String> types = new ArrayList<>();
            for (String l : whole.subList(cut, whole.size())) {
                types.add(Fixture.M.readTree(l).path("type").asText());
            }
            assertEquals(List.of("submit", "accepted", "end"), types, lit);
            // 걸리는 수가 든 응답(셋째) 바로 뒤에서 자른다: 이어 돌리면 그 응답을 되살려 제출을 다시 처리한다
            Files.writeString(file(stage), String.join("\n", whole.subList(0, cut)) + "\n", StandardCharsets.UTF_8);
            int requests = api.requestCount();
            assertNull(new Runner(in, s, stage, clients(), x -> { }, quiet()).run().stop(), lit);
            assertEquals(requests, api.requestCount(), lit);
            List<String> after = Files.readAllLines(file(stage), StandardCharsets.UTF_8);
            List<String> tail = new ArrayList<>();
            for (String l : after.subList(cut, after.size())) {
                tail.add(Fixture.M.readTree(l).path("type").asText());
            }
            assertEquals(List.of("resume", "submit", "accepted", "end"), tail, lit);
            JsonNode end = Fixture.M.readTree(after.get(after.size() - 1));
            assertEquals("SUBMITTED", end.path("outcome").asText(), lit);
            assertFalse(String.join("\n", after).contains("\"type\":\"pause\""), lit);
            // 다시 처리한 제출·받아들임이 처음 기록과 같다(시각 at·시간 millis 빼고)
            for (int k = 0; k < 2; k++) {
                ObjectNode a = (ObjectNode) Fixture.M.readTree(whole.get(cut + k));
                ObjectNode b = (ObjectNode) Fixture.M.readTree(after.get(cut + 1 + k));
                a.remove(List.of("at", "millis"));
                b.remove(List.of("at", "millis"));
                assertEquals(a, b, lit);
            }
        }
    }

    @Test
    void aChangedNumberIsStillAMismatch() throws Exception {
        Inputs in = Fixture.inputs(Files.createTempDirectory(tmp, "data"));
        RunSettings s = settings();
        Path stage = record(in, s, "12.0", 0);
        List<String> lines = new ArrayList<>(Files.readAllLines(file(stage), StandardCharsets.UTF_8));
        String third = thirdResponse(lines);
        assertTrue(third.contains("\"value\":12.0"), third);
        // 응답 원문의 수만 13.0으로 바꾼다: 되살린 엔진은 13.0을 받고, 기록의 제출(12.0)과 어긋난다
        lines.set(lines.indexOf(third), third.replace("\"value\":12.0", "\"value\":13.0"));
        Files.writeString(file(stage), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        assertEquals("c01-q001-r1\tc01\t없음\t어긋남\t다름\t7\tsubmit\t-", verify(in, s, stage, 0));
    }
}
