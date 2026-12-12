package com.zipinfo.service.input;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 검색어의 첫 낱말이 줄인 시도 이름이면 지금 온 이름으로 바꾼다(7-1 설계 g판 4.2의 2). 사이트는 카카오 우편번호 주소를 그대로 저장하고,
 * 그 주소는 시도를 "경기"처럼 줄여 쓴다.
 * <ul>
 * <li>표는 시도마다 한 줄이다: 지금 온 이름, 그리고 그 이름으로 바꿀 줄임말·옛 이름.</li>
 * <li>통합으로 이름이 바뀐 곳은 옛 줄임말과 옛 온 이름도 지금 이름으로 적는다. 옛 온 이름으로 찾으면 0건일 수 있다.</li>
 * <li>"광주시"는 넣지 않는다. 경기도 광주시와 헷갈린다.</li>
 * <li>표에 없는 첫 낱말은 그대로 둔다. 표는 검색어만 바꾸고, 결과 고르기는 우편번호와 꼬리로 한다. 그래서 표가 낡아도 고르는 땅은 같다.
 *     0건이면 첫 낱말을 뗀 검색어로 한 번 더 찾는다({@link Addresses}).</li>
 * </ul>
 */
final class Sido {
    private static final Map<String, String> TO_FULL = new HashMap<>();
    private static final Map<String, List<String>> LINES = new LinkedHashMap<>();

    static {
        line("서울특별시", "서울", "서울시");
        line("부산광역시", "부산", "부산시");
        line("대구광역시", "대구", "대구시");
        line("인천광역시", "인천", "인천시");
        line("전남광주통합특별시", "광주", "광주광역시", "전남", "전라남도");
        line("대전광역시", "대전", "대전시");
        line("울산광역시", "울산", "울산시");
        line("세종특별자치시", "세종", "세종시");
        line("경기도", "경기");
        line("강원특별자치도", "강원", "강원도");
        line("충청북도", "충북");
        line("충청남도", "충남");
        line("전북특별자치도", "전북", "전라북도");
        line("경상북도", "경북");
        line("경상남도", "경남");
        line("제주특별자치도", "제주", "제주도");
    }

    private Sido() {}

    private static void line(String full, String... others) {
        for (String o : others) {
            if (TO_FULL.put(o, full) != null) {
                throw new IllegalStateException("시도 표에 같은 낱말이 둘이다");
            }
        }
        if (LINES.put(full, List.of(others)) != null) {
            throw new IllegalStateException("시도 표에 같은 시도가 둘이다");
        }
    }

    /** 그 시도 줄의 줄임말·옛 이름(표 차례). 표에 없는 시도면 빈 목록. 시험이 표에서 줄인 꼴을 만드는 데 쓴다. */
    static List<String> others(String full) {
        return new ArrayList<>(LINES.getOrDefault(full, List.of()));
    }

    /** 다듬은 검색어(빈칸 하나로 나뉨)의 첫 낱말을 바꾼다. 표에 없으면 그대로다. */
    static String expand(String query) {
        int sp = query.indexOf(' ');
        String first = sp < 0 ? query : query.substring(0, sp);
        String full = TO_FULL.get(first);
        if (full == null) {
            return query;
        }
        return sp < 0 ? full : full + query.substring(sp);
    }
}
