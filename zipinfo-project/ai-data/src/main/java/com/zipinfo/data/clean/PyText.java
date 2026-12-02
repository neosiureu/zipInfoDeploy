package com.zipinfo.data.clean;

import java.math.BigInteger;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 파이썬 글 다루기를 자바로 같게 옮긴 것(설계 b판 2.3). 자바 기본과 다른 곳이 넷이다.
 * <ul>
 * <li>앞뒤 빈칸: 파이썬 str.strip()의 29글자. 자바 strip()은 U+0085·U+00A0·U+2007·U+202F를 남긴다.</li>
 * <li>정렬: 파이썬 sorted는 코드 포인트 차례다. 자바 compareTo는 UTF-16 단위라 BMP 밖 글자에서 다르다.</li>
 * <li>나누기: 파이썬 split(sep)은 끝의 빈 조각을 남긴다. 자바 split은 기본으로 버린다.</li>
 * <li>정수: 파이썬 int는 끝이 없다. 그래서 BigInteger로 읽는다.</li>
 * </ul>
 */
public final class PyText {
    private PyText() {}

    /** 파이썬 str.isspace()가 참인 29글자(3.11·3.12·3.13에서 같음). 모두 U+3000 이하이고 BMP다. */
    static final int[] SPACES = {0x9, 0xa, 0xb, 0xc, 0xd, 0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x85, 0xa0, 0x1680, 0x2000,
            0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009, 0x200a, 0x2028, 0x2029, 0x202f,
            0x205f, 0x3000};
    private static final boolean[] IS_SPACE = new boolean[0x3001];
    private static final Pattern INT = Pattern.compile("-?[0-9]+");

    static {
        for (int c : SPACES) {
            IS_SPACE[c] = true;
        }
    }

    public static boolean isSpace(char c) {
        return c < IS_SPACE.length && IS_SPACE[c];
    }

    /** 파이썬 str.strip(). */
    public static String strip(String s) {
        int b = 0;
        int e = s.length();
        while (b < e && isSpace(s.charAt(b))) {
            b++;
        }
        while (e > b && isSpace(s.charAt(e - 1))) {
            e--;
        }
        return s.substring(b, e);
    }

    /** 파이썬 picker common.norm: NFC로 맞춘 뒤 앞뒤 빈칸을 지운다. */
    public static String norm(String s) {
        return strip(Normalizer.normalize(s, Normalizer.Form.NFC));
    }

    /** 파이썬 sorted의 글 차례(코드 포인트). */
    public static final Comparator<String> CODE_POINTS = PyText::compareCodePoints;

    public static int compareCodePoints(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) {
                return Integer.compare(x, y);
            }
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    /** 파이썬 picker common.code_sorted: NFC로 맞춘 글의 코드 포인트 차례(안정 정렬). */
    public static List<String> codeSorted(Collection<String> items) {
        List<String> out = new ArrayList<>(items);
        out.sort((a, b) -> compareCodePoints(Normalizer.normalize(a, Normalizer.Form.NFC),
                Normalizer.normalize(b, Normalizer.Form.NFC)));
        return out;
    }

    /** 파이썬 s.split(sep). 끝의 빈 조각을 남긴다("a b "는 세 조각, ","는 두 조각). */
    public static String[] split(String s, String sep) {
        return s.split(Pattern.quote(sep), -1);
    }

    /** 파이썬 s.split(sep, 1). */
    public static String[] split1(String s, String sep) {
        return s.split(Pattern.quote(sep), 2);
    }

    /** 파이썬 s[a:b](a, b는 0 이상). 글이 짧으면 있는 만큼만 낸다. */
    public static String slice(String s, int a, int b) {
        int from = Math.min(a, s.length());
        int to = Math.min(Math.max(b, from), s.length());
        return s.substring(from, to);
    }

    /** 파이썬 s[a:]. */
    public static String from(String s, int a) {
        return s.substring(Math.min(a, s.length()));
    }

    /** 파이썬 picker clean.read_int: -?[0-9]+(ASCII 숫자)면 정수, 아니면 null. */
    public static BigInteger readInt(String s) {
        return INT.matcher(s).matches() ? new BigInteger(s) : null;
    }

    /** 파이썬 str.isdigit()로 거른 뒤 int()로 읽는 꼴. 모든 글자가 유니코드 십진 숫자면 값, 아니면 null. */
    public static BigInteger readDigits(String s) {
        if (s.isEmpty() || !s.codePoints().allMatch(Character::isDigit)) {
            return null;
        }
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(c -> b.append((char) ('0' + Character.digit(c, 10))));
        return new BigInteger(b.toString());
    }
}
