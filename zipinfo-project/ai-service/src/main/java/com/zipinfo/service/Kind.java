package com.zipinfo.service;

/**
 * 일을 하지 않거나 끝내지 못한 갈래(7-1 설계 g판 4.9). 사용자 화면 말은 백엔드가 붙인다(8번에서 다듬는다).
 * 앞의 넷은 모델을 부르기 전에 막는 갈래다.
 */
public enum Kind {
    /** 판에 없는 시군구, 셋 밖의 매물 종류. */
    OUT_OF_SCOPE,
    /** 이름·주소·수·날짜 꼴이 실험 밖이다. */
    INPUT_SHAPE,
    /** 꼭 맞는 땅이 하나가 아니다. */
    ADDRESS_UNRESOLVED,
    /** 판이 없다(첫 make 전). */
    NO_VERSION,
    /** 하루 돈 상한(일꾼). 사용자별 하루 횟수는 백엔드가 같은 갈래로 낸다. */
    LIMIT,
    /** 기다리는 줄이 찼다. */
    BUSY,
    /** 잠시 뒤 다시: 주소 API 실패, 모델 오류(RETRY 갈래)의 재시도를 다 씀, 한 실행 3분. 속 까닭은 {@link Refusal#cause()}다. */
    RETRY_LATER,
    /** 기다려도 풀리지 않는 모델 오류. 일꾼이 새 일을 받지 않는다. */
    PAUSED,
    /** 끝 꼴이 SUBMITTED가 아니다. */
    NO_ANSWER
}
