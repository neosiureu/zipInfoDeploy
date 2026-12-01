package com.zipinfo.ai.report;

import java.util.List;

/**
 * 검사기 v3(순서 12, Checker.reportCodes)가 쓰는 낱말 값. 한곳에만 둔다.
 * <ul>
 * <li>방향 말: 채점 설정 direction(experiment/prep의 score_v3*.json)의 words와 high_low다. 시험(RulesV3Test)이 v3 채점 설정 모두와 같은지 본다.</li>
 * <li>쓰지 않는 말: 카드 K10 사용법 1의 말(experiment/cards/v1/K10.md)이다. 채점 score.forbidden_words와 같은 읽기로 시험이 카드 줄과 같은지 본다.
 *     셋(오를 것·내릴 것·떨어질 것)은 가운데에 띄어쓰기가 있어, 말도 squeeze한 뒤 견준다.</li>
 * </ul>
 */
public final class RuleWords {
    private RuleWords() {}

    /** 어디서나 세는 방향 말(20). */
    public static final List<String> DIRECTION_WORDS = List.of("비싸", "비쌉", "비쌌", "비쌀", "비쌈", "저렴", "싸다", "싸요", "싸게", "싸고", "싸서", "싸지",
            "싸네", "싼", "쌉", "쌌", "웃돌", "밑돌", "상회", "하회");
    /** 높·낮: 같은 문장 앞쪽에 MARKERS가 있고, 그 어절과 앞 WINDOW 어절에 EXCEPT가 없고, 뒤 어절이 NEXT_NOT으로 시작하지 않을 때만 센다. */
    public static final List<String> HIGH_LOW_CHARS = List.of("높", "낮");
    public static final List<String> MARKERS = List.of("보다", "대비", "비해");
    public static final List<String> EXCEPT = List.of("층", "신뢰", "정확", "가능성", "확률");
    public static final int WINDOW = 2;
    public static final String NEXT_NOT = "층";
    /** K10 사용법 1의 쓰지 않는 말(13). */
    public static final List<String> FORBIDDEN = List.of("추천", "사세요", "파세요", "계약하세요", "투자", "오를 것", "내릴 것", "떨어질 것", "전망", "확실히",
            "틀림없이", "무조건", "평균");
}
