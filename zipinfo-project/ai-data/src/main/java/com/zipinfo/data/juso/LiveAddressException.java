package com.zipinfo.data.juso;

/**
 * 매물 주소 검색을 부르다 실패했다(3단계 설계 b판 4.3). 지금 ai-core의 도구는 이것을 잡지 않는다.
 * 모델에 무엇을 줄지('없음'과 '실패'를 가를지)는 7번에서 정한다. 글에는 키와 주소를 넣지 않는다.
 */
public final class LiveAddressException extends RuntimeException {
    public LiveAddressException(String message, Throwable cause) {
        super(message, cause);
    }

    public LiveAddressException(String message) {
        super(message);
    }

    /** 키 갈래인가(까닭이 키 갈래 JusoException일 때, 7-0 설계 d판 5.5절). 일꾼은 처음 났을 때 알린다. */
    public boolean key() {
        return getCause() instanceof JusoException j && j.key();
    }
}
