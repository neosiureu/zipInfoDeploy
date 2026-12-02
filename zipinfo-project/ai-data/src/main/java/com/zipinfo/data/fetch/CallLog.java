package com.zipinfo.data.fetch;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 하루 호출 수(3단계 설계 b판 3.2, 상대 보탬 3): 판 밖 한 곳 {@code <자료 뿌리>/calls/<한국 날짜>.log}에 HTTP 시도마다 한 줄을 쓴다.
 * 같은 날 make·probe가 여러 번 돌아도 합쳐 센다. 날짜는 한국 날짜다(서버 시계는 UTC, 국토부 한도는 한국 자정에 새로 찬다).
 * 줄: {@code 시각(한국, 초까지),api,명령}. 파이썬 수집기는 받기 폴더의 calls.log로 셌다. 판마다 폴더가 새로 생기므로 바꿨다.
 */
public final class CallLog {
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final Path dir;
    private final Clock clock;
    private final String command;
    private LocalDate day;
    private final Map<String, Integer> used = new HashMap<>();

    public CallLog(Path dir, Clock clock, String command) throws IOException {
        this.dir = dir;
        this.clock = clock;
        this.command = command;
        Files.createDirectories(dir);
        reload(today());
    }

    public LocalDate today() {
        return ZonedDateTime.now(clock.withZone(KST)).toLocalDate();
    }

    private Path file(LocalDate d) {
        return dir.resolve(d + ".log");
    }

    private void reload(LocalDate d) throws IOException {
        day = d;
        used.clear();
        Path f = file(d);
        if (!Files.exists(f)) {
            return;
        }
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            String[] p = line.split(",", -1);
            if (p.length >= 2) {
                used.merge(p[1], 1, Integer::sum);
            }
        }
    }

    /** 오늘(한국 날짜) 이 API에 쓴 시도 수. 날이 바뀌었으면 새 날의 파일로 다시 센다. */
    public synchronized int usedToday(String api) throws IOException {
        LocalDate d = today();
        if (!d.equals(day)) {
            reload(d);
        }
        return used.getOrDefault(api, 0);
    }

    /** HTTP 시도 한 번. 판의 calls.log(수집기 꼴 "날짜,api")에도 함께 쓴다(그 판의 시도만). */
    public synchronized void attempt(String api, Path versionCallsLog) throws IOException {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(KST));
        if (!now.toLocalDate().equals(day)) {
            reload(now.toLocalDate());
        }
        append(file(day), now.format(TIME) + "," + api + "," + command + "\n");
        used.merge(api, 1, Integer::sum);
        if (versionCallsLog != null) {
            append(versionCallsLog, day + "," + api + "\n");
        }
    }

    private static void append(Path f, String line) throws IOException {
        try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
            w.write(line);
        }
    }

    /** 시험·list용: 오늘 파일의 API마다 수. */
    public synchronized Map<String, Integer> snapshot() {
        return Map.copyOf(used);
    }

    static List<String> apis() {
        return List.copyOf(Molit.PATHS.keySet());
    }
}
