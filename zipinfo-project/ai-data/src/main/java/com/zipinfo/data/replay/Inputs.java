package com.zipinfo.data.replay;

import com.zipinfo.ai.data.Window;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.clean.PyText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** 다듬기에 드는 작은 입력 셋: 시군구 코드 목록, 달 목록, 유효성 표의 영역. */
public final class Inputs {
    private static final Pattern CODE = Pattern.compile("\\d{5}", Pattern.UNICODE_CHARACTER_CLASS);
    /** 파이썬 prep listings.load가 매물 파일에 요구하는 칸. */
    static final List<String> LISTING_NEED = List.of("stockName", "stockAddress", "stockForm", "stockType",
            "stockSellPrice", "stockFeeMonth", "exclusiveArea", "currentFloor", "useApprovalDate", "complex_id", "deal",
            "layer", "split");

    private Inputs() {}

    /**
     * codes_snapshot.txt를 파이썬 picker snapshot.read_codes와 같이 읽고 코드 값 차례로 정렬한다(prep build와 같다).
     * utf-8-sig, 줄은 \r\n·\r·\n, '#' 뒤는 지움, 쉼표 앞 칸만, 다섯 자리(유니코드 숫자), 겹치면 한 번.
     */
    public static List<String> codes(Path path) throws IOException {
        String text = decode(Files.readAllBytes(path), path);
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : lines(text)) {
            String line = PyText.strip(PyText.split1(raw, "#")[0]);
            if (line.isEmpty()) {
                continue;
            }
            String c = PyText.strip(PyText.split(line, ",")[0]);
            if (!CODE.matcher(c).matches()) {
                throw new Stop("지역 코드 꼴이 아니다");
            }
            seen.add(c);
        }
        return PyText.codeSorted(seen);
    }

    private static String decode(byte[] data, Path path) {
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(data)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new Stop(path.getFileName() + ": UTF-8이 아니다");
        }
    }

    /** 파이썬 글 모드(universal newlines)의 줄. 줄끝 글자는 빼지 않는다(뒤에서 strip으로 지운다). */
    static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            int end = i;
            while (end < n && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
                end++;
            }
            if (end < n) {
                end += (text.charAt(end) == '\r' && end + 1 < n && text.charAt(end + 1) == '\n') ? 2 : 1;
            }
            out.add(text.substring(i, end).replace("\r\n", "\n").replace('\r', '\n'));
            i = end;
        }
        return out;
    }

    /** 창의 달 목록(첫 달부터 끝 달까지, YYYYMM). 재생 창이면 202311~202610의 36달이다. */
    public static List<String> months(Window w) {
        List<String> out = new ArrayList<>();
        int y = Integer.parseInt(w.first().substring(0, 4));
        int m = Integer.parseInt(w.first().substring(4));
        int ey = Integer.parseInt(w.last().substring(0, 4));
        int em = Integer.parseInt(w.last().substring(4));
        while (y < ey || (y == ey && m <= em)) {
            out.add(String.format("%04d%02d", y, m));
            m++;
            if (m == 13) {
                y++;
                m = 1;
            }
        }
        return out;
    }

    /**
     * 유효성 표의 영역: 매물 파일의 complex_id 둘째 칸(현재 시군구)을 겹치지 않게 코드 값 차례로(파이썬 prep build).
     * 파이썬 listings.load처럼 요구 칸이 없으면 멈추고, 머리줄보다 짧은 줄이 있으면 멈춘다.
     */
    public static List<String> areas(Path path) throws IOException {
        List<List<String>> all = PyCsv.readAll(path);
        if (all.isEmpty()) {
            throw new Stop("매물 파일: 빈 csv");
        }
        List<String> header = all.get(0);
        List<String> missing = new ArrayList<>();
        for (String h : LISTING_NEED) {
            if (!header.contains(h)) {
                missing.add(h);
            }
        }
        if (!missing.isEmpty()) {
            throw new Stop("매물 파일에 없는 칸: " + String.join(", ", missing));
        }
        Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            idx.put(header.get(i), i);
        }
        Set<String> out = new TreeSet<>(PyText.CODE_POINTS);
        for (List<String> r : all.subList(1, all.size())) {
            if (r.size() < header.size()) {
                throw new Stop("매물 파일: 머리줄보다 짧은 줄이 있다");
            }
            String[] cid = PyText.split(r.get(idx.get("complex_id")), "|");
            if (cid.length < 2) {
                throw new Stop("매물 파일: complex_id 꼴이 다르다");
            }
            out.add(cid[1]);
        }
        return new ArrayList<>(out);
    }
}
