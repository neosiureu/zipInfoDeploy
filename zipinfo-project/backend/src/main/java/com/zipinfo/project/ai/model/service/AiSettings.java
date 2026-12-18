package com.zipinfo.project.ai.model.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * AI 비교 설정 넷(7-1d 설계 b판 9절)을 글로 받아 스스로 푼다. 스프링이 {@code boolean}·{@code int}로 바꾸다 실패하면 문맥이 서지 않아
 * 사이트 전체가 켜지지 않는다. 그래서 껍데기({@code AiConfig})는 글로만 받고, 꼴이 틀린 값은 여기서 끄거나 기본값으로 바꾼 뒤 알림 줄을 남긴다.
 * <ul>
 * <li>{@code ai.enabled}: true·on·yes·1이면 켬, false·off·no·0·빈 글이면 끔(대소문자와 앞뒤 빈칸은 보지 않는다). 그 밖은 끄고 알린다.</li>
 * <li>{@code ai.daily-per-member}: 1~1000의 정수. 빈 글은 말없이 10, 그 밖의 틀린 값은 10으로 두고 알린다.</li>
 * <li>켰는데 일꾼 주소의 꼴이 틀렸거나 토큰을 쓸 수 없으면 알린다(그때 몸통은 각각 잠시 뒤 다시·DISABLED로 답한다).</li>
 * <li>알림 줄에는 설정 값을 넣지 않는다(토큰이 들 수 있다).</li>
 * </ul>
 */
public record AiSettings(boolean enabled, String url, String token, int perMember, List<String> warnings) {
    public static final int DEFAULT_PER_MEMBER = 10;
    public static final int MAX_PER_MEMBER = 1000;
    static final Set<String> ON = Set.of("true", "on", "yes", "1");
    static final Set<String> OFF = Set.of("false", "off", "no", "0", "");

    public AiSettings {
        warnings = List.copyOf(warnings);
    }

    /** 글 넷을 푼다. null은 빈 글과 같다. */
    public static AiSettings read(String enabled, String url, String token, String perMember) {
        List<String> warn = new ArrayList<>();
        String e = enabled == null ? "" : enabled.trim().toLowerCase(Locale.ROOT);
        boolean on;
        if (ON.contains(e)) {
            on = true;
        } else if (OFF.contains(e)) {
            on = false;
        } else {
            on = false;
            warn.add("AI 비교: ai.enabled(AI_ENABLED) 값을 읽지 못해 끈다");
        }
        int per = DEFAULT_PER_MEMBER;
        String p = perMember == null ? "" : perMember.trim();
        if (!p.isEmpty()) {
            Integer v = null;
            try {
                v = Integer.valueOf(p);
            } catch (NumberFormatException x) {
                v = null;
            }
            if (v == null || v < 1 || v > MAX_PER_MEMBER) {
                warn.add("AI 비교: ai.daily-per-member 값이 1~" + MAX_PER_MEMBER + "의 정수가 아니라 " + DEFAULT_PER_MEMBER + "으로 둔다");
            } else {
                per = v;
            }
        }
        String u = url == null ? "" : url.trim();
        if (on && !WorkerClient.urlUsable(u)) {
            warn.add("AI 비교: ai.worker.url의 꼴이 틀렸다. 부를 때마다 잠시 뒤 다시로 답한다");
        }
        if (on && !WorkerClient.tokenUsable(token)) {
            warn.add("AI 비교: 일꾼 토큰(AI_WORKER_TOKEN)이 비었거나 머리 값으로 쓸 수 없다. DISABLED로 답한다");
        }
        return new AiSettings(on, u, token, per, warn);
    }

    @Override
    public String toString() {
        return "AiSettings[enabled=" + enabled + ", perMember=" + perMember + ", warnings=" + warnings.size() + "]";
    }
}
