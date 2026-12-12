package com.zipinfo.service.engine;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.ai.model.CachePolicy;
import com.zipinfo.ai.model.ModelSettings;
import java.io.IOException;

/**
 * 하네스 설정 파일(5-4의 {@code remeasure1_v4.json})에서 일꾼이 쓰는 칸만 읽는다(7-1 설계 g판 4.5).
 * 파일은 켜질 때 지문으로 묶으므로({@link Locks}) 칸의 꼴만 본다. 하네스 {@code RunSettings}와 같은 값인지는 시험이 댄다.
 * <ul>
 * <li>모델 설정: models의 그 모델(max_tokens, thinking, effort)</li>
 * <li>캐시: system, conversation, ttl</li>
 * <li>턴 상한: max_turns</li>
 * <li>단가표: prices</li>
 * </ul>
 * 재시도·시간 초과·동시 수는 설정 파일의 값(하네스용)을 쓰지 않는다. 일꾼 값은 {@link OneRun}에 있다. 모델이 보는 것이 아니다.
 */
public record Settings(String version, ModelSettings model, CachePolicy cache, int maxTurns, Prices prices) {
    static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    /** bytes: 줄 끝을 LF로 맞춘 설정 파일. modelId: 판(c11)의 모델. */
    public static Settings parse(byte[] bytes, String modelId) throws IOException {
        JsonNode n = JSON.readTree(bytes);
        JsonNode m = n.path("models").path(modelId);
        if (!m.isObject()) {
            throw new IOException("설정 models에 판의 모델이 없다");
        }
        ModelSettings.Thinking thinking = switch (m.path("thinking").asText("")) {
            case "adaptive" -> ModelSettings.Thinking.ADAPTIVE;
            case "disabled" -> ModelSettings.Thinking.DISABLED;
            case "omit" -> ModelSettings.Thinking.OMIT;
            default -> throw new IOException("설정의 thinking 꼴");
        };
        JsonNode effort = m.path("effort");
        if (!m.path("max_tokens").isIntegralNumber() || !(effort.isNull() || effort.isTextual())) {
            throw new IOException("설정의 모델 칸 꼴");
        }
        ModelSettings ms = new ModelSettings(modelId, m.get("max_tokens").asLong(), thinking, effort.isNull() ? null : effort.asText());
        JsonNode c = n.path("cache");
        if (!c.path("system").isBoolean() || !c.path("conversation").isBoolean() || !c.path("ttl").isTextual()
                || !n.path("max_turns").isIntegralNumber() || !n.path("version").isTextual()) {
            throw new IOException("설정의 캐시·턴 칸 꼴");
        }
        CachePolicy cache = new CachePolicy(c.get("system").asBoolean(), c.get("conversation").asBoolean(), c.get("ttl").asText());
        Prices prices;
        try {
            prices = Prices.parse(n.get("prices"));
            prices.tier(modelId, 0);
        } catch (IllegalArgumentException e) {
            throw new IOException("설정의 단가표: " + e.getMessage(), e);
        }
        return new Settings(n.get("version").asText(), ms, cache, n.get("max_turns").asInt(), prices);
    }
}
