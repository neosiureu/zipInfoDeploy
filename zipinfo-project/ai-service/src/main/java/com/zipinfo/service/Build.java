package com.zipinfo.service;

import com.zipinfo.ai.loop.QuestionLoop;
import com.zipinfo.data.version.VersionInfo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * 일꾼 빌드 표지(7-1 설계 g판 4.7·4.8의 "빌드 커밋 ID" 자리). 커밋을 jar에 굽지 않는 대신, 모델이 보는 글을 짓는 코드까지 담는 jar 셋
 * (Main이 든 ai-service, VersionInfo가 든 ai-data, QuestionLoop가 든 ai-core)의 SHA-256을 "해시  이름" 줄로 이름 차례로 이은 글의 SHA-256으로 한다.
 * ai-core jar만 바뀌어도 표지가 바뀐다(상대 검토, 7-1 중간 판). 하나라도 jar가 아니면(개발 중의 클래스 폴더) 표지는 "폴더"다.
 */
public record Build(String tag, List<Part> parts) {
    public static final String FOLDER = "폴더";

    /** jar 하나: 파일 이름과 바이트 SHA-256(jar가 아니면 "폴더"). */
    public record Part(String name, String sha256) {}

    public static Build current() {
        List<Path> sources = new ArrayList<>();
        for (Class<?> c : List.of(Main.class, VersionInfo.class, QuestionLoop.class)) {
            try {
                sources.add(Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()));
            } catch (Exception e) {
                sources.add(null);
            }
        }
        return of(sources);
    }

    /** 코드 자리들(jar 파일이나 클래스 폴더)로. 같은 자리는 한 번만 센다. */
    static Build of(List<Path> sources) {
        TreeMap<String, String> parts = new TreeMap<>();
        boolean folder = false;
        for (Path p : sources) {
            if (p == null) {
                parts.put("?", FOLDER);
                folder = true;
                continue;
            }
            String name = p.getFileName() == null ? p.toString() : p.getFileName().toString();
            if (Files.isRegularFile(p)) {
                try {
                    parts.put(name, Prints.sha256(Files.readAllBytes(p)));
                } catch (IOException e) {
                    parts.put(name, FOLDER);
                    folder = true;
                }
            } else {
                parts.put(name + "/", FOLDER);
                folder = true;
            }
        }
        StringBuilder sb = new StringBuilder();
        List<Part> list = new ArrayList<>();
        parts.forEach((n, h) -> {
            sb.append(h).append("  ").append(n).append('\n');
            list.add(new Part(n, h));
        });
        String tag = folder ? FOLDER : Prints.sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
        return new Build(tag, List.copyOf(list));
    }

    /** check 화면 줄: 표지와 jar마다 앞 8자. */
    public String screen() {
        StringBuilder sb = new StringBuilder("일꾼 빌드 ").append(tag).append(" (");
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            sb.append(i == 0 ? "" : ", ").append(p.name()).append(' ').append(p.sha256().equals(FOLDER) ? FOLDER : p.sha256().substring(0, 8));
        }
        return sb.append(')').toString();
    }
}
