package com.zipinfo.project.ai.model.service;

import java.util.Map;

/**
 * 갈래 → 화면 말(7-1d 설계 b판 8절, 안). 일꾼의 갈래 아홉과 백엔드 갈래 둘(DISABLED, SOLD), 회원 하루 횟수 말이다.
 * 말투는 8번(화면)에서 다듬는다. 모르는 갈래는 "잠시 뒤 다시"다.
 */
public final class AiMessages {
    public static final String RETRY = "잠시 뒤 다시 해 주세요.";
    public static final String MEMBER_LIMIT = "오늘 쓸 수 있는 횟수를 다 썼어요.";

    static final Map<String, String> BY_KIND = Map.ofEntries(
            Map.entry("OUT_OF_SCOPE", "아직 자료가 없는 지역이나 매물 종류예요."),
            Map.entry("INPUT_SHAPE", "이 매물은 AI 비교를 할 수 없어요."),
            Map.entry("ADDRESS_UNRESOLVED", "주소를 확인하지 못했어요."),
            Map.entry("NO_VERSION", "준비 중이에요."),
            Map.entry("LIMIT", "오늘 쓸 수 있는 만큼 다 썼어요."),
            Map.entry("BUSY", "지금 요청이 많아요. 잠시 뒤 다시 해 주세요."),
            Map.entry("RETRY_LATER", RETRY),
            Map.entry("PAUSED", "잠시 쉬고 있어요."),
            Map.entry("NO_ANSWER", "답을 만들지 못했어요."),
            Map.entry("DISABLED", "준비 중이에요."),
            Map.entry("SOLD", "거래가 끝난 매물이에요."));

    private AiMessages() {
    }

    /** 갈래의 화면 말. 모르는 갈래(일꾼이 나중에 더한 것)는 "잠시 뒤 다시"다. */
    public static String of(String kind) {
        return kind == null ? RETRY : BY_KIND.getOrDefault(kind, RETRY);
    }
}
