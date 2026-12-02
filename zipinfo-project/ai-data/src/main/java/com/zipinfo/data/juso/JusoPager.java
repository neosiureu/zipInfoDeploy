package com.zipinfo.data.juso;

import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.CallLog;
import com.zipinfo.data.fetch.Molit;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 검색어 하나의 쪽을 다 받아 얼릴 줄을 만든다(파이썬 Juso.lookup·RoadJuso.lookup의 부르기 갈래를 옮김, 3단계 설계 b판 4.2·4.3).
 * 줄: 검색어, 쪽, 차례(쪽을 넘어 이어 셈), 부른 시각(+09:00, 초까지), 결과 수, 칸. 0건이면 칸을 비운 줄 하나(차례 빈 값).
 * 쪽마다 결과 수가 같아야 하고, 받은 결과 개수가 결과 수와 같아야 한다. 다르면 얼리기 전에 멈춘다.
 */
public final class JusoPager {
    private static final DateTimeFormatter ISO_SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    private final Clock clock;
    private final Molit.Sleeper sleeper;
    private final long sleepMillis;

    public JusoPager(Clock clock, Molit.Sleeper sleeper, long sleepMillis) {
        this.clock = clock;
        this.sleeper = sleeper;
        this.sleepMillis = sleepMillis;
    }

    /** 파이썬 now_iso: 한국 시각, +09:00을 붙여 초까지. */
    String now() {
        return ZonedDateTime.now(clock.withZone(CallLog.KST)).format(ISO_SECONDS);
    }

    public void pause() throws InterruptedException {
        sleeper.sleep(sleepMillis);
    }

    public List<List<String>> fetch(JusoClient c, String query, Map<String, JusoClient.Form> forms)
            throws InterruptedException {
        List<List<String>> rows = new ArrayList<>();
        int page = 1;
        BigInteger total = null;
        String called;
        while (true) {
            called = now();
            JusoClient.Page p = c.call(query, page, forms);
            if (total == null) {
                total = p.total();
            } else if (!p.total().equals(total)) {
                throw new JusoException("도로명주소 쪽마다 결과 수가 다르다");
            }
            for (List<String> vals : p.rows()) {
                List<String> row = new ArrayList<>(List.of(query, String.valueOf(page), String.valueOf(rows.size() + 1),
                        called, total.toString()));
                row.addAll(vals);
                rows.add(row);
            }
            if (BigInteger.valueOf(rows.size()).compareTo(total) >= 0 || p.rows().isEmpty()) {
                break;
            }
            page++;
            pause();
        }
        if (!BigInteger.valueOf(rows.size()).equals(total)) {
            throw new JusoException("도로명주소 결과 수와 받은 결과 개수가 다르다");
        }
        if (total.signum() == 0) {
            List<String> row = new ArrayList<>(List.of(query, "1", "", called, "0"));
            for (int i = 0; i < forms.size(); i++) {
                row.add("");
            }
            rows = List.of(row);
        }
        return rows;
    }

    /**
     * 줄들을 한 번에 덧붙이고 디스크까지 내린다(파이썬: 한 번에 쓰고 flush·fsync). 파일이 없거나 비었으면 머리줄부터.
     * 글자를 UTF-8로 못 바꾸면(짝 없는 대리 글자) 쓰지 않고 멈춘다(파이썬도 쓰다가 멈춘다).
     */
    public static void append(Path file, List<String> header, List<List<String>> rows) throws IOException {
        boolean fresh = !Files.exists(file) || Files.size(file) == 0;
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder b = new StringBuilder();
        if (fresh) {
            b.append(PyCsv.line(header));
        }
        for (List<String> r : rows) {
            b.append(PyCsv.line(r));
        }
        ByteBuffer buf = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(b));
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.APPEND)) {
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
            ch.force(true);
        }
    }
}
