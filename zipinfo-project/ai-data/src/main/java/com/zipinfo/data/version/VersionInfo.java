package com.zipinfo.data.version;

import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.replay.ReplayBuild;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 판의 {@code version.txt}(3단계 설계 b판 2.1). 판을 다 쓴 뒤 맨 마지막에 쓴다. 줄마다 "이름\t값…"이다.
 * 판 ID, 상태, 명령, 창, 받은 시각(처음·끝), API마다 시도 수, 입력 해시, 코드 판(돌린 jar의 SHA-256), 자바 판,
 * 확인 요약, 셈, 파일마다 SHA-256과 크기. 파일 해시는 줄이기(gzip) 전의 것이다.
 */
public final class VersionInfo {
    public static final String NAME = "version.txt";
    public record FileSum(String sha256, long bytes) {}

    public final Map<String, String> fields = new LinkedHashMap<>();
    public final Map<String, FileSum> files = new LinkedHashMap<>();

    public String id() {
        return fields.get("판");
    }

    public static VersionInfo read(Path file) throws IOException {
        VersionInfo v = new VersionInfo();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f[0].equals("파일") && f.length == 4) {
                long bytes;
                try {
                    bytes = Long.parseLong(f[3]);
                } catch (NumberFormatException e) {
                    throw new IOException(NAME + " 꼴이 다르다");
                }
                v.files.put(f[1], new FileSum(f[2], bytes));
            } else if (f.length >= 2) {
                v.fields.putIfAbsent(f[0], line.substring(f[0].length() + 1));
            }
        }
        if (v.id() == null || v.files.isEmpty()) {
            throw new IOException(NAME + " 꼴이 다르다");
        }
        return v;
    }

    /** names(없으면 모두)를 판 폴더의 파일과 댄다. 크기나 SHA-256이 다르거나 파일이 없으면 IOException. */
    public void verify(Path dir, List<String> names) throws IOException {
        for (String n : names == null ? new ArrayList<>(files.keySet()) : names) {
            FileSum want = files.get(n);
            if (want == null) {
                throw new IOException(NAME + "에 " + n + "이 없다");
            }
            Path p = dir.resolve(n);
            if (!Files.isRegularFile(p)) {
                throw new IOException(n + "이 판 폴더에 없다");
            }
            if (Files.size(p) != want.bytes() || !ReplayBuild.sha256(p).equalsIgnoreCase(want.sha256())) {
                throw new IOException(n + "의 SHA-256이 " + NAME + "와 다르다");
            }
        }
    }

    /** 글로 쓴다. lines는 (이름, 값) 차례, fileNames는 판 폴더 안 파일 이름 차례. */
    public static String text(List<String[]> lines, Path dir, List<String> fileNames) throws IOException {
        StringBuilder b = new StringBuilder("# 실제 자료 층 3단계 판. 이 파일은 판을 다 쓴 뒤 맨 마지막에 쓴다. 파일 해시는 줄이기(gzip) 전의 것이다.\n");
        for (String[] l : lines) {
            b.append(String.join("\t", l)).append('\n');
        }
        for (String n : fileNames) {
            Path p = dir.resolve(n);
            b.append("파일\t").append(n).append('\t').append(ReplayBuild.sha256(p)).append('\t').append(Files.size(p))
                    .append('\n');
        }
        return b.toString();
    }

    /** 돌고 있는 코드의 jar SHA-256. jar가 아니면(시험·IDE의 클래스 폴더) "폴더". */
    public static String codeHash(Class<?> c) {
        try {
            var src = c.getProtectionDomain().getCodeSource();
            if (src == null) {
                return "모름";
            }
            Path p = Path.of(src.getLocation().toURI());
            return Files.isRegularFile(p) ? ReplayBuild.sha256(p) : "폴더";
        } catch (IOException | URISyntaxException | RuntimeException e) {
            return "모름";
        }
    }

    /** 원문 zip의 manifest.csv에서 받은 시각의 처음과 끝. 없으면 "-". */
    public static String[] receivedRange(Path zip) throws IOException {
        String text = entryText(zip, "manifest.csv");
        if (text == null) {
            return new String[] {"-", "-"};
        }
        List<List<String>> rows = PyCsv.parse(text);
        if (rows.isEmpty()) {
            return new String[] {"-", "-"};
        }
        int col = rows.get(0).indexOf("time");
        String first = null;
        String last = null;
        for (List<String> r : rows.subList(1, rows.size())) {
            if (col < 0 || col >= r.size() || r.get(col).isEmpty()) {
                continue;
            }
            String t = r.get(col);
            first = first == null || t.compareTo(first) < 0 ? t : first;
            last = last == null || t.compareTo(last) > 0 ? t : last;
        }
        return new String[] {first == null ? "-" : first, last == null ? "-" : last};
    }

    /** 원문 zip의 calls.log("날짜,api")에서 API마다 시도 수(이 판을 받는 데 쓴 것). */
    public static Map<String, Integer> attempts(Path zip) throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        String text = entryText(zip, "calls.log");
        if (text == null) {
            return out;
        }
        for (String line : text.split("\r?\n")) {
            String[] f = line.strip().split(",", -1);
            if (f.length == 2 && !f[1].isEmpty()) {
                out.merge(f[1], 1, Integer::sum);
            }
        }
        return out;
    }

    /** 맨 위 폴더 바로 아래의 파일 하나(UTF-8 글). 없으면 null. */
    private static String entryText(Path zip, String name) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile(), Charset.forName("IBM437"))) {
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                String[] parts = e.getName().split("/", -1);
                if (parts.length == 2 && parts[1].equals(name)) {
                    try (InputStream in = zf.getInputStream(e)) {
                        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                }
            }
        }
        return null;
    }
}
