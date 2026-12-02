package com.zipinfo.data.clean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 파이썬(3.11·3.12·3.13)이 낸 값과 대는 글 다루기 시험(설계 b판 2.3 1·2·4·11). */
class PyTextTest {
    @Test
    void stripRemovesEveryPythonSpaceAndNothingElse() {
        for (int c : PyText.SPACES) {
            String s = (char) c + "x" + (char) c;
            assertEquals("x", PyText.strip(s), String.format("U+%04X", c));
        }
        // 자바 strip()이 남기는 넷을 파이썬은 지운다
        assertEquals("x", PyText.strip("\u0085 x  "));
        assertTrue(!" x".strip().equals("x"));
        // 폭 없는 빈칸(U+200B)은 파이썬도 빈칸이 아니다
        assertEquals("​x", PyText.strip("​x"));
        assertEquals("", PyText.strip(" \t\r\n　"));
    }

    @Test
    void normComposesHangulThenStrips() {
        assertEquals("가", PyText.norm("가"));
        assertEquals("가나", PyText.norm("　가나 "));
    }

    @Test
    void sortingIsByCodePoint() {
        String bmp = "Ａ";
        String sup = new String(Character.toChars(0x1F600));
        assertTrue(bmp.compareTo(sup) > 0, "자바 compareTo는 UTF-16 단위다");
        assertTrue(PyText.compareCodePoints(bmp, sup) < 0, "파이썬 sorted는 코드 포인트다");
        assertTrue(PyText.compareCodePoints("ab", "abc") < 0);
        assertEquals(0, PyText.compareCodePoints("", ""));
        assertEquals(List.of("apt_rent", "apt_trade", "offi_rent", "offi_trade", "rh_rent", "rh_trade"),
                PyText.codeSorted(Cleaner.APIS));
    }

    @Test
    void splitKeepsTrailingEmptyPieces() {
        assertEquals(3, PyText.split("a b ", " ").length);
        assertEquals(2, PyText.split(",", ",").length);
        assertEquals(1, PyText.split("", " ").length);
        assertArrayEquals(new String[] {"", "a"}, PyText.split(" a", " "));
        assertArrayEquals(new String[] {"a", "", "b"}, PyText.split("a  b", " "));
        assertArrayEquals(new String[] {"a", "b", ""}, PyText.split("a|b|", "|"));
        assertArrayEquals(new String[] {"a", "b#c"}, PyText.split1("a#b#c", "#"));
    }

    @Test
    void integersAreUnbounded() {
        assertEquals(BigInteger.ZERO, PyText.readInt("-0"));
        assertEquals(BigInteger.valueOf(7), PyText.readInt("007"));
        assertNull(PyText.readInt("+1"));
        assertNull(PyText.readInt("１２"));
        assertNull(PyText.readInt(" 1"));
        assertNull(PyText.readInt(""));
        assertEquals(new BigInteger("99999999999999999999999"), PyText.readInt("99999999999999999999999"));
        assertEquals(BigInteger.valueOf(12), PyText.readDigits("１２"));
        assertEquals(BigInteger.valueOf(3), PyText.readDigits("٣"));
        assertEquals(BigInteger.valueOf(12), PyText.readDigits("0012"));
        assertNull(PyText.readDigits("²"), "파이썬은 isdigit이 참이지만 int에서 멈춘다. 자바는 숫자로 보지 않는다(둘 다 멈춤)");
        assertNull(PyText.readDigits(""));
    }

    @Test
    void readersMatchPython() {
        assertEquals(BigInteger.valueOf(1000), Cleaner.readAmount("1,000"));
        assertEquals(BigInteger.valueOf(5), Cleaner.readAmount(",,5"));
        assertEquals(BigInteger.valueOf(-3), Cleaner.readAmount("-3"));
        for (String s : List.of("1.5", "", "12,34a", " 5")) {
            assertNull(Cleaner.readAmount(s), s);
        }
        for (String s : List.of("84.97", "0.0001", "00.10", "84.9700")) {
            assertTrue(Cleaner.readArea(s), s);
        }
        for (String s : List.of("0", "-1", ".5", "5.", "1e3", "１２")) {
            assertFalse(Cleaner.readArea(s), s);
        }
        String[][] jibun = {{"산 12-3", "산12-3"}, {"0012-03", "12-3"}, {"12-0", "12"}, {"산5", "산5"}, {"산  7", "산7"}};
        for (String[] j : jibun) {
            Object[] r = Cleaner.readJibun(j[0]);
            assertEquals(j[1], Cleaner.jibunText((int) r[0], (BigInteger) r[1], (BigInteger) r[2]), j[0]);
        }
        for (String s : List.of("산", "12-", "1,2", " 12", "12-3-4", "１２")) {
            assertNull(Cleaner.readJibun(s), s);
        }
    }
}
