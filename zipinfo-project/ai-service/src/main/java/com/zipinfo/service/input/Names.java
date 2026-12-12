package com.zipinfo.service.input;

import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import java.text.Normalizer;

/**
 * 매물 이름 꼴(7-1 설계 g판 4.3). 이름은 사용자가 쓴 글인데 모델에 그대로 가므로, 실험 75개에 나온 글자 갈래만 받는다.
 * <ul>
 * <li>다듬기: NFC로 맞추고 앞뒤 빈칸을 뗀다. 가운데 빈칸은 그대로 둔다.</li>
 * <li>받는 글자: 한글 음절, 아스키 숫자·영문, 빈칸(U+0020), 괄호, 쉼표, 하이픈, 로마 숫자(U+2160~217F).
 *     그 밖(제어 문자, 줄바꿈, 꺾쇠, 중괄호, 따옴표, 역빗금, 자모, 이모지 같은 것)이 들면 {@link Kind#INPUT_SHAPE}다.</li>
 * <li>길이: 다듬은 뒤 1~30자. DB는 50자까지 받는다.</li>
 * </ul>
 */
public final class Names {
    public static final int MAX = 30;

    private Names() {}

    /** 다듬은 이름. 꼴이 다르면 INPUT_SHAPE. */
    public static String clean(String raw) throws Refusal {
        String s = Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC).strip();
        if (s.isEmpty() || s.length() > MAX) {
            throw Refusal.of(Kind.INPUT_SHAPE, "이름 길이");
        }
        for (int i = 0; i < s.length(); i++) {
            if (!allowed(s.charAt(i))) {
                throw Refusal.of(Kind.INPUT_SHAPE, "이름 글자");
            }
        }
        return s;
    }

    static boolean allowed(char c) {
        return (c >= '가' && c <= '힣')
                || (c >= '0' && c <= '9')
                || (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || c == ' ' || c == '(' || c == ')' || c == ',' || c == '-'
                || (c >= 'Ⅰ' && c <= 'ⅿ');
    }
}
