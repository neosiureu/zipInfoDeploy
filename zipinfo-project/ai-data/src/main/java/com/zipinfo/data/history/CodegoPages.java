package com.zipinfo.data.history;

import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.clean.PyText;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * code.go.kr 법정동 쪽에서 이력 표를 뽑는다(5단계 d판 4절). 파이썬 {@code picker/codego.py}의 parse_page·build_history·
 * write_history를 옮겼다. 같은 쪽이면 같은 바이트의 표가 나온다(얼린 24쪽으로 시험한다).
 * <ul>
 * <li>한 쪽 300행에 다 들어가 쪽 넘김이 없어야 한다. 조회 조건은 폐지 포함 전체, 읍면동 전체다.</li>
 * <li>뽑은 줄 수는 쪽의 '총 N건', 쪽 스크립트의 cnt, 코드 칸 수와 모두 같아야 한다.</li>
 * <li>꼴이 다르면 {@link PageError}다. 글에는 쪽 이름과 칸 이름만 넣는다(코드·이름은 넣지 않는다).</li>
 * </ul>
 */
public final class CodegoPages {
    public static final List<String> HEADER = List.of("code", "name", "created", "abolished", "status", "parent", "page");

    private static final Pattern ROW = Pattern.compile(
            "<td class=\"table_left\">(\\d{10})</td>\\s*"
                    + "<td class=\"table_center01\">([^<]*)</td>\\s*"
                    + "<td class=\"table_center01_11\"><center>([^<]*)</center></td>\\s*"
                    + "<td class=\"table_center01_11\">([^<]*)</td>\\s*"
                    + "<td class=\"table_center01_11\">([^<]*)</td>\\s*"
                    + "<td class=\"table_center01_11\">([^<]*)</td>");
    private static final Pattern CODE_CELL = Pattern.compile("<td class=\"table_left\">\\d{10}</td>");
    private static final Pattern TOTAL = Pattern.compile("총 <strong><font color=\"FF9900\">(\\d+)</font></strong>건");
    private static final Pattern CNT = Pattern.compile("var cnt\\s*=\\s*(\\d+);");
    private static final Pattern SIDO = Pattern.compile("var sidoCd = \"(\\d{2})\";");
    private static final Pattern SGG = Pattern.compile("name=\"reqSggCd\" value=\"([^\"]*)\"");
    private static final Pattern UMD = Pattern.compile("name=\"reqUmdCd\" value=\"([^\"]*)\"");
    private static final Pattern DISUSE = Pattern.compile("name=\"disuseAt\" value=\"(\\w+)\" checked");
    private static final Pattern PAGING = Pattern.compile("paging-item[^']*'>(\\d+)<");
    private static final Pattern PREFIX = Pattern.compile("\\d{2}(\\d{3})?");

    private CodegoPages() {}

    /** 쪽 꼴이 다르다(파이썬 PageError). */
    public static final class PageError extends RuntimeException {
        public PageError(String message) {
            super(message);
        }
    }

    /** 한 줄: code, name, created, abolished, status, parent. */
    public record Row(String code, String name, String created, String abolished, String status, String parent) {}

    /** 한 쪽에서 뽑은 줄과 조회 코드(시도 2자리 또는 시도 + 시군구 5자리). */
    public record Page(String page, String prefix, int total, List<Row> rows) {}

    public static Page parse(String page, String text) {
        String sido = one(SIDO, text, page, "시도 코드");
        String sgg = one(SGG, text, page, "시군구 코드");
        String umd = one(UMD, text, page, "읍면동 코드");
        String disuse = one(DISUSE, text, page, "폐지구분 선택");
        int total = Integer.parseInt(one(TOTAL, text, page, "총 건수"));
        int cnt = Integer.parseInt(one(CNT, text, page, "cnt"));
        List<String> paging = all(PAGING, text);
        if (!paging.equals(List.of("1"))) {
            throw new PageError(page + ": 쪽 넘김이 있다(" + paging.size() + "쪽)");
        }
        if (!disuse.equals("ALL") || !umd.equals("*")) {
            throw new PageError(page + ": 조회 조건이 전체가 아니다");
        }
        String prefix = sido + (sgg.equals("*") ? "" : sgg);
        if (!PREFIX.matcher(prefix).matches()) {
            throw new PageError(page + ": 조회 코드 꼴이 다르다");
        }
        List<Row> rows = new ArrayList<>();
        Matcher m = ROW.matcher(text);
        int raw = 0;
        List<String[]> found = new ArrayList<>();
        while (m.find()) {
            raw++;
            found.add(new String[] {m.group(1), m.group(2), m.group(3), m.group(4), m.group(5), m.group(6)});
        }
        int cells = all(CODE_CELL, text).size();
        if (!(raw == cells && cells == total && total == cnt)) {
            throw new PageError(page + ": 줄 수가 맞지 않는다(뽑은 줄 " + raw + ", 코드 칸 " + cells + ", 총 " + total + ", cnt " + cnt + ")");
        }
        for (String[] f : found) {
            String code = f[0];
            String name = cell(f[1], "이름", page);
            String status = cell(f[2], "폐지구분", page);
            String parent = cell(f[3], "상위지역코드", page);
            String created = cell(f[4], "생성일", page);
            String abolished = cell(f[5], "폐지일", page);
            if (!code.startsWith(prefix)) {
                throw new PageError(page + ": 조회 코드 밖의 코드가 있다");
            }
            if (name.isEmpty()) {
                throw new PageError(page + ": 이름이 빈 줄이 있다");
            }
            if (!status.equals("현존") && !status.equals("폐지")) {
                throw new PageError(page + ": 폐지구분 꼴이 다른 줄이 있다");
            }
            check(parent, "\\d{10}", "상위지역코드", page);
            check(created, "\\d{8}", "생성일", page);
            check(abolished, "\\d{8}", "폐지일", page);
            rows.add(new Row(code, name, created, abolished, status, parent));
        }
        return new Page(page, prefix, total, rows);
    }

