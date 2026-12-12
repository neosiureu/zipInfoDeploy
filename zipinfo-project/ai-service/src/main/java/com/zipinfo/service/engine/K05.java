package com.zipinfo.service.engine;

import com.zipinfo.ai.cards.Card;
import com.zipinfo.ai.cards.Cards;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 카드 K05 핵심이 말하는 잠정 길이("마지막 세 달" → 3). 하네스 {@code DataVersion.cardProvMonths}를 옮긴 것이다(시험 B5가 댄다).
 * 켜질 때와 판을 바꿀 때, 이 길이가 판(창)의 잠정 길이와 같아야 한다(7-1 설계 g판 4.7). 카드가 가르치는 잠정과 검사기가 보는 잠정이
 * 어긋난 채로 모델을 부르지 않게 한다.
 */
public final class K05 {
    static final List<String> KO_COUNT = List.of("한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉", "열", "열한", "열두");
    private static final Pattern LENGTH = Pattern.compile("마지막 (" + String.join("|", KO_COUNT) + ") 달");

    private K05() {}

    /** K05가 없거나 그 말이 하나가 아니면 0. */
    public static int months(Cards cards) {
        Card k = cards.all().stream().filter(c -> c.id().equals("K05")).findFirst().orElse(null);
        if (k == null) {
            return 0;
        }
        Matcher m = LENGTH.matcher(k.core());
        int n = 0;
        int found = 0;
        while (m.find()) {
            n = KO_COUNT.indexOf(m.group(1)) + 1;
            found++;
        }
        return found == 1 ? n : 0;
    }
}
