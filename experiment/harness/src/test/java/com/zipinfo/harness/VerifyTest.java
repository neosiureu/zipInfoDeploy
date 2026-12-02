package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.zipinfo.ai.model.AnthropicModelClient;
import com.zipinfo.ai.model.ModelClient;
import com.zipinfo.ai.model.ModelSession;
import com.zipinfo.ai.model.ModelTurn;
import com.zipinfo.ai.model.UserPart;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 실제 자료 층 1-①: 기록 되살리기 대조(verify). 가짜 API 서버로 실제 기록을 만든 뒤 대 본다.
 * 맞는 기록, 고친 도구 결과(다름), 응답이 모자란 기록(새 요청), 사건이 빠진 기록(사건 많음), 끝 줄만 다른 기록, 끝나지 않은 기록,
 * 지문 칸(code·cards), 되살리기 예외와 기록 문제, 결과 파일 자리.
 * 어느 경우에도 단계 폴더의 파일 목록과 바이트가 그대로이고 가짜 서버에 요청이 가지 않는다.
 */
class VerifyTest {
    FakeAnthropic api;
    final ByteArrayOutputStream screen = new ByteArrayOutputStream();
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

    Path runs() {
        return tmp.resolve("runs");
    }

    Path stage() {
        return runs().resolve("pilot");
    }

    Runner.Clients clients() {
        return (ms, cache, timeout) -> new AnthropicModelClient("test-key", api.url(), ms, timeout, cache);
    }

    Inputs inputs() throws Exception {
        return Fixture.inputs(Files.createTempDirectory(tmp, "data"));
    }

    static RunSettings settings(String... variants) throws Exception {
        return Fixture.settings(n -> {
            Fixture.variants(n, variants);
            Fixture.questions(n, "q001");
        });
    }

