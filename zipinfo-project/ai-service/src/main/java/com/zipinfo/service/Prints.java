package com.zipinfo.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 파일 지문: 줄 끝을 LF로 맞춘 SHA-256(대문자 16진). 하네스 {@code Fingerprint.file}과 같은 셈이다(시험에서 댄다).
 * 사용자 PC는 git이 글 파일을 CRLF로 꺼내므로(autocrlf), 줄 끝을 맞춰야 PC와 서버의 지문이 같다. 홀로 있는 CR은 그대로 둔다.
 */
public final class Prints {
    private Prints() {}

    /** CR LF를 LF로. 홀로 있는 CR은 그대로 둔다. */
    public static byte[] lf(byte[] b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(b.length);
        for (int i = 0; i < b.length; i++) {
            if (b[i] == '\r' && i + 1 < b.length && b[i + 1] == '\n') {
                continue;
            }
            out.write(b[i]);
        }
        return out.toByteArray();
    }

    public static String sha256(byte[] b) {
        return HexFormat.of().withUpperCase().formatHex(digest(b));
    }

    /** 글 파일 하나(줄 끝 LF로 맞춤)의 지문. */
    public static String file(Path p) throws IOException {
        return sha256(lf(Files.readAllBytes(p)));
    }

    /**
     * 폴더 바로 아래 파일들의 지문: "파일 지문  이름" 줄을 이름 차례로 이은 글의 SHA-256. 하네스 {@code Fingerprint.cards}와 같은 셈이다.
     * 카드 폴더에 파일이 하나 더 생겨도 지문이 바뀐다.
     */
    public static String folder(Path dir) throws IOException {
        java.util.TreeMap<String, String> lines = new java.util.TreeMap<>();
        try (java.util.stream.Stream<Path> s = Files.list(dir)) {
            for (Path f : s.filter(Files::isRegularFile).toList()) {
                lines.put(f.getFileName().toString(), file(f));
            }
        }
        StringBuilder sb = new StringBuilder();
        lines.forEach((name, h) -> sb.append(h).append("  ").append(name).append('\n'));
        return sha256(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * 로그·오류 글에 글 대신 넣는 짧은 표지: UTF-8 글의 SHA-256 앞 8자. 같은 단지·매물을 서로 잇는 데만 쓴다.
     * 매물 이름·주소·단지 ID·질문 글은 toString에 넣지 않고 이것만 넣는다(상대 검토, 7-1a 중간 판 a).
     */
    public static String tag(String s) {
        return sha256(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0, 8);
    }

    public static byte[] digest(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
