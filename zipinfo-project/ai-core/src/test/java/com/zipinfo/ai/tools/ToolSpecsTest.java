package com.zipinfo.ai.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Window;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * strict 제한(01 173줄): 모든 칸 필수, 다른 칸 없음, union·선택 칸 없음. 설명에 사고 과정을 적게 하는 말이 없다.
 * 실제 자료 층 1-②: 재생 창으로 지은 도구 정의가 8820241의 것과 글자·JSON까지 같다.
 */
class ToolSpecsTest {
    /** 도구 정의를 이름·설명·입력 스키마(JSON 글) 차례로 이은 글의 SHA-256. 8820241의 ToolSpecs.all()로 센 값과 댄다. */
    static String digest(List<ToolSpecs.Spec> specs) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (ToolSpecs.Spec s : specs) {
            sb.append(s.name()).append('\n').append(s.description()).append('\n').append(s.inputSchema().toString()).append('\n');
        }
        return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void theReplayWindowBuildsTheOldSpecs() throws Exception {
        List<ToolSpecs.Spec> specs = ToolSpecs.all(DataFiles.WINDOW_V1);
        assertEquals("국토교통부 아파트·연립다세대·오피스텔 실거래 자료(계약 월 202311~202610)에서 한 시군구 코드의 거래를 골라 표본 수와 기준값을 돌려준다. "
                + "api: apt 아파트, rh 연립다세대, offi 오피스텔 / trade 매매, rent 전세·월세. "
                + "dong을 쓰면 그 법정동만 고르고(리는 '읍면 리' 꼴), jibun까지 쓰면 그 지번만 고른다. 둘 다 빈 글이면 시군구 전체다. "
                + "기준값은 고른 거래마다 전용면적 ㎡당 금액을 내어 그 중앙값에 매물 전용면적을 곱한 값(만원)이다. 월세는 보증금·월세·환산 기준값을 낸다. "
                + "값마다 근거 ID(S1.기준 꼴)가 붙는다. 달별 건수는 그 코드로 받은 전체 건수다.", specs.get(1).description());
        assertEquals("AA7C809F5515C3BF9F5381E2E6553A57A99DC811FF6F6511450AB90A1B94E106", digest(specs));
        List<ToolSpecs.Spec> other = ToolSpecs.all(new Window("202401", "202612", 2));
        assertTrue(other.get(1).description().startsWith("국토교통부 아파트·연립다세대·오피스텔 실거래 자료(계약 월 202401~202612)에서 "));
        for (int i = 0; i < specs.size(); i++) {
            if (i != 1) {
                assertEquals(specs.get(i), other.get(i));
            }
        }
    }
    static void walk(JsonNode n, List<String> problems, String where) {
        if (n.has("anyOf") || n.has("oneOf") || n.has("allOf")) {
            problems.add(where + ": union");
        }
        if (n.has("minimum") || n.has("maximum")) {
            problems.add(where + ": 범위");
        }
        if ("object".equals(n.path("type").asText())) {
            List<String> props = new ArrayList<>();
            n.get("properties").fieldNames().forEachRemaining(props::add);
            List<String> req = new ArrayList<>();
            n.get("required").forEach(x -> req.add(x.asText()));
            if (!props.equals(req)) {
                problems.add(where + ": 선택 칸");
            }
            if (!n.path("additionalProperties").isBoolean() || n.get("additionalProperties").asBoolean()) {
                problems.add(where + ": additionalProperties");
            }
            Iterator<String> it = n.get("properties").fieldNames();
            while (it.hasNext()) {
                String f = it.next();
                walk(n.get("properties").get(f), problems, where + "." + f);
            }
        }
        if ("array".equals(n.path("type").asText())) {
            walk(n.get("items"), problems, where + "[]");
        }
    }

    @Test
    void strictSchemasHaveNoOptionalOrUnion() {
        List<String> problems = new ArrayList<>();
        for (ToolSpecs.Spec s : ToolSpecs.all(DataFiles.WINDOW_V1)) {
            walk(s.inputSchema(), problems, s.name());
        }
        assertEquals(List.of(), problems);
        assertEquals(6, ToolSpecs.all(DataFiles.WINDOW_V1).size());
    }

    @Test
    void descriptionsDoNotAskForReasoningOrTellDefaults() {
        for (ToolSpecs.Spec s : ToolSpecs.all(DataFiles.WINDOW_V1)) {
            for (String bad : Set.of("생각", "사고 과정", "단계별", "추론", "12달", "잠정", "기본 기간")) {
                assertFalse(s.description().contains(bad), s.name() + ": " + bad);
            }
        }
        assertTrue(ToolSpecs.all(DataFiles.WINDOW_V1).get(1).description().contains("계약 월 202311~202610"));
    }
}
