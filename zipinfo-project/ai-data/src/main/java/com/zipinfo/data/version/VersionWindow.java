package com.zipinfo.data.version;

import com.zipinfo.ai.data.Window;
import com.zipinfo.data.FileOps;
import com.zipinfo.data.Stop;
import com.zipinfo.data.fetch.CallLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 판마다 창(5단계 d판 3절). make가 새 .part를 만들 때 판 ID의 한국 날짜에서 정한다.
 * <ul>
 * <li>마지막 달은 그 날짜의 지난달, 첫 달은 마지막 달에서 35달 앞이다(36달). 잠정 길이는 규칙 값 {@link #PROV_MONTHS}이고 ai-core가 마지막 달에서 센다.</li>
 * <li>새 .part에는 {@value #FILE}(한 줄 {@code 202312~202611})을 적는다. 이어받기는 적힌 창을 쓴다. 달이 바뀐 뒤에 이어 받아도
 *     처음 창 그대로다.</li>
 * <li>다 만든 판은 version.txt의 {@code 창} 줄이 그 판의 창이다. 판을 열 때(VersionStore)와 store가 그 줄을 읽는다.</li>
 * <li>import는 얼린 원문의 창(DataFiles.WINDOW_V1) 그대로다.</li>
 * <li>판 창의 잠정 길이는 규칙 값 {@link #PROV_MONTHS}(세 달, 실제 자료 층 5-3 c판)다. 판을 열 때(VersionStore)와 freeze가 얼린 자료의 창 파일에
 *     적을 때 쓴다(자바 묶음). 창 줄이 얼린 창(202311~202610)인 판(import)도 그렇다. 두 달은 재생 자료(DataFiles.WINDOW_V1)의 값이다.
 *     version.txt에는 길이를 적지 않는다(7번에서 정한다).</li>
 * </ul>
 */
public final class VersionWindow {
    public static final String FILE = "window.txt";
    /** 판 창의 잠정 길이(실제 자료 층 5-3 c판 2절): 4-2에서 셋째 달의 바뀐 몫이 두 API에서 1%를 넘어 세 달로 넓혔다. 얼린 창 V1은 두 달 그대로다. */
    public static final int PROV_MONTHS = 3;
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final Pattern TEXT = Pattern.compile("([0-9]{6})~([0-9]{6})");

    private VersionWindow() {}

    /** 판 ID(한국 시각)의 날짜에서 창을 정한다. */
    public static Window forId(String id) {
        LocalDate day = Root.idTime(id).atZone(CallLog.KST).toLocalDate();
        YearMonth last = YearMonth.from(day).minusMonths(1);
        YearMonth first = last.minusMonths(35);
        return new Window(first.format(YM), last.format(YM), PROV_MONTHS);
    }

    public static String text(Window w) {
        return w.first() + "~" + w.last();
    }

    /** "202312~202611" → 창. 꼴이 다르면 멈춘다. */
    public static Window parse(String s, String where) {
        Matcher m = TEXT.matcher(s == null ? "" : s.strip());
        if (!m.matches()) {
            throw new Stop(where + "의 창 꼴이 다르다");
        }
        try {
            return new Window(m.group(1), m.group(2), PROV_MONTHS);
        } catch (IllegalArgumentException e) {
            throw new Stop(where + "의 창 꼴이 다르다");
        }
    }

    /** 다 만든 판의 창(version.txt의 창 줄). */
    public static Window of(VersionInfo info) {
        return parse(info.fields.get("창"), VersionInfo.NAME);
    }

    /** .part에 창을 적는다(임시 파일에 쓰고 이름을 바꾼다. 반쯤 쓴 파일을 읽는 일이 없다). */
    public static void write(Path part, Window w) throws IOException {
        Path tmp = part.resolve(FILE + ".tmp");
        Files.writeString(tmp, text(w) + "\n", StandardCharsets.UTF_8);
        Fsync.file(tmp);
        FileOps.retry(() -> Files.move(tmp, part.resolve(FILE), StandardCopyOption.ATOMIC_MOVE));
        Fsync.dir(part);
    }

    /** .part에 적힌 창. 없으면 null(4단계 코드가 남긴 .part). */
    public static Window read(Path part) throws IOException {
        Path f = part.resolve(FILE);
        if (!Files.exists(f)) {
            return null;
        }
        return parse(Files.readString(f, StandardCharsets.UTF_8), part.getFileName() + "/" + FILE);
    }
}
