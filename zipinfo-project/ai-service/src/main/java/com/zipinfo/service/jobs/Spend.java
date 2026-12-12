package com.zipinfo.service.jobs;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 하루 돈(7-1 설계 g판 4.6, 한국 날짜). 실행이 끝날 때마다 쓴 돈을 {@code <자료 뿌리>/service/spend/<날짜>.tsv}에 덧붙인다
 * ("때\t일 ID\t돈" 한 줄). 다시 켜면 그날 파일을 다시 더해 이어 센다.
 * <ul>
 * <li>새 일: 오늘 쓴 돈 + (줄에 있거나 돌고 있는 일 수 + 1) × {@link #HOLD} ≤ 상한일 때만 받는다.</li>
 * <li>꺼낼 때: 오늘 쓴 돈 + (돌고 있는 다른 일 수 + 1) × HOLD ≤ 상한일 때만 돌린다(날짜가 바뀌었거나 앞 일이 많이 쓴 경우).</li>
 * <li>HOLD $0.015: 5-4(일꾼이 도는 구성)에서 한 실행을 캐시 없이 셈한 최댓값 $0.0146을 올린 값이다(상대 검토). 캐시가 있으면 최댓값 $0.0066이었다.
 *     상한은 실제로 쓴 돈으로 센다. 묶음은 아직 쓰지 않은 돈의 어림이다.</li>
 * <li>쓰기는 스트림(Files.newBufferedWriter)이다. 끄면서 일 스레드에 끊김 표지가 서도 쓰인다(FileChannel은 ClosedByInterruptException, 상대 검토).</li>
 * <li>읽다가 꼴이 다른 줄(전원이 나가 잘린 마지막 줄 등)은 건너뛴다. 그 일의 돈만큼 덜 센다(묶음 하나보다 작다).
 *     파일 끝이 줄바꿈이 아니면(잘린 줄) 다음 줄 앞에 줄바꿈을 넣어, 잘린 줄이 다음 줄과 붙어 둘 다 버려지는 일을 막는다.</li>
 * <li>돈은 파일에 쓰기 전에 메모리 합에 더한다. 파일에 쓰지 못해도(IOException, 일 줄이 SPEND 알림 줄을 쓴다) 이 프로세스의 상한 셈에는 든다.</li>
 * </ul>
 */
public final class Spend {
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");
    public static final BigDecimal CAP = new BigDecimal("1.00");
    public static final BigDecimal HOLD = new BigDecimal("0.015");

    private final Path root;
    private final Clock clock;
    private final BigDecimal cap;
    private LocalDate day;
    private BigDecimal total;
    private boolean openTail;

    public Spend(Path root, Clock clock, BigDecimal cap) throws IOException {
        this.root = root;
        this.clock = clock;
        this.cap = cap;
        roll();
    }

    public static Path file(Path root, LocalDate day) {
        return root.resolve("service").resolve("spend").resolve(day + ".tsv");
    }

    public synchronized LocalDate day() throws IOException {
        roll();
        return day;
    }

    /** 오늘(한국 날짜) 쓴 돈. */
    public synchronized BigDecimal today() throws IOException {
        roll();
        return total;
    }

    /** 새 일을 받을 수 있나. holding: 줄에 있거나 돌고 있는 일 수. */
    public synchronized boolean room(int holding) throws IOException {
        roll();
        return total.add(HOLD.multiply(BigDecimal.valueOf(holding + 1L))).compareTo(cap) <= 0;
    }

    /** 끝난 일의 돈을 적는다. */
    public synchronized void add(String job, BigDecimal cost) throws IOException {
        roll();
        total = total.add(cost);
        Path f = file(root, day);
        String line = (openTail ? "\n" : "") + clock.instant() + "\t" + job + "\t" + cost.toPlainString() + "\n";
        openTail = true;
        Files.createDirectories(f.getParent());
        try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
            w.write(line);
        }
        openTail = false;
    }

    private void roll() throws IOException {
        LocalDate now = ZonedDateTime.now(clock.withZone(KST)).toLocalDate();
        if (now.equals(day)) {
            return;
        }
        day = now;
        total = BigDecimal.ZERO;
        openTail = false;
        Path f = file(root, day);
        if (!Files.exists(f)) {
            return;
        }
        String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
        openTail = !text.isEmpty() && !text.endsWith("\n");
        try (BufferedReader r = new BufferedReader(new StringReader(text))) {
            for (String line; (line = r.readLine()) != null;) {
                String[] c = line.split("\t", -1);
                if (c.length != 3) {
                    continue;
                }
                try {
                    BigDecimal v = new BigDecimal(c[2]);
                    if (v.signum() >= 0) {
                        total = total.add(v);
                    }
                } catch (NumberFormatException e) {
                    // 잘린 줄은 건너뛴다
                }
            }
        }
    }
}
