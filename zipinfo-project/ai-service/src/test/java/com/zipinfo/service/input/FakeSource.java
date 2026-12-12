package com.zipinfo.service.input;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.AddressSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 시험용 주소 원천. 넣어 둔 검색어(다듬은 글)면 그 결과를, 아니면 뒤에 둔 원천(얼린 파일)의 결과를 준다. 찾은 검색어를 차례로 적는다.
 * 넣어 둔 결과는 "그 검색어로 API가 이 결과를 준다"는 가정이다. 시험이 보는 것은 일꾼이 결과 가운데 무엇을 고르는가다.
 */
final class FakeSource implements AddressSource {
    private final Map<String, List<Map<String, String>>> answers = new HashMap<>();
    private final AddressSource behind;
    final List<String> asked = new ArrayList<>();
    Supplier<RuntimeException> failure;

    FakeSource(AddressSource behind) {
        this.behind = behind;
    }

    FakeSource() {
        this(null);
    }

    FakeSource put(String query, List<Map<String, String>> rows) {
        answers.put(AddressBook.clean(query), rows);
        return this;
    }

    @Override
    public List<Map<String, String>> lookup(String query) {
        String q = AddressBook.clean(query);
        asked.add(q);
        if (failure != null) {
            throw failure.get();
        }
        if (answers.containsKey(q)) {
            return answers.get(q);
        }
        return behind == null ? null : behind.lookup(q);
    }

    /** 가짜 결과 한 줄(칸 이름은 AddressBook.FIELDS). */
    static Map<String, String> row(String zip, String part1, String adm, String emd, String li, String mt, String bon, String bu,
            String sn) {
        Map<String, String> m = new HashMap<>();
        m.put("admCd", adm);
        m.put("zipNo", zip);
        m.put("roadAddrPart1", part1);
        m.put("siNm", "");
        m.put("sggNm", "");
        m.put("emdNm", emd);
        m.put("liNm", li);
        m.put("mtYn", mt);
        m.put("lnbrMnnm", bon);
        m.put("lnbrSlno", bu);
        m.put("bdMgtSn", sn);
        return m;
    }
}
