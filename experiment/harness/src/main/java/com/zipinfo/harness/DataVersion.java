package com.zipinfo.harness;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Hashes;
import com.zipinfo.ai.data.History;
import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 얼린 자료 판(실제 자료 층 5-3 설계 c판 4.2): 설정 files.data가 v2면 도구 자료를 prep/out/v2/에서 읽는다.
 * <ul>
 * <li>해시 목록 prep/expected_v2.txt(ai-data freeze가 쓴다)에 재생 파일 셋과 window.txt가 있어야 하고, 파일이 그 해시와 같아야 한다.</li>
 * <li>법정동 이력은 얼린 표(DataFiles.HISTORY_SHA256)와 댄다. 주소 표와 매물 입력은 v1이다(매물 입력은 expected_v1.txt와 댄다).</li>
 * <li>창 파일은 한 줄 'YYYYMM~YYYYMM N'이다(N은 잠정 길이, v2는 3). 이 묶음의 ai-core Window는 길이를 받지 않아 엔진의 잠정은
 *     두 달이다(Window.PROV_MONTHS). 창 파일의 N은 검사 줄에 찍고, 모델을 부르는 run은 N이 엔진 길이와 다르면 멈춘다.
 *     둘 다 자바 묶음(5-4 앞)에서 맞추고 그 멈춤을 뺀다.</li>
 * <li>도구는 잠정을 쓰지 않는다(ai-core에서 잠정 창을 쓰는 곳은 Checker와 Window뿐). 그래서 정답 교차 대조는 N과 상관없다.</li>
 * </ul>
 */
public final class DataVersion {
    public static final String WINDOW_FILE = "window.txt";
    static final List<String> FILES = List.of("replay_trades_v1.csv", "replay_bundles_v1.csv", "validity_v1.csv");
    private static final Pattern LINE = Pattern.compile("([0-9]{6})~([0-9]{6}) ([1-9][0-9]{0,2})");

    private DataVersion() {}

    /** 창 파일의 값: 창(ai-core, 엔진은 잠정 두 달로 센다)과 창 파일의 잠정 길이 N. */
    public record WindowFile(Window window, int provMonths) {
        /** 창 파일의 N으로 센 잠정 첫 달. */
        public String provFrom() {
            int last = index(window.last());
            return String.format("%04d%02d", (last - (provMonths - 1)) / 12, (last - (provMonths - 1)) % 12 + 1);
        }

        public String text() {
            return window.first() + "~" + window.last() + " " + provMonths;
        }
    }

    private static int index(String ym) {
        return Integer.parseInt(ym.substring(0, 4)) * 12 + Integer.parseInt(ym.substring(4)) - 1;
    }

    static List<String> names() {
        List<String> n = new ArrayList<>(FILES);
        n.add(WINDOW_FILE);
        return n;
    }

    public static Path dir(Path experiment, String data) {
        return experiment.resolve("prep/out").resolve(data);
    }

    public static Path expected(Path experiment, String data) {
        return experiment.resolve("prep/expected_" + data + ".txt");
    }

    /** 해시 목록(파일 이름 → SHA-256). 없거나 재생 파일 셋과 window.txt가 빠졌으면 멈춘다. */
    static Map<String, String> list(Path experiment, String data) throws IOException {
        Path e = expected(experiment, data);
        if (!Files.exists(e)) {
            throw new IOException("자료 판 " + data + "의 해시 목록(prep/expected_" + data + ".txt)이 없다");
        }
        Map<String, String> want = DataFiles.expected(e);
        for (String n : names()) {
            if (!want.containsKey(n)) {
                throw new IOException(e.getFileName() + "에 " + n + "이 없다");
            }
        }
        return want;
    }

    /** 창 파일을 해시 목록과 대 본 뒤 읽는다. */
    public static WindowFile window(Path experiment, String data) throws IOException {
        Map<String, String> want = list(experiment, data);
        Path f = dir(experiment, data).resolve(WINDOW_FILE);
        Hashes.require(f, want.get(WINDOW_FILE));
        return parse(Files.readString(f, StandardCharsets.UTF_8), data + "/" + WINDOW_FILE);
    }

