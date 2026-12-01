package com.zipinfo.ai.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 순서 12 검사기 v3의 세 코드(Checker.reportCodes)를 파이썬 채점(prep score.report_codes)과 같은 예문 묶음(experiment/prep/tests/data/rules_v3.json)으로
 * 시험한다. 묶음의 want는 파이썬이 그 글로 낸 값이다(앞뒤 글자까지 고정한 글). 값(RuleWords)이 채점 설정과 카드와 같은지도 본다.
 */
class RulesV3Test {
    static final ObjectMapper M = new ObjectMapper();
    static final Path EXP = Path.of("..", "..", "experiment");
    static final Path SET = EXP.resolve("prep/tests/data/rules_v3.json");

    static String nfc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    static List<String> texts(JsonNode a) {
        List<String> out = new ArrayList<>();
        a.forEach(x -> out.add(nfc(x.asText())));
        return out;
    }

    @Test
    void everyCaseGivesTheSameCodesAsPython() throws Exception {
        assertTrue(Files.exists(SET), "예문 묶음이 없다: " + SET.toAbsolutePath());
        JsonNode doc = M.readTree(Files.readString(SET));
        int n = 0;
        for (JsonNode c : doc.get("cases")) {
            List<String> got = Checker.reportCodes(Report.parse(c.get("input"))).stream().map(Finding::code).toList();
            List<String> want = new ArrayList<>();
            c.get("want").forEach(x -> want.add(x.asText()));
            assertEquals(want, got, c.get("name").asText());
            n++;
        }
        assertEquals(670, n);
    }

    @Test
    void theWhitespaceIsPythons() throws Exception {
        JsonNode doc = M.readTree(Files.readString(SET));
        List<Integer> want = new ArrayList<>();
        doc.get("python_space").forEach(x -> want.add(x.asInt()));
        List<Integer> got = Checker.PY_SPACE.chars().boxed().toList();
        assertEquals(want, got, "PY_SPACE는 파이썬 str.isspace의 29자와 같은 차례다");
        assertEquals(29, got.size());
        // v1·v2 코드가 쓰는 자바 정의와는 다르다(경계 8자)
        assertEquals(List.of(0x1C, 0x1D, 0x1E, 0x1F, 0x85, 0xA0, 0x2007, 0x202F),
                got.stream().filter(c -> !Pattern.compile("\\s", Pattern.UNICODE_CHARACTER_CLASS).matcher(Character.toString(c)).matches()
                        || !Character.isWhitespace(c)).toList());
    }

    @Test
    void directionWordsAreTheScoringConfig() throws Exception {
        List<Path> configs;
        try (Stream<Path> s = Files.list(EXP.resolve("prep"))) {
            configs = s.filter(p -> p.getFileName().toString().matches("score_v3.*\\.json")).sorted().toList();
        }
        assertEquals(3, configs.size(), "score_v3.json·score_v3_main.json·score_v3_pilot3.json");
        for (Path p : configs) {
            JsonNode d = M.readTree(Files.readString(p)).get("direction");
            JsonNode hl = d.get("high_low");
            String w = p.getFileName().toString();
            assertEquals(RuleWords.DIRECTION_WORDS, texts(d.get("words")), w);
            assertEquals(RuleWords.HIGH_LOW_CHARS, texts(hl.get("chars")), w);
            assertEquals(RuleWords.MARKERS, texts(hl.get("markers")), w);
            assertEquals(RuleWords.EXCEPT, texts(hl.get("except")), w);
            assertEquals(RuleWords.WINDOW, hl.get("window").asInt(), w);
            assertEquals(RuleWords.NEXT_NOT, nfc(hl.get("next_not").asText()), w);
        }
        for (List<String> l : List.of(RuleWords.DIRECTION_WORDS, RuleWords.HIGH_LOW_CHARS, RuleWords.MARKERS, RuleWords.EXCEPT, RuleWords.FORBIDDEN)) {
            assertEquals(l.stream().map(RulesV3Test::nfc).toList(), l, "값은 NFC로 적는다");
        }
    }

    @Test
    void forbiddenWordsAreTheCardLine() throws Exception {
        // score.forbidden_words와 같은 읽기: NFC, "## 사용법" 뒤의 "1. 쓰지 않는 말: …" 줄, 쉼표로 가르고 앞뒤 공백(파이썬 strip)을 뗀다.
        String text = nfc(Files.readString(EXP.resolve("cards/v1/K10.md")).replace("\r\n", "\n"));
        String[] part = text.split("## 사용법", 2);
        assertEquals(2, part.length);
        Matcher m = Pattern.compile("^1\\. 쓰지 않는 말: (.+?)\\s*$", Pattern.MULTILINE).matcher(part[1]);
        assertTrue(m.find());
        List<String> words = new ArrayList<>();
        for (String w : m.group(1).split(",")) {
            String s = pyStrip(w);
            if (!s.isEmpty()) {
                words.add(s);
            }
        }
        assertEquals(RuleWords.FORBIDDEN, words);
        assertEquals(13, words.size());
        assertEquals(List.of("오를 것", "내릴 것", "떨어질 것"), words.stream().filter(w -> w.contains(" ")).toList());
    }

    static String pyStrip(String s) {
        int i = 0;
        int j = s.length();
        while (i < j && Checker.PY_SPACE.indexOf(s.charAt(i)) >= 0) {
            i++;
        }
        while (j > i && Checker.PY_SPACE.indexOf(s.charAt(j - 1)) >= 0) {
            j--;
        }
        return s.substring(i, j);
    }
}
