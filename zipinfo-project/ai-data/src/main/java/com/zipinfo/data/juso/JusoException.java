package com.zipinfo.data.juso;

/** 도로명주소 부르기 실패(파이썬 JusoError). 글에는 키와 주소를 넣지 않는다. */
public final class JusoException extends RuntimeException {
    public JusoException(String message) {
        super(message);
    }
}
