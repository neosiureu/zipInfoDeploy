package com.zipinfo.data.clean;

import java.util.List;
import java.util.Map;

/**
 * 지번 검색(도로명주소 API, 규칙 v1 7절)의 결과. 다듬기가 도로명주소로 현재 코드를 정할 때만 쓴다.
 * 검색어는 글자 그대로 찾는다(파이썬 juso.Juso.lookup). 1-②의 도구용 주소 자리(AddressSource)는 검색어를 다듬어 찾으므로 쓰지 않는다.
 * 재생 구현은 {@link FrozenJibun}이다. 3단계의 부르기 구현이 같은 자리를 채운다.
 */
public interface JibunLookup {
    /** 칸 일곱: admCd, zipNo, roadAddrPart1, mtYn, lnbrMnnm, lnbrSlno, bdMgtSn. */
    List<String> FIELDS = List.of("admCd", "zipNo", "roadAddrPart1", "mtYn", "lnbrMnnm", "lnbrSlno", "bdMgtSn");

    /** 검색어 하나의 결과 전부. 재생 구현은 얼리지 않은 검색어면 멈춘다(파이썬 FrozenError). */
    List<Map<String, String>> lookup(String query);
}