    /** 창 파일의 글(앞뒤 빈칸·줄끝을 뗀 한 줄 'YYYYMM~YYYYMM N') → 값. 꼴이 다르거나 N이 창의 달 수보다 크면 멈춘다. */
    static WindowFile parse(String text, String where) {
        Matcher m = LINE.matcher(text == null ? "" : text.strip());
        if (!m.matches()) {
            throw new IllegalArgumentException(where + "의 꼴은 한 줄 'YYYYMM~YYYYMM N'이다(N은 잠정 길이)");
        }
        Window w;
        try {
            w = new Window(m.group(1), m.group(2));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(where + ": " + e.getMessage());
        }
        int n = Integer.parseInt(m.group(3));
        if (n > index(w.last()) - index(w.first()) + 1) {
            throw new IllegalArgumentException(where + ": 잠정 " + n + "달이 창보다 길다");
        }
        return new WindowFile(w, n);
    }

    /** 도구 자료. 재생 파일 셋·창 파일은 v2 해시 목록, 매물 입력은 expected_v1.txt, 이력 표는 못박은 값과 댄다. */
    public static DataSet load(Path experiment, String data) throws IOException {
        Map<String, String> want = list(experiment, data);
        Path d = dir(experiment, data);
        for (String n : FILES) {
            Hashes.require(d.resolve(n), want.get(n));
        }
        WindowFile wf = window(experiment, data);
        Map<String, String> v1 = DataFiles.expected(experiment.resolve("prep/expected_v1.txt"));
        String li = v1.get("listings_input_v1.json");
        if (li == null) {
            throw new IOException("expected_v1.txt에 listings_input_v1.json이 없다");
        }
        Hashes.require(experiment.resolve("prep/out/listings_input_v1.json"), li);
        Path history = experiment.resolve("frozen/codego/codego_history_v1.csv");
        Hashes.require(history, DataFiles.HISTORY_SHA256);
        Path juso = experiment.resolve("frozen/juso_road_v1.csv");
        return new DataSet(TradeStore.load(d.resolve(FILES.get(0)), d.resolve(FILES.get(1))), ValidityTable.load(d.resolve(FILES.get(2))),
                History.load(history, wf.window()), Files.exists(juso) ? AddressBook.load(juso) : AddressBook.empty(), wf.window());
    }

    /** 지문의 data 칸에 넣을 것: 재생 파일 셋과 창 파일은 "v2/이름" 열쇠에 v2 해시 목록의 값(대문자). */
    static void digests(Path experiment, String data, Map<String, String> out) throws IOException {
        Map<String, String> want = list(experiment, data);
        for (String n : names()) {
            out.put(data + "/" + n, want.get(n).toUpperCase());
        }
    }

    /**
     * run 지킴(5-3 c판 검토): 설정에 files.data가 있고 창 파일의 잠정 길이가 엔진(ai-core Window.PROV_MONTHS)과 다르면 멈출 글.
     * data가 없거나 같으면 null. 자바 묶음 전에 v2로 모델을 돌리지 않게 한다. 자바 묶음에서 뺀다.
     */
    static String engineMismatch(Path experiment, RunSettings s) throws IOException {
        if (s.files().data() == null) {
            return null;
        }
        WindowFile wf = window(experiment, s.files().data());
        if (wf.provMonths() == Window.PROV_MONTHS) {
            return null;
        }
        return "멈춤: 자료 판 " + s.files().data() + "의 잠정 길이(" + wf.provMonths() + "달)가 엔진의 잠정 길이(" + Window.PROV_MONTHS
                + "달)와 다르다. 모델을 부르지 않았다(자바 묶음 뒤에 돌린다)";
    }

    /** 검사 줄의 창 부분: 창 파일의 잠정과 엔진의 잠정을 함께 적는다. */
    public static String checkLine(WindowFile wf) {
        Window w = wf.window();
        return "창 " + w.first() + "~" + w.last() + ", 잠정 " + wf.provMonths() + "달 " + wf.provFrom() + "~" + w.last() + "(창 파일), 엔진 잠정 "
                + Window.PROV_MONTHS + "달 " + w.provFrom() + "~" + w.provTo() + "(자바 묶음에서 맞춘다)";
    }
}
