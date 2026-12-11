package com.zipinfo.data.version;

import com.zipinfo.data.FileOps;
import com.zipinfo.data.fetch.CallLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * make의 마지막 상태 한 줄 {@code <자료 뿌리>/make_last.txt}(7-0 설계 d판 3절). make만 쓴다. 서버 점검(7-2)이 읽어 알린다.
 * <ul>
 * <li>꼴: 머리줄 {@code 날짜 시작 끝 판 끝코드 갈래}와 줄 하나(탭). 날짜는 한국 날짜, 시작·끝은 한국 시각(초)이다.
 *     판은 판 ID이고 정하기 전에 멈췄으면 "없음"이다. 지역 코드와 키는 쓰지 않는다.</li>
 * <li>쓰기: 같은 폴더에 프로세스마다 다른 이름의 임시 파일을 만들어 쓰고 ATOMIC_MOVE로 바꾼다. 잠금을 못 잡은 make(LOCK)도 쓰므로
 *     임시 이름이 겹치지 않아야 한다. 한 시간보다 오래 남은 임시 파일은 다음 쓰기가 지운다(파일 시각과 견주므로 실제 시계를 쓴다).</li>
 * </ul>
 */
public final class MakeLast {
    public static final String NAME = "make_last.txt";
    public static final String HEADER = "날짜\t시작\t끝\t판\t끝코드\t갈래";
    private static final String TMP_PREFIX = "make_last.";
    private static final String TMP_SUFFIX = ".tmp";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private MakeLast() {}

    public static Path file(Root root) {
        return root.dir.resolve(NAME);
    }

    /** 한 줄을 새로 쓴다(앞 줄을 바꾼다). */
    public static void write(Root root, Clock clock, Instant start, String id, int code, String kind) throws IOException {
        Files.createDirectories(root.dir);
        cleanOld(root.dir, Instant.now());
        ZonedDateTime s = start.atZone(CallLog.KST);
        ZonedDateTime e = clock.instant().atZone(CallLog.KST);
        String line = s.format(DAY) + "\t" + s.format(STAMP) + "\t" + e.format(STAMP) + "\t" + (id == null ? "없음" : id) + "\t"
                + code + "\t" + kind;
        Path tmp = Files.createTempFile(root.dir, TMP_PREFIX, TMP_SUFFIX);
        try {
            Files.writeString(tmp, HEADER + "\n" + line + "\n", StandardCharsets.UTF_8);
            Fsync.file(tmp);
            FileOps.retry(() -> Files.move(tmp, file(root), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void cleanOld(Path dir, Instant now) throws IOException {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, TMP_PREFIX + "*" + TMP_SUFFIX)) {
            for (Path p : ds) {
                FileTime t = Files.getLastModifiedTime(p);
                if (Duration.between(t.toInstant(), now).compareTo(Duration.ofHours(1)) > 0) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
