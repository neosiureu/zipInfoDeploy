package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 순서 12 실제 답 대조의 하네스 쪽(Recheck): 기록의 모든 제출 사건에 검사기 v3의 세 코드를 걸어 recheck/java.tsv에 쓴다. */
class RecheckTest {
    static final ObjectMapper M = new ObjectMapper();
    @TempDir
    Path tmp;

    static ObjectNode event(String type) {
        return M.createObjectNode().put("type", type).put("at", "2026-12-01T00:00:00Z");
    }

    static ObjectNode submit(ObjectNode input) {
        ObjectNode e = event("submit");
        e.set("input", input);
        e.put("rendered", "그린 글");
        e.putArray("findings");
        return e;
    }

    static void record(Path dir, String id, ObjectNode... events) throws Exception {
        List<String> lines = new ArrayList<>();
        lines.add(event("run").put("run_id", id).toString());
        for (ObjectNode e : events) {
            lines.add(e.toString());
        }
        Files.writeString(dir.resolve(id + ".jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    /** 세 기록: 막힌 제출 뒤 받아들인 제출, 받아들인 제출 하나, 받아들이지 않고 끝난 제출 하나. */
    static Path stage(Path root) throws Exception {
        Path dir = root.resolve("runs").resolve("rc");
        Files.createDirectories(dir.resolve("score"));
        ObjectNode bad = Fixture.report().put("text", "이 매물은 주변보다 {가} {가.방향}. 투자 전망은 말하지 않습니다.");
        ((ObjectNode) bad.get("value_claims").get(0)).put("source", "매물");
        ObjectNode lit = Fixture.report().put("text", "이 매물은 기준보다 저렴합니다. {가} {가.방향}.");
        record(dir, "c02-q001-r1", submit(bad), event("hook"), event("tool").put("error_code", "REJECTED"), submit(Fixture.report()),
                event("accepted"), event("end"));
        record(dir, "c11-q002-r1", submit(lit), event("accepted"), event("end"));
        record(dir, "c12-q003-r1", submit(bad), event("end"));
        Files.writeString(dir.resolve("notes.txt"), "기록이 아니다\n", StandardCharsets.UTF_8);
        return dir;
    }

    @Test
    void everySubmissionGetsTheThreeCodes() throws Exception {
        Path dir = stage(tmp);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        assertEquals(0, Recheck.run(dir, new PrintStream(b, true, StandardCharsets.UTF_8)));
        assertEquals(Recheck.HEAD + "\n"
                + "c02-q001-r1\t1\t1\t0\t1\t0\n"
                + "c02-q001-r1\t2\t0\t0\t0\t1\n"
                + "c11-q002-r1\t1\t0\t1\t0\t1\n"
                + "c12-q003-r1\t1\t1\t0\t1\t0\n", Files.readString(dir.resolve("recheck/java.tsv"), StandardCharsets.UTF_8));
        String out = b.toString(StandardCharsets.UTF_8);
        assertEquals(List.of("recheck(검사기 v3 세 코드): 기록 3개, 제출 4개(받아들인 것 2개). 코드가 난 제출 FORBIDDEN 2 · LITERAL_DIRECTION 1 · SOURCE 2, "
                + "받아들인 제출 FORBIDDEN 0 · LITERAL_DIRECTION 1 · SOURCE 0", "rc/recheck/java.tsv를 썼다. prep recheck로 파이썬과 댄다"), out.lines().toList());
        assertFalse(out.contains("투자") || out.contains("저렴"), "글은 찍지 않는다");
    }

    @Test
    void theCommandReadsOnlyTheSettingsAndTheRecords() throws Exception {
        Path dir = stage(tmp);
        ObjectNode s = (ObjectNode) M.readTree(Files.readString(Fixture.EXP.resolve("harness/settings/pilot_v0.json"), StandardCharsets.UTF_8));
        s.put("stage", "rc");
        ((ObjectNode) s.get("files")).put("out", "runs").put("questions", "없는/문항.json").put("cards", "없는/카드");
        Path settings = tmp.resolve("rc.json");
        Files.writeString(settings, s.toString(), StandardCharsets.UTF_8);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int code = Main.run(new String[] {"recheck", settings.toString()}, new PrintStream(b, true, StandardCharsets.UTF_8), tmp, null);
        assertEquals(0, code, b.toString(StandardCharsets.UTF_8));
        assertTrue(Files.exists(dir.resolve("recheck/java.tsv")));
        assertFalse(Files.exists(dir.resolve("plan.txt")), "plan.txt는 쓰지 않는다");
    }

    @Test
    void anUnreadableSubmissionStops() throws Exception {
        Path dir = tmp.resolve("runs").resolve("rc");
        Files.createDirectories(dir);
        ObjectNode broken = Fixture.report();
        broken.remove("text");
        record(dir, "c02-q009-r1", submit(broken), event("end"));
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ObjectNode s = (ObjectNode) M.readTree(Files.readString(Fixture.EXP.resolve("harness/settings/pilot_v0.json"), StandardCharsets.UTF_8));
        s.put("stage", "rc");
        ((ObjectNode) s.get("files")).put("out", "runs");
        Path settings = tmp.resolve("rc.json");
        Files.writeString(settings, s.toString(), StandardCharsets.UTF_8);
        assertEquals(2, Main.run(new String[] {"recheck", settings.toString()}, new PrintStream(b, true, StandardCharsets.UTF_8), tmp, null));
        assertTrue(b.toString(StandardCharsets.UTF_8).contains("c02-q009-r1의 1번째 제출을 읽지 못했다"), b.toString(StandardCharsets.UTF_8));
        assertFalse(Files.exists(dir.resolve("recheck/java.tsv")));
    }
}
