package com.zipinfo.data;

import com.zipinfo.data.fetch.CallLog;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 알림 줄 {@code <자료 뿌리>/alerts.tsv}(7-0 설계 d판 4절). make·일꾼·사람 명령이 사람에게 알릴 일을 한 줄씩 덧붙이고, 서버 점검(7-2)이
 * 새 줄을 읽어 알린다. 줄은 탭으로 나눈 넷이다: 시각(한국, 초), 곳(make·import·service·history-check), 갈래, 짧은 글.
 * <ul>
 * <li>글에는 지역 코드·키·주소를 넣지 않는다(부르는 쪽이 지킨다). 탭과 줄바꿈은 빈칸으로 바꾼다.</li>
 * <li>한 줄을 한 번의 APPEND로 쓴다. 파일 끝이 줄바꿈이 아니면(앞 줄이 쓰다 깨진 채 남음) 새 줄 앞에 줄바꿈을 붙여 함께 쓴다.
 *     그래야 깨진 꼬리와 새 줄이 한 줄로 붙지 않는다.</li>
 * <li>읽는 쪽은 줄바꿈으로 끝나지 않은 꼬리와 칸 수가 넷이 아닌 줄을 버린다.</li>
 * </ul>
 */
public final class Alerts {
    public static final String NAME = "alerts.tsv";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final Pattern BREAKS = Pattern.compile("[\\t\\r\\n]+");

    private Alerts() {}

    public static Path file(Path rootDir) {
        return rootDir.resolve(NAME);
    }

    /** 한 줄을 덧붙인다. */
    public static void append(Path rootDir, Clock clock, String where, String kind, String text) throws IOException {
        Files.createDirectories(rootDir);
        Path f = file(rootDir);
        String line = ZonedDateTime.now(clock.withZone(CallLog.KST)).format(STAMP) + "\t" + clean(where) + "\t" + clean(kind)
                + "\t" + clean(text) + "\n";
        String prefix = endsWithNewlineOrEmpty(f) ? "" : "\n";
        ByteBuffer buf = ByteBuffer.wrap((prefix + line).getBytes(StandardCharsets.UTF_8));
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.APPEND)) {
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
            ch.force(true);
        }
    }

    /** 온전한 줄들(줄바꿈으로 끝나고 칸이 넷). 파일이 없으면 빈 목록. */
    public static List<List<String>> read(Path rootDir) throws IOException {
        Path f = file(rootDir);
        List<List<String>> out = new ArrayList<>();
        if (!Files.exists(f)) {
            return out;
        }
        String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
        int end = text.lastIndexOf('\n');
        if (end < 0) {
            return out;
        }
        for (String line : text.substring(0, end).split("\n", -1)) {
            String[] cells = line.split("\t", -1);
            if (cells.length == 4 && !cells[0].isEmpty()) {
                out.add(List.of(cells));
            }
        }
        return out;
    }

    static String clean(String s) {
        return s == null ? "" : BREAKS.matcher(s).replaceAll(" ").strip();
    }

    private static boolean endsWithNewlineOrEmpty(Path f) throws IOException {
        if (!Files.exists(f)) {
            return true;
        }
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size == 0) {
                return true;
            }
            ByteBuffer b = ByteBuffer.allocate(1);
            ch.read(b, size - 1);
            return b.get(0) == '\n';
        }
    }
}