    /** 가짜 서버로 실제로 돌려 기록을 만든다. */
    Runner.Result record(Inputs in, RunSettings s) throws Exception {
        return new Runner(in, s, stage(), clients(), x -> { }, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)).run();
    }

    /** 단계 폴더의 모든 파일(하위 폴더 포함): 상대 경로 → SHA-256. */
    Map<String, String> snapshot() throws IOException {
        Map<String, String> m = new TreeMap<>();
        try (Stream<Path> st = Files.walk(stage())) {
            for (Path p : st.filter(Files::isRegularFile).toList()) {
                m.put(stage().relativize(p).toString(), Fingerprint.sha256(Files.readAllBytes(p)));
            }
        }
        return m;
    }

    /** verify를 돌려 결과 줄(머리 뺌)을 돌려준다. 단계 폴더가 그대로이고 요청이 가지 않았고 결과 파일이 LF인지도 본다. */
    List<String> verify(Inputs in, RunSettings s, Runner.Clients c) throws Exception {
        Map<String, String> before = snapshot();
        int requests = api.requestCount();
        Path out = tmp.resolve("verify").resolve("base.tsv");
        assertFalse(Files.exists(out));
        assertEquals(0, Verify.run(in, s, stage(), runs(), out, c, new PrintStream(screen, true, StandardCharsets.UTF_8)));
        assertEquals(before, snapshot());
        assertEquals(requests, api.requestCount());
        String t = Files.readString(out, StandardCharsets.UTF_8);
        assertFalse(t.contains("\r"));
        List<String> lines = t.lines().toList();
        assertEquals(Verify.HEAD, lines.get(0));
        return lines.subList(1, lines.size());
    }

    List<String> lines(String id) throws IOException {
        return Files.readString(stage().resolve(id + ".jsonl"), StandardCharsets.UTF_8).lines().toList();
    }

    void rewrite(String id, List<String> lines) throws IOException {
        Files.writeString(stage().resolve(id + ".jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    static String type(String line) throws IOException {
        return Fixture.M.readTree(line).path("type").asText();
    }

    String shown() {
        return screen.toString(StandardCharsets.UTF_8);
    }

    @Test
    void matchingRecordsReplayWithoutWritingOrSending() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01", "c03");
        Fixture.solve().forEach(api::then);
        Fixture.solve().forEach(api::then);
        assertNull(record(in, s).stop());
        assertEquals(6, api.requestCount());
        assertTrue(Files.exists(stage().resolve(".lock")));
        assertEquals(List.of("c01-q001-r1\tc01\t없음\t맞음\t-\t-\t-\t같음", "c03-q001-r1\tc03\t없음\t맞음\t-\t-\t-\t같음"), verify(in, s, clients()));
        String out = shown();
        assertTrue(out.startsWith("되살리기 대조: 단계 pilot, 기록 2개 (빈 기록 0, 기록 문제 0)\n"), out);
        assertTrue(out.contains("\n칸: 같음 2, 다름 0\n"), out);
        assertTrue(out.contains("\n되살리기: 맞음 2, 어긋남 0, 예외 0, 끝나지 않은 기록 0\n"), out);
        assertTrue(out.contains("\n끝: 같음 2, 다름 0\n"), out);
        assertTrue(out.contains("(줄 3)"), out);
        assertFalse(out.contains("첫 어긋남"), out);
        assertFalse(out.contains(Fixture.Q1.text()), out);
        // 같은 결과 파일에는 다시 쓰지 않는다
        Path again = tmp.resolve("verify").resolve("base.tsv");
        assertThrows(IllegalArgumentException.class,
                () -> Verify.run(in, s, stage(), runs(), again, clients(), new PrintStream(screen, true, StandardCharsets.UTF_8)));
    }

    @Test
    void aChangedToolResultIsTheFirstMismatch() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01");
        Fixture.solve().forEach(api::then);
        record(in, s);
        Path p = stage().resolve("c01-q001-r1.jsonl");
        String t = Files.readString(p, StandardCharsets.UTF_8);
        assertTrue(t.contains("S1.표본수"));
        Files.writeString(p, t.replace("S1.표본수", "S1.표본"), StandardCharsets.UTF_8);
        assertEquals(List.of("c01-q001-r1\tc01\t없음\t어긋남\t다름\t3\ttool\t-"), verify(in, s, clients()));
        assertTrue(shown().contains("\n되살리기: 맞음 0, 어긋남 1, 예외 0, 끝나지 않은 기록 0\n"), shown());
        assertTrue(shown().contains("\n첫 어긋남(까닭·사건): 다름·tool 1\n"), shown());
    }

    @Test
    void aRecordWithTooFewResponsesWouldNeedANewRequest() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01");
        Fixture.solve().forEach(api::then);
        record(in, s);
        List<String> l = lines("c01-q001-r1");
        List<String> types = new ArrayList<>();
        for (String x : l) {
            types.add(type(x));
        }
        assertEquals(List.of("run", "first_message", "response", "tool", "response", "tool", "response", "submit", "accepted", "end"), types);
        // 셋째 응답과 그 뒤의 제출·받아들임을 빼고 끝 줄만 남긴다: 되살리면 셋째 요청을 보내야 한다
        List<String> cut = new ArrayList<>(l.subList(0, 6));
        cut.add(l.get(9));
        rewrite("c01-q001-r1", cut);
        assertEquals(List.of("c01-q001-r1\tc01\t없음\t어긋남\t새 요청\t6\t기록 뒤\t-"), verify(in, s, clients()));
        assertTrue(shown().contains("\n첫 어긋남(까닭·사건): 새 요청·기록 뒤 1\n"), shown());
    }

    @Test
    void anEventMissingFromTheRecordIsAnExtraEvent() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01");
        Fixture.solve().forEach(api::then);
        record(in, s);
        List<String> cut = new ArrayList<>(lines("c01-q001-r1"));
        assertEquals("accepted", type(cut.get(8)));
        cut.remove(8);
        rewrite("c01-q001-r1", cut);
        assertEquals(List.of("c01-q001-r1\tc01\t없음\t어긋남\t사건 많음\t8\t기록 뒤 accepted\t-"), verify(in, s, clients()));
    }

    @Test
    void anEndLineThatDiffersIsMarked() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01", "c03");
        Fixture.solve().forEach(api::then);
        Fixture.solve().forEach(api::then);
        record(in, s);
        List<String> l = new ArrayList<>(lines("c03-q001-r1"));
        String end = l.get(l.size() - 1);
        assertTrue(end.contains("\"turns\":3"), end);
        l.set(l.size() - 1, end.replace("\"turns\":3", "\"turns\":4"));
        rewrite("c03-q001-r1", l);
        assertEquals(List.of("c01-q001-r1\tc01\t없음\t맞음\t-\t-\t-\t같음", "c03-q001-r1\tc03\t없음\t맞음\t-\t-\t-\t다름"), verify(in, s, clients()));
        assertTrue(shown().contains("\n끝: 같음 1, 다름 1\n"), shown());
    }

    @Test
    void anUnfinishedRecordIsCountedAndLeftAsItIs() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01");
        api.then(Fixture.solve().get(0));
        api.then(FakeAnthropic.error(402, "billing_error", "pay", null));
        assertEquals(Control.Kind.RESUME_LATER, record(in, s).stop().kind());
        Path p = stage().resolve("c01-q001-r1.jsonl");
        Files.writeString(p, "{\"type\":\"tool\",\"na", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        assertEquals(List.of("c01-q001-r1\tc01\t없음\t끝나지 않은 기록\t-\t-\t-\t-"), verify(in, s, clients()));
        assertTrue(Files.readString(p, StandardCharsets.UTF_8).endsWith("{\"type\":\"tool\",\"na"));
        assertTrue(shown().contains("\n되살리기: 맞음 0, 어긋남 0, 예외 0, 끝나지 않은 기록 1\n"), shown());
        assertTrue(shown().contains("\n끝: 같음 0, 다름 0\n"), shown());
    }

    @Test
    void changedFingerprintPartsAreListedAndTheReplayStillMatches() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01", "c03");
        Fixture.solve().forEach(api::then);
        Fixture.solve().forEach(api::then);
        record(in, s);
        // 지문의 code 칸만 바뀐 코드(엔진은 그대로): 카드를 쓰는 c03은 카드 칸도 바꿔 둘을 함께 본다
        Inputs other = Fixture.inputs(Files.createTempDirectory(tmp, "d2"), Fixture.digests("CODE2", "CARDS2"), List.of(Fixture.Q1, Fixture.Q2, Fixture.Q9));
        assertEquals(List.of("c01-q001-r1\tc01\tcode\t맞음\t-\t-\t-\t같음", "c03-q001-r1\tc03\tcards·code\t맞음\t-\t-\t-\t같음"),
                verify(other, s, clients()));
        assertTrue(shown().contains("\n칸: 같음 0, 다름 2 (cards·code 1, code 1)\n"), shown());
    }

    @Test
    void replayExceptionsAndRecordProblemsGetTheirOwnRows() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01");
        Fixture.solve().forEach(api::then);
        record(in, s);
        // 손으로 복사한 기록(이름이 머리와 다름), 빈 파일, JSON이 아닌 줄이 든 파일
        Files.copy(stage().resolve("c01-q001-r1.jsonl"), stage().resolve("c01-q001-r9.jsonl"));
        Files.writeString(stage().resolve("c01-q002-r1.jsonl"), "", StandardCharsets.UTF_8);
        Files.writeString(stage().resolve("c03-q001-r1.jsonl"), "{\"type\":\"run\"}\nnot json\n", StandardCharsets.UTF_8);
        ModelClient broken = (system, tools) -> new ModelSession() {
            public ModelTurn send(List<UserPart> parts) {
                throw new IllegalStateException("고장");
            }

            public ModelTurn resend() {
                throw new IllegalStateException("고장");
            }

            public ModelTurn replay(List<UserPart> parts, JsonNode raw, long millis) {
                throw new IllegalStateException("고장");
            }
        };
        assertEquals(List.of("c01-q001-r1\tc01\t없음\t예외\tIllegalStateException\t2\tresponse\t-",
                "c01-q001-r9\tc01\t-\t기록 문제\t이름\t-\t-\t-",
                "c01-q002-r1\t-\t-\t빈 기록\t-\t-\t-\t-",
                "c03-q001-r1\t-\t-\t기록 문제\t읽기\t-\t-\t-"), verify(in, s, (ms, cache, t) -> broken));
        String out = shown();
        assertTrue(out.startsWith("되살리기 대조: 단계 pilot, 기록 4개 (빈 기록 1, 기록 문제 2)\n"), out);
        assertTrue(out.contains("\n칸: 같음 1, 다름 0\n"), out);
        assertTrue(out.contains("\n기록 문제·예외: 기록 문제·이름 1, 기록 문제·읽기 1, 예외·IllegalStateException 1\n"), out);
    }

    @Test
    void theResultFileMustBeOutsideTheRunsFolderAndNew() throws Exception {
        Inputs in = inputs();
        RunSettings s = settings("c01");
        Fixture.solve().forEach(api::then);
        record(in, s);
        Map<String, String> before = snapshot();
        PrintStream ps = new PrintStream(screen, true, StandardCharsets.UTF_8);
        for (Path inside : List.of(runs().resolve("v.tsv"), stage().resolve("v.tsv"), stage().resolve("x").resolve("..").resolve("v.tsv"))) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Verify.run(in, s, stage(), runs(), inside, clients(), ps));
            assertTrue(e.getMessage().startsWith("결과 파일은 기록 폴더("), e.getMessage());
        }
        Path old = tmp.resolve("old.tsv");
        Files.writeString(old, "옛 결과\n", StandardCharsets.UTF_8);
        IllegalArgumentException exists = assertThrows(IllegalArgumentException.class, () -> Verify.run(in, s, stage(), runs(), old, clients(), ps));
        assertTrue(exists.getMessage().startsWith("결과 파일이 이미 있다"), exists.getMessage());
        assertEquals("옛 결과\n", Files.readString(old, StandardCharsets.UTF_8));
        Path none = runs().resolve("no_stage");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Verify.run(in, s, none, runs(), tmp.resolve("n.tsv"), clients(), ps));
        assertTrue(e.getMessage().startsWith("기록 폴더가 없다: "), e.getMessage());
        assertEquals(before, snapshot());
        assertFalse(Files.exists(runs().resolve("v.tsv")));
        assertFalse(Files.exists(stage().resolve("v.tsv")));
        assertFalse(Files.exists(tmp.resolve("n.tsv")));
        assertEquals("", shown());
        assertEquals(3, api.requestCount());
    }
}
