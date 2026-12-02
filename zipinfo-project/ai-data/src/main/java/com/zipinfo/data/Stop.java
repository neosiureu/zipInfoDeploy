package com.zipinfo.data;

/**
 * 다듬기를 멈추는 까닭. 파이썬이 멈추는 곳(ReplayError, FrozenError, MultiSource, 쪽 꼴 오류)과
 * 자바가 더 엄격한 곳(설계 b판 2.3 10)에서 던진다. 멈추면 결과 폴더를 만들지 않는다.
 * 글에는 땅 이름·거래 값을 넣지 않는다(화면에 나온다).
 */
public final class Stop extends RuntimeException {
    public Stop(String message) {
        super(message);
    }

    public Stop(String message, Throwable cause) {
        super(message, cause);
    }
}
