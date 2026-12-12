package com.zipinfo.service.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 단가표와 돈 셈(7-1 설계 g판 4.5 "돈 세기"). 하네스 {@code Prices}와 같은 셈을 옮긴 것이다(시험 B4가 댄다).
 * ai-core로 옮기지 않는다. 옮기면 요청 지문의 code 칸이 바뀐다.
 * <ul>
 * <li>단은 요청마다 고른다. 그 요청의 프롬프트 토큰(입력 + 캐시 읽기 + 캐시 쓰기)이 단의 상한 이하면 그 단이다. 마지막 단은 상한이 없다.
 *     그래서 10만 토큰을 넘는 요청 하나는 통째로 비싼 단으로 매긴다.</li>
 * <li>캐시 있음: 입력·캐시 읽기·캐시 쓰기(5분·1시간)·출력을 각 단가로 더한다. 일꾼이 쓴 돈은 이것이다.</li>
 * <li>캐시 쓰기의 5분·1시간 나눔은 응답 원문의 usage.cache_creation에서 읽고, 없거나 합이 맞지 않으면 설정의 유지 시간 하나로 본다.</li>
 * </ul>
 */
public record Prices(String date, Map<String, List<Tier>> models) {
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    /** 100만 토큰당 US$. upToPromptTokens가 null이면 위 끝이 없다. */
    public record Tier(Long upToPromptTokens, BigDecimal input, BigDecimal output, BigDecimal cacheRead, BigDecimal cacheWrite5m,
            BigDecimal cacheWrite1h) {}

    /** 요청 하나의 토큰. 캐시 쓰기는 유지 시간마다 나눈다. */
    public record Use(long input, long cacheRead, long write5m, long write1h, long output) {
        public long prompt() {
            return input + cacheRead + write5m + write1h;
        }
    }

    /** 설정 파일의 prices 칸. 꼴이 다르면 IllegalArgumentException(설정 파일은 해시로 묶여 있어 나지 않는다). */
    public static Prices parse(JsonNode n) {
        if (n == null || !n.path("date").isTextual() || !n.path("models").isObject() || n.path("models").isEmpty()) {
            throw new IllegalArgumentException("prices 칸의 꼴");
        }
        Map<String, List<Tier>> models = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : n.get("models").properties()) {
            if (!e.getValue().isArray() || e.getValue().isEmpty()) {
                throw new IllegalArgumentException("prices.models의 단 목록");
            }
            List<Tier> tiers = new ArrayList<>();
            for (JsonNode t : e.getValue()) {
                JsonNode up = t.path("up_to_prompt_tokens");
                Long upTo = up.isNull() ? null : up.isIntegralNumber() && up.asLong() > 0 ? up.asLong() : -1L;
                if (upTo != null && upTo < 0) {
                    throw new IllegalArgumentException("up_to_prompt_tokens는 양의 정수나 null");
                }
                tiers.add(new Tier(upTo, price(t, "input"), price(t, "output"), price(t, "cache_read"), price(t, "cache_write_5m"),
                        price(t, "cache_write_1h")));
            }
            for (int i = 0; i < tiers.size(); i++) {
                Long u = tiers.get(i).upToPromptTokens();
                boolean last = i == tiers.size() - 1;
                if (last != (u == null) || (i > 0 && !last && u <= tiers.get(i - 1).upToPromptTokens())) {
                    throw new IllegalArgumentException("단은 상한이 커지는 차례이고 마지막 단만 상한이 없다");
                }
            }
            models.put(e.getKey(), List.copyOf(tiers));
        }
        return new Prices(n.get("date").asText(), Map.copyOf(models));
    }

    private static BigDecimal price(JsonNode t, String f) {
        JsonNode v = t.get(f);
        if (v == null || !v.isNumber() || v.decimalValue().signum() <= 0) {
            throw new IllegalArgumentException("단가는 양수");
        }
        return new BigDecimal(v.asText());
    }

    public Tier tier(String model, long promptTokens) {
        List<Tier> tiers = models.get(model);
        if (tiers == null) {
            throw new IllegalArgumentException("단가표에 없는 모델");
        }
        for (Tier t : tiers) {
            if (t.upToPromptTokens() == null || promptTokens <= t.upToPromptTokens()) {
                return t;
            }
        }
        throw new IllegalStateException("마지막 단에 상한이 있다");
    }

    /** 캐시 있음 돈(US$). */
    public BigDecimal withCache(String model, Use u) {
        Tier t = tier(model, u.prompt());
        return times(u.input(), t.input()).add(times(u.cacheRead(), t.cacheRead())).add(times(u.write5m(), t.cacheWrite5m()))
                .add(times(u.write1h(), t.cacheWrite1h())).add(times(u.output(), t.output())).divide(MILLION);
    }

    private static BigDecimal times(long tokens, BigDecimal perMillion) {
        return perMillion.multiply(BigDecimal.valueOf(tokens));
    }

    /** 토큰 넷과 응답 원문(raw)으로. */
    public static Use use(long in, long read, long write, long out, JsonNode raw, String ttl) {
        JsonNode cc = raw == null ? null : raw.path("usage").path("cache_creation");
        if (cc != null && cc.isObject()) {
            long w5 = cc.path("ephemeral_5m_input_tokens").asLong(0);
            long w1 = cc.path("ephemeral_1h_input_tokens").asLong(0);
            if (w5 + w1 == write) {
                return new Use(in, read, w5, w1, out);
            }
        }
        return "1h".equals(ttl) ? new Use(in, read, 0, write, out) : new Use(in, read, write, 0, out);
    }
}