    /** 폴더의 *.html 이름(".html" 뺌), 파이썬 code_sorted 차례. */
    public static List<String> pageNames(Path pagesDir) throws IOException {
        try (Stream<Path> s = Files.list(pagesDir)) {
            List<String> files = PyText.codeSorted(s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".html")).toList());
            return files.stream().map(n -> n.substring(0, n.length() - ".html".length())).toList();
        }
    }

    /** 폴더의 *.html을 모두 읽어 이력 표의 줄(머리 빼고)을 낸다. 줄은 코드 차례, page 칸은 그 코드가 나온 쪽들(;로 이음). */
    public static List<List<String>> build(Path pagesDir) throws IOException {
        Map<String, String> pages = new LinkedHashMap<>();
        for (String page : pageNames(pagesDir)) {
            pages.put(page, Files.readString(pagesDir.resolve(page + ".html"), StandardCharsets.UTF_8));
        }
        return build(pages);
    }

    /** 쪽 이름 → 글. 쪽은 파일 이름 차례(파이썬 code_sorted, ".html"을 붙인 이름으로)로 읽는다. 폴더에서 읽을 때와 같은 표가 나온다. */
    public static List<List<String>> build(Map<String, String> pagesByName) {
        List<String> files = PyText.codeSorted(pagesByName.keySet().stream().map(n -> n + ".html").toList());
        Map<String, Row> byCode = new HashMap<>();
        Map<String, List<String>> pagesOf = new HashMap<>();
        for (String fn : files) {
            String page = fn.substring(0, fn.length() - ".html".length());
            String text = pagesByName.get(page);
            for (Row r : parse(page, text).rows()) {
                Row seen = byCode.get(r.code());
                if (seen != null) {
                    if (!seen.equals(r)) {
                        throw new PageError("한 코드가 두 쪽에 다르게 나온다: " + String.join(", ", pagesOf.get(r.code())) + ", " + page);
                    }
                    pagesOf.get(r.code()).add(page);
                } else {
                    byCode.put(r.code(), r);
                    pagesOf.put(r.code(), new ArrayList<>(List.of(page)));
                }
            }
        }
        List<List<String>> out = new ArrayList<>();
        for (String code : PyText.codeSorted(byCode.keySet())) {
            Row r = byCode.get(code);
            out.add(List.of(code, r.name(), r.created(), r.abolished(), r.status(), r.parent(),
                    String.join(";", pagesOf.get(code))));
        }
        return out;
    }

    /** 이력 표의 바이트(write_history와 같다: UTF-8, 줄끝 LF, 머리줄 먼저). */
    public static byte[] csv(List<List<String>> rows) {
        StringBuilder b = new StringBuilder(PyCsv.line(HEADER));
        for (List<String> r : rows) {
            b.append(PyCsv.line(r));
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String one(Pattern p, String text, String page, String what) {
        List<String> f = all(p, text);
        if (f.size() != 1) {
            throw new PageError(page + ": " + what + "이 " + f.size() + "개");
        }
        return f.get(0);
    }

    private static List<String> all(Pattern p, String text) {
        List<String> out = new ArrayList<>();
        Matcher m = p.matcher(text);
        while (m.find()) {
            out.add(m.groupCount() >= 1 ? m.group(1) : m.group());
        }
        return out;
    }

    private static String cell(String raw, String what, String page) {
        String v = PyText.strip(raw);
        if (v.equals("&nbsp") || v.equals("&nbsp;")) {
            v = "";
        }
        if (v.contains("&") || v.contains("<") || v.contains(">")) {
            throw new PageError(page + ": " + what + " 칸에 알 수 없는 글자가 있다");
        }
        return v;
    }

    private static void check(String v, String rx, String what, String page) {
        if (!v.isEmpty() && !v.matches(rx)) {
            throw new PageError(page + ": " + what + " 꼴이 다른 줄이 있다");
        }
    }
}
