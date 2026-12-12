package com.zipinfo.service.engine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 실행 기록(7-1 설계 g판 4.8): {@code <자료 뿌리>/service/runs/<한국 날짜>/<일 ID>.jsonl}. 한 줄에 사건 하나.
 * <ul>
 * <li>사건 꼴은 하네스 기록과 같다: 고리 사건(first_message, response, tool, hook, submit, accepted, nudge)과 재시도(attempt), 끝(end).
 *     머리만 {@code service_run}이다(하네스 기록 읽기가 하네스 실행으로 잘못 읽지 않게).</li>
 * <li>사건마다 종류 다음에 적은 때(at)를 둔다. 쓸 때마다 비운다(실행 중에 멈춰도 그때까지 남는다).</li>
 * <li>매물 글과 질문 글이 든다. 그래서 서버 밖으로 보내지 않는다. 사용자 ID와 키는 쓰지 않는다.</li>
 * <li>30일 두고 지운다({@link #prune}).</li>
 * </ul>
 */
public final class RunLog implements Closeable {
    public static final int KEEP_DAYS = 30;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final BufferedWriter w;
    private final Clock clock;

    private RunLog(BufferedWriter w, Clock clock) {
        this.w = w;
        this.clock = clock;
    }

    public static Path dir(Path root) {
        return root.resolve("service").resolve("runs");
    }

    public static Path file(Path root, LocalDate day, String job) {
        return dir(root).resolve(day.toString()).resolve(job + ".jsonl");
    }

    /** 새 기록 파일을 연다. 같은 일 ID의 파일이 있으면 IOException이다(일 ID는 무작위라 나지 않는다). */
    public static RunLog create(Path file, Clock clock) throws IOException {
        Files.createDirectories(file.getParent());
        return new RunLog(Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), clock);
    }

    /** 사건 하나를 쓴다. 쓰지 못하면 UncheckedIOException(실행이 끝난다). */
    public synchronized void write(Map<String, Object> e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", e.get("type"));
        m.put("at", clock.instant().toString());
        e.forEach((k, v) -> {
            if (!k.equals("type") && !k.equals("at")) {
                m.put(k, v);
            }
        });
        try {
            w.write(JSON.writeValueAsString(m));
            w.write('\n');
            w.flush();
        } catch (JsonProcessingException x) {
            throw new IllegalStateException("기록 사건을 JSON으로 쓰지 못했다", x);
        } catch (IOException x) {
            throw new UncheckedIOException(x);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        w.close();
    }

    /** today에서 keepDays보다 오래된 날짜 폴더를 지운다. 날짜 꼴이 아닌 것은 두지 않고 건드리지도 않는다. 지운 폴더 수. */
    public static int prune(Path root, LocalDate today, int keepDays) throws IOException {
        Path d = dir(root);
        if (!Files.isDirectory(d)) {
            return 0;
        }
        LocalDate oldest = today.minusDays(keepDays);
        int n = 0;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(d)) {
            for (Path day : s) {
                LocalDate date;
                try {
                    date = LocalDate.parse(day.getFileName().toString());
                } catch (DateTimeParseException e) {
                    continue;
                }
                if (Files.isDirectory(day) && date.isBefore(oldest)) {
                    try (Stream<Path> walk = Files.walk(day)) {
                        for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                            Files.delete(p);
                        }
                    }
                    n++;
                }
            }
        }
        return n;
    }
}
