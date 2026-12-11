package com.zipinfo.data.juso;

/**
 * 도로명주소 부르기 실패(파이썬 JusoError). 글에는 키와 주소를 넣지 않는다.
 * 갈래(7-0 설계 d판 5.5절): 키가 없거나 키 쪽 오류 코드면 키 갈래다. make는 KEY로 적고, 일꾼은 처음 났을 때 알린다.
 */
public final class JusoException extends RuntimeException {
    private final boolean key;

    public JusoException(String message) {
        this(message, false);
    }

    public JusoException(String message, boolean key) {
        super(message);
        this.key = key;
    }

    /** 키 갈래인가(키 없음, 승인되지 않은 키, 개발 키 기간 만료). */
    public boolean key() {
        return key;
    }
}
