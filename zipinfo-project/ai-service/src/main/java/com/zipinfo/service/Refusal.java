package com.zipinfo.service;

/**
 * 일을 하지 않거나 끝내지 못한 까닭(7-1 설계 g판 4.9).
 * <ul>
 * <li>글은 정해진 짧은 말이다. 매물 글·주소·지역 코드·키를 넣지 않는다. 기록과 로그에 그대로 가기 때문이다.</li>
 * <li>정상 갈래라 호출 자리(stack trace)는 담지 않는다.</li>
 * </ul>
 */
public final class Refusal extends Exception {
    /** {@link Kind#RETRY_LATER}의 속 까닭. 기록에 따로 적는다. */
    public enum Cause {
        /** 도로명주소 API를 부르다 실패했다. */
        ADDRESS_CALL,
        /** 모델 오류(RETRY 갈래)의 재시도를 다 썼다. */
        MODEL,
        /** 한 실행 3분을 넘겼다. */
        TIME
    }

    private final Kind kind;
    private final Cause cause;
    private final boolean jusoKey;

    private Refusal(Kind kind, String reason, Cause cause, boolean jusoKey) {
        super(reason, null, false, false);
        this.kind = kind;
        this.cause = cause;
        this.jusoKey = jusoKey;
    }

    /** RETRY_LATER가 아닌 갈래. */
    public static Refusal of(Kind kind, String reason) {
        if (kind == Kind.RETRY_LATER) {
            throw new IllegalArgumentException("RETRY_LATER는 retry로 만든다");
        }
        return new Refusal(kind, reason, null, false);
    }

    /** RETRY_LATER. jusoKey는 까닭이 도로명주소 키 갈래인지다(처음 났을 때 알림 줄 JUSO_KEY를 쓴다, 4.9). */
    public static Refusal retry(Cause cause, String reason, boolean jusoKey) {
        if (cause == null) {
            throw new IllegalArgumentException("RETRY_LATER에는 속 까닭이 있다");
        }
        return new Refusal(Kind.RETRY_LATER, reason, cause, jusoKey);
    }

    public Kind kind() {
        return kind;
    }

    /** RETRY_LATER일 때만 있다. 다른 갈래면 null. */
    public Cause cause() {
        return cause;
    }

    public boolean jusoKey() {
        return jusoKey;
    }

    public String reason() {
        return getMessage();
    }
}
