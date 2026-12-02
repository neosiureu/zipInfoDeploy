package com.zipinfo.ai.data;

import java.util.List;
import java.util.Map;

/**
 * 주소 자리(실제 자료 층 1-②): 도로명주소 검색어의 결과. 도구 search_address가 읽는다.
 * <ul>
 * <li>도구는 모델이 준 검색어를 그대로 넘긴다. 구현은 그것을 AddressBook.clean으로 다듬은 글로 찾는다(재생 구현이 그렇게 한다).
 *     도구 결과의 "검색어" 칸도 같은 다듬은 글이다.</li>
 * <li>재생 구현은 AddressBook(얼린 juso_road_v1.csv)이다.</li>
 * <li>구현은 읽기만 하고 여러 스레드에서 불러도 되어야 한다.</li>
 * </ul>
 */
public interface AddressSource {
    /** 결과 목록(한 결과의 칸 이름은 AddressBook.FIELDS). 모르는 검색어면 null이다(도구가 SNAPSHOT_MISS로 돌려준다). */
    List<Map<String, String>> lookup(String query);
}
