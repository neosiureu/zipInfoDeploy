package com.zipinfo.service;

/**
 * 요청이 약속과 다르다(HTTP 400, 7-1 설계 g판 5.1). 거래와 맞지 않는 질문 유형, 맞지 않는 달 수 같은 것이다.
 * 매물 칸의 꼴은 이것이 아니라 {@link Kind#INPUT_SHAPE}다. 글은 정해진 짧은 말이다.
 */
public final class BadRequest extends Exception {
    public BadRequest(String reason) {
        super(reason, null, false, false);
    }
}
