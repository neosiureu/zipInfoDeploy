package com.zipinfo.data.version;

import com.zipinfo.data.FileOps;
import com.zipinfo.data.Stop;
import com.zipinfo.data.fetch.CallLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 자료 뿌리의 꼴(3단계 설계 b판 2절). 경로는 모두 ASCII다(리눅스 로캘과 상관없게).
 * <pre>
 * versions/&lt;판 ID&gt;/        raw.zip, 다섯 파일, juso_jibun.csv, version.txt(맨 마지막에 쓴다)
 * versions/&lt;판 ID&gt;.part/   만드는 중이거나 멈춘 판(fetch/ 아래가 받기 폴더)
 * current, previous, hold   판 ID 한 줄
 * calls/&lt;한국 날짜&gt;.log    하루 호출 기록
 * juso/juso_jibun.csv, juso/juso_road.csv   쌓는 도로명주소 파일
 * failed/&lt;판 ID&gt;.txt      멈춘 까닭(이름·주소 없이). 이 표시가 있는 .part는 이어 받지 않는다
 * make.lock                 OS 잠금
 * </pre>
 */
public final class Root {
    public static final Pattern ID = Pattern.compile("v[0-9]{8}-[0-9]{6}");
    static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    public final Path dir;

    public Root(Path dir) {
        this.dir = dir.toAbsolutePath().normalize();
    }

    public Path versions() {
        return dir.resolve("versions");
    }

    public Path version(String id) {
        return versions().resolve(id);
    }

    public Path part(String id) {
        return versions().resolve(id + ".part");
    }

    public Path current() {
        return dir.resolve("current");
    }

    public Path previous() {
        return dir.resolve("previous");
    }

    public Path hold() {
        return dir.resolve("hold");
    }

    public Path calls() {
        return dir.resolve("calls");
    }

    public Path jibun() {
        return dir.resolve("juso").resolve("juso_jibun.csv");
    }

    public Path road() {
        return dir.resolve("juso").resolve("juso_road.csv");
    }

    public Path failed(String id) {
        return dir.resolve("failed").resolve(id + ".txt");
    }

    /** 법정동 이력 확인의 기록(5단계 d판 4절): checked.txt와 마지막으로 받은 쪽(last/). */
    public Path history() {
        return dir.resolve("history");
    }

    /** 판 ID: v + 한국 시각(초까지). */
    public static String newId(Clock clock) {
        return "v" + ZonedDateTime.now(clock.withZone(CallLog.KST)).format(ID_TIME);
    }

    public static Instant idTime(String id) {
        return LocalDateTime.parse(id.substring(1), ID_TIME).atZone(CallLog.KST).toInstant();
    }

    /** 판 ID 한 줄 파일(current, previous, hold)을 읽는다. 없으면 null. 꼴이 다르면 멈춘다. */
    public String read(Path pointer) throws IOException {
        if (!Files.exists(pointer)) {
            return null;
        }
        String id = Files.readString(pointer, StandardCharsets.UTF_8).strip();
        if (!ID.matcher(id).matches()) {
            throw new Stop(pointer.getFileName() + " 파일의 판 ID 꼴이 다르다");
        }
        return id;
    }

    /** 임시 파일에 쓰고 내린 뒤 이름 바꾸기로 바꾸고, 자료 뿌리 폴더를 내린다. */
    public void write(Path pointer, String id) throws IOException {
        Path tmp = pointer.resolveSibling(pointer.getFileName() + ".tmp");
        Files.writeString(tmp, id + "\n", StandardCharsets.UTF_8);
        Fsync.file(tmp);
        FileOps.retry(() -> Files.move(tmp, pointer, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
        Fsync.dir(dir);
    }

    public void remove(Path pointer) throws IOException {
        FileOps.retry(() -> Files.deleteIfExists(pointer));
        Fsync.dir(dir);
    }

    /** 다 만든 판(version.txt가 있는 폴더)의 ID, 오래된 것부터. */
    public List<String> complete() throws IOException {
        List<String> out = new ArrayList<>();
        for (String n : names()) {
            if (ID.matcher(n).matches() && Files.isRegularFile(version(n).resolve("version.txt"))) {
                out.add(n);
            }
        }
        return out;
    }

    /** .part 폴더의 판 ID, 오래된 것부터. */
    public List<String> parts() throws IOException {
        List<String> out = new ArrayList<>();
        for (String n : names()) {
            if (n.endsWith(".part") && ID.matcher(n.substring(0, n.length() - 5)).matches()) {
                out.add(n.substring(0, n.length() - 5));
            }
        }
        return out;
    }

    private List<String> names() throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(versions())) {
            return out;
        }
        try (var s = Files.list(versions())) {
            for (Path p : s.toList()) {
                if (Files.isDirectory(p)) {
                    out.add(p.getFileName().toString());
                }
            }
        }
        out.sort(null);
        return out;
    }
}
