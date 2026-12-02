package com.zipinfo.data.clean;

import com.zipinfo.data.Stop;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 얼린 지번 검색 파일(frozen/juso_jibun_v1.csv)의 재생 구현. 파이썬 picker juso.load와 같은 곳에서 멈춘다.
 * 파일이 없으면 빈 표다(파이썬도 같다). 그러면 첫 검색에서 멈춘다.
 * 3단계의 부르기 구현(juso.LiveJibun)도 쌓는 파일을 이 함수로 다시 읽어 판정한다(파이썬 live 모드와 같은 길).
 */
public final class FrozenJibun implements JibunLookup {
    public static final List<String> HEADER;
    private static final Map<String, Pattern> FORMS = Map.of("admCd", Pattern.compile("[0-9]{10}"), "zipNo",
            Pattern.compile("[0-9]{5}"), "mtYn", Pattern.compile("[01]"), "lnbrMnnm", Pattern.compile("[0-9]+"),
            "lnbrSlno", Pattern.compile("[0-9]+"), "bdMgtSn", Pattern.compile("[0-9]+"));

    static {
        List<String> h = new ArrayList<>(List.of("query", "page", "seq", "called_at", "total"));
        h.addAll(FIELDS);
        HEADER = List.copyOf(h);
    }

    private final Map<String, List<Map<String, String>>> frozen = new LinkedHashMap<>();

    public static FrozenJibun load(Path path) throws IOException {
        FrozenJibun j = new FrozenJibun();
        if (!Files.exists(path)) {
            return j;
        }
        byte[] data = Files.readAllBytes(path);
        if (data.length > 0 && data[data.length - 1] != '\n') {
            throw new Stop(path.getFileName() + ": 마지막 줄이 잘려 있다");
        }
        List<List<String>> rows = PyCsv.parse(PyCsv.decode(data, path.getFileName().toString()));
        if (rows.isEmpty()) {
            return j;
        }
        if (!rows.get(0).equals(HEADER)) {
            throw new Stop(path.getFileName() + ": 머리줄이 다르다");
        }
        Map<String, BigInteger> totals = new HashMap<>();
        for (List<String> r : rows.subList(1, rows.size())) {
            if (r.size() != HEADER.size()) {
                throw new Stop(path.getFileName() + ": 칸 수가 다른 줄이 있다");
            }
            String q = r.get(0);
            BigInteger total = PyText.readDigits(r.get(4));
            if (total == null) {
                throw new Stop(path.getFileName() + ": 결과 수 꼴");
            }
            if (totals.containsKey(q) && !totals.get(q).equals(total)) {
                throw new Stop(path.getFileName() + ": 한 검색어의 결과 수가 줄마다 다르다");
            }
            totals.put(q, total);
            List<Map<String, String>> list = j.frozen.computeIfAbsent(q, k -> new ArrayList<>());
            if (r.get(2).isEmpty()) {
                for (String v : r.subList(5, r.size())) {
                    if (!v.isEmpty()) {
                        throw new Stop(path.getFileName() + ": 0건 줄에 값이 있다");
                    }
                }
                continue;
            }
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < FIELDS.size(); i++) {
                String k = FIELDS.get(i);
                String v = r.get(5 + i);
                boolean bad = k.equals("roadAddrPart1") ? PyText.strip(v).isEmpty() : !FORMS.get(k).matcher(v).matches();
                if (bad) {
                    throw new Stop(path.getFileName() + ": 결과 칸의 꼴이 다른 줄이 있다: " + k);
                }
                m.put(k, v);
            }
            list.add(m);
        }
        for (Map.Entry<String, BigInteger> e : totals.entrySet()) {
            if (!BigInteger.valueOf(j.frozen.get(e.getKey()).size()).equals(e.getValue())) {
                throw new Stop(path.getFileName() + ": 결과 수와 적힌 결과 개수가 다른 검색어가 있다");
            }
        }
        return j;
    }

    /** 얼린 결과 목록. 없는 검색어면 null(부르기 구현이 부를지 정할 때 쓴다). */
    public List<Map<String, String>> find(String query) {
        return frozen.get(query);
    }

    @Override
    public List<Map<String, String>> lookup(String query) {
        List<Map<String, String>> r = frozen.get(query);
        if (r == null) {
            throw new Stop("재생 모드인데 얼린 파일에 없는 검색어가 나왔다");
        }
        return r;
    }
}
