package com.zipinfo.data.fetch;

import com.zipinfo.data.Stop;
import com.zipinfo.data.raw.SnapshotZip;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 받은 원문 확인(파이썬 picker snapshot.Snapshot.check를 옮김, 3단계 설계 b판 3.3). 2단계에서 미뤘던 것이다.
 * 문제 목록이 비어야 판을 만든다. 쪽을 읽다가 꼴이 어긋나면(response 아님 등) 2단계 다듬기처럼 멈춘다.
 */
public final class RawCheck {
    public static final String NO_DONE = "완료 표시 없음";
    public static final String NO_PAGE = "응답 없음";
    public static final String GAP = "쪽 번호가 이어지지 않음";
    public static final String TOTALS = "쪽마다 totalCount가 다름";
    public static final String SUM = "읽은 거래 수의 합이 totalCount와 다름";
    public static final String DONE_COUNT = ".done의 수와 다름";
    /** 받는 도중 새 신고로 생길 수 있어, 그 묶음을 다시 받을 문제(b판 3.3). */
    public static final Set<String> REFETCH = Set.of(TOTALS, SUM, DONE_COUNT);
    private static final Pattern DONE_TEXT = Pattern.compile("\\d+\\r?\\n", Pattern.UNICODE_CHARACTER_CLASS);

    public record Problem(String kind, Fetcher.Key key) {}

    public record Result(Map<String, Long> summary, List<Problem> problems) {
        public String summaryLine() {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, Long> e : summary.entrySet()) {
                if (b.length() > 0) {
                    b.append(", ");
                }
                b.append(e.getKey()).append(' ').append(e.getValue());
            }
            return b + ", 문제 " + problems.size();
        }
    }

    private RawCheck() {}

    public static Result check(Path zip, List<String> apis, List<String> codes, List<String> months) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile(), Charset.forName("IBM437"))) {
            List<ZipEntry> entries = new ArrayList<>();
            Set<String> tops = new HashSet<>();
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                entries.add(e);
                tops.add(e.getName().split("/", 2)[0]);
            }
            if (tops.size() != 1) {
                throw new Stop("zip 맨 위 폴더가 하나가 아니다");
            }
            String pre = tops.iterator().next() + "/";
            Map<Fetcher.Key, TreeMap<BigInteger, ZipEntry>> pages = new HashMap<>();
            Map<Fetcher.Key, ZipEntry> done = new HashMap<>();
            long otherRaw = 0;
            for (ZipEntry e : entries) {
                String n = e.getName();
                if (!n.startsWith(pre) || n.endsWith("/")) {
                    continue;
                }
                String inner = n.substring(pre.length());
                if (!inner.startsWith("raw/")) {
                    continue;
                }
                Matcher m = SnapshotZip.PAGE.matcher(inner);
                if (m.matches()) {
                    pages.computeIfAbsent(new Fetcher.Key(m.group(1), m.group(2), m.group(3)), k -> new TreeMap<>())
                            .put(new BigInteger(m.group(4)), e);
                    continue;
                }
                Matcher d = SnapshotZip.DONE.matcher(inner);
                if (d.matches()) {
                    done.put(new Fetcher.Key(d.group(1), d.group(2), d.group(3)), e);
                    continue;
                }
                otherRaw++;
            }
            List<Fetcher.Key> want = Fetcher.keys(apis, codes, months);
            Set<Fetcher.Key> wanted = new HashSet<>(want);
            List<Problem> problems = new ArrayList<>();
            long nPages = 0;
            long nItems = 0;
            for (Fetcher.Key k : want) {
                if (!done.containsKey(k)) {
                    problems.add(new Problem(NO_DONE, k));
                }
                TreeMap<BigInteger, ZipEntry> ps = pages.get(k);
                if (ps == null || ps.isEmpty()) {
                    problems.add(new Problem(NO_PAGE, k));
                    continue;
                }
                BigInteger expect = BigInteger.ONE;
                boolean gap = false;
                for (BigInteger p : ps.keySet()) {
                    if (!p.equals(expect)) {
                        gap = true;
                    }
                    expect = expect.add(BigInteger.ONE);
                }
                if (gap) {
                    problems.add(new Problem(GAP, k));
                }
                Set<BigInteger> totals = new HashSet<>();
                long got = 0;
                for (ZipEntry e : ps.values()) {
                    SnapshotZip.PageData pd = SnapshotZip.readPage(gunzip(zf, e), e.getName().substring(pre.length()));
                    totals.add(pd.total());
                    got += pd.items().size();
                    nPages++;
                }
                nItems += got;
                if (totals.size() != 1) {
                    problems.add(new Problem(TOTALS, k));
                } else if (!BigInteger.valueOf(got).equals(totals.iterator().next())) {
                    problems.add(new Problem(SUM, k));
                }
                if (done.containsKey(k) && doneCount(zf, done.get(k)).compareTo(BigInteger.valueOf(got)) != 0) {
                    problems.add(new Problem(DONE_COUNT, k));
                }
            }
            long extraPages = pages.keySet().stream().filter(k -> !wanted.contains(k)).count();
            long extraDone = done.keySet().stream().filter(k -> !wanted.contains(k)).count();
            Map<String, Long> s = new LinkedHashMap<>();
            s.put("묶음(기대)", (long) want.size());
            s.put("묶음(응답 있음)", want.stream().filter(pages::containsKey).count());
            s.put("묶음(완료 표시)", want.stream().filter(done::containsKey).count());
            s.put("응답 쪽", nPages);
            s.put("거래", nItems);
            s.put("묶음 밖 응답 묶음", extraPages);
            s.put("묶음 밖 완료 표시", extraDone);
            s.put("raw 아래 다른 파일", otherRaw);
            if (extraPages > 0 || extraDone > 0 || otherRaw > 0) {
                problems.add(new Problem("묶음 밖 파일", null));
            }
            return new Result(s, problems);
        }
    }

    private static byte[] gunzip(ZipFile zf, ZipEntry e) throws IOException {
        try (InputStream in = new GZIPInputStream(zf.getInputStream(e))) {
            return in.readAllBytes();
        }
    }

    /** 파이썬 done_count: 글이 숫자와 줄끝(\r?\n)이 아니면 멈춘다. */
    private static BigInteger doneCount(ZipFile zf, ZipEntry e) throws IOException {
        String text;
        try (InputStream in = zf.getInputStream(e)) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!DONE_TEXT.matcher(text).matches()) {
            throw new Stop(".done 꼴이 다르다");
        }
        return new BigInteger(text.strip());
    }
}
