package com.zipinfo.service;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.Csv;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 시험이 읽는 얼린 파일(저장소의 experiment). 시험은 작업 폴더가 ai-service라서 ../../experiment다.
 * 시험은 매물 글·주소·지역 코드를 찍지 않는다. 실패 글에도 넣지 않고 수만 댄다.
 */
public final class Frozen {
    public static final Path EXP = Path.of("../../experiment");
    public static final Path LISTINGS = EXP.resolve("frozen/example_listings_v1.csv");
    public static final Path JUSO = EXP.resolve("frozen/juso_road_v1.csv");
    public static final Path JUSO_JIBUN = EXP.resolve("frozen/juso_jibun_v1.csv");
    public static final Path TEMPLATES = EXP.resolve("questions/templates_v0.json");

    private Frozen() {}

    /** 예시 매물 75개(파일 차례). 칸 이름 → 글. */
    public static List<Map<String, String>> listings() throws IOException {
        String first = Files.readAllLines(LISTINGS, StandardCharsets.UTF_8).get(0);
        List<String> header = List.of(first.split(",", -1));
        List<Map<String, String>> out = new ArrayList<>();
        Csv.read(LISTINGS, header, row -> {
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                m.put(header.get(i), row.get(i));
            }
            out.add(m);
        });
        return out;
    }

    /** 얼린 주소 결과(검색어 → 결과 목록). */
    public static AddressBook book() throws IOException {
        return AddressBook.load(JUSO);
    }

    /**
     * 얼린 실제 지번 검색 결과(예시 매물의 juso_query → 결과 목록). picker가 지번 검색어로 받은 결과다.
     * 이 파일에는 siNm·sggNm·emdNm·liNm 칸이 없다. admCd가 법정동·리를 정하므로 도로명 파일에서 admCd로 채운다.
     */
    public static Map<String, List<Map<String, String>>> jibunBook() throws IOException {
        Map<String, Map<String, String>> names = new HashMap<>();
        List<String> roadHeader = AddressBook.HEADER;
        Csv.read(JUSO, roadHeader, row -> {
            if (!row.get(roadHeader.indexOf("seq")).isEmpty()) {
                Map<String, String> n = new HashMap<>();
                for (String k : List.of("siNm", "sggNm", "emdNm", "liNm")) {
                    n.put(k, row.get(roadHeader.indexOf(k)));
                }
                names.putIfAbsent(row.get(roadHeader.indexOf("admCd")), n);
            }
        });
        List<String> header = List.of("query", "page", "seq", "called_at", "total", "admCd", "zipNo", "roadAddrPart1", "mtYn",
                "lnbrMnnm", "lnbrSlno", "bdMgtSn");
        Map<String, List<Map<String, String>>> out = new LinkedHashMap<>();
        Csv.read(JUSO_JIBUN, header, row -> {
            List<Map<String, String>> list = out.computeIfAbsent(row.get(0), k -> new ArrayList<>());
            if (row.get(2).isEmpty()) {
                return;
            }
            Map<String, String> m = new HashMap<>();
            for (int i = 5; i < header.size(); i++) {
                m.put(header.get(i), row.get(i));
            }
            Map<String, String> n = names.get(m.get("admCd"));
            if (n == null) {
                throw new IllegalStateException("도로명 파일에 없는 admCd");
            }
            m.putAll(n);
            list.add(m);
        });
        return out;
    }

    /** prep/expected_v1.txt에 적힌 파일 해시(prep이 만든 파일의 지문). */
    public static String expectedPrep(String name) throws IOException {
        for (String line : Files.readAllLines(EXP.resolve("prep/expected_v1.txt"), StandardCharsets.UTF_8)) {
            String[] cells = line.trim().split("\\s+");
            if (cells.length == 3 && cells[1].equals(name)) {
                return cells[0];
            }
        }
        throw new IOException("expected_v1.txt에 없는 이름");
    }
}
