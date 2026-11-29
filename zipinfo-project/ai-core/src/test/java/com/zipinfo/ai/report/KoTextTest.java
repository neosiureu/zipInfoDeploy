package com.zipinfo.ai.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.ai.num.Q;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 그리기 v1·글 검사 v1의 예문 묶음(experiment/prep/tests/data/text_v1.json, 순서 11b-2). 파이썬 prep/textcheck.py가 같은 묶음의 checks를 본다.
 * 시험은 ai-core 폴더에서 돈다(gradle의 시험 작업 폴더). 묶음이 없으면 실패한다.
 */
class KoTextTest {
    static final ObjectMapper M = new ObjectMapper();
    static final Path SET = Path.of("..", "..", "experiment", "prep", "tests", "data", "text_v1.json");

    static JsonNode load() throws Exception {
        assertTrue(Files.exists(SET), "예문 묶음이 없다: " + SET.toAbsolutePath());
        return M.readTree(Files.readString(SET));
    }

    @Test
    void money() throws Exception {
        for (JsonNode c : load().get("money")) {
            Q v = Q.parse(c.get("value").asText());
            String got = c.get("unit").asText().equals("원") ? KoText.moneyWon(v) : KoText.moneyMan(v);
            assertEquals(c.get("want").asText(), got, c.toString());
            assertEquals(List.of(), KoText.check("기준값은 " + got + "입니다.", Set.of()), got);
        }
    }

    @Test
    void display() throws Exception {
        for (JsonNode c : load().get("display")) {
            assertEquals(c.get("want").asText(), KoText.display(Q.parse(c.get("value").asText()), c.get("unit").asText(), c.get("diff").asBoolean()),
                    c.toString());
        }
    }

    @Test
    void render() throws Exception {
        for (JsonNode c : load().get("render")) {
            Map<String, KoText.Slot> slots = new HashMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = c.get("slots").fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                JsonNode s = e.getValue();
                slots.put(e.getKey(), new KoText.Slot(Q.parse(s.get("value").asText()), s.get("unit").asText(), s.path("diff").asBoolean(false),
                        !s.path("missing").asBoolean(false)));
            }
            String name = c.has("name") ? c.get("name").asText() : null;
            assertEquals(c.get("want").asText(), KoText.render(c.get("text").asText(), slots, name), c.get("text").asText());
        }
    }

    @Test
    void followWordsAndSpacedMarks11d() {
        // 순서 11d: 겹친 단위 뒤에 와도 되는 말 열하나, 방향 자리 뒤 빈칸 다음 문장부호(빈칸을 먹는다). 빈칸 뒤 낱말은 그대로 "~고"다(검사기 v2가 잡는다).
        Map<String, KoText.Slot> s = new HashMap<>();
        s.put("가", new KoText.Slot(Q.of(3), "건", false, true));
        s.put("나", new KoText.Slot(Q.of(3), "개월", false, true));
        s.put("다", new KoText.Slot(Q.parse("3.7"), "%", false, true));
        s.put("라", new KoText.Slot(Q.of(35000), "만원", false, true));
        s.put("마", new KoText.Slot(Q.parse("3.7"), "%", true, true));
        s.put("바", new KoText.Slot(Q.parse("-3.7"), "%", true, true));
        s.put("사", new KoText.Slot(Q.of(0), "%", true, true));
        String[][] cases = {
            {"거래는 {가}건뿐입니다.", "거래는 3건뿐입니다."},
            {"거래가 {가}건밖에 없습니다.", "거래가 3건밖에 없습니다."},
            {"{나}개월째 거래가 없습니다.", "3개월째 거래가 없습니다."},
            {"{나}개월마다 바뀝니다.", "3개월마다 바뀝니다."},
            {"{다}%처럼 작습니다.", "3.7%처럼 작습니다."},
            {"{가}건조차 없습니다.", "3건조차 없습니다."},
            {"{가}건마저 줄었습니다.", "3건마저 줄었습니다."},
            {"{라}만원대 매물입니다.", "3억 5,000만원대 매물입니다."},
            {"거래는 {가}건남짓입니다.", "거래는 3건남짓입니다."},
            {"{가}건하고 비슷합니다.", "3건하고 비슷합니다."},
            {"{다}%랑 비슷합니다.", "3.7%랑 비슷합니다."},
            {"기준보다 {마} {마.방향} .", "기준보다 3.7% 비쌉니다."},
            {"기준보다 {바} {바.방향}  !", "기준보다 3.7% 쌉니다!"},
            {"기준과 {사.방향} ?", "기준과 같습니다?"},
            {"기준보다 {마} {마.방향} , 거래는 적습니다.", "기준보다 3.7% 비싸고, 거래는 적습니다."},
            {"기준보다 {마} {마.방향} 거래는 적습니다.", "기준보다 3.7% 비싸고 거래는 적습니다."},
            {"기준보다 {마} {마.방향}.", "기준보다 3.7% 비쌉니다."},
        };
        for (String[] c : cases) {
            assertEquals(c[1], KoText.render(c[0], s, null), c[0]);
            assertEquals(List.of(), KoText.check(c[1], Set.of()), c[1]);
        }
    }

    @Test
    void checks() throws Exception {
        for (JsonNode c : load().get("checks")) {
            Set<String> allowed = KoText.latinWords(c.path("listing").asText(""), c.path("question").asText(""));
            List<String> want = new ArrayList<>();
            c.get("want").forEach(w -> want.add(w.asText()));
            List<String> got = KoText.check(c.get("text").asText(), allowed).stream().map(KoText.Hit::code).toList();
            assertEquals(want, got, c.get("text").asText());
        }
    }

    @Test
    void theSetCoversEveryCode() throws Exception {
        Set<String> codes = new java.util.TreeSet<>();
        load().get("checks").forEach(c -> c.get("want").forEach(w -> codes.add(w.asText())));
        assertEquals(Set.of("BRACE", "UNIT_NO_VALUE", "GARBLED", "QMARK", "REGISTER", "FORMAT"), codes);
    }

    @Test
    void endSoundReadsDigitsAndUnits() {
        assertEquals('r', KoText.endSound("새솔1"));
        assertEquals('v', KoText.endSound("8.3%"));
        assertEquals('v', KoText.endSound("84㎡"));
        assertEquals('c', KoText.endSound("1억 2,300만원"));
        assertEquals('r', KoText.endSound("12개월"));
        assertEquals('c', KoText.endSound("푸른하임(102동)"));
        assertEquals('x', KoText.endSound("ABC"));
    }
}
