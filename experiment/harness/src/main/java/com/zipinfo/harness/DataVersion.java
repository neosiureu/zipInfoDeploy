package com.zipinfo.harness;

import com.zipinfo.ai.cards.Card;
import com.zipinfo.ai.cards.Cards;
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
 * <li>창 파일은 한 줄 'YYYYMM~YYYYMM N'이다(N은 잠정 길이, v2는 3). 그 N을 ai-core Window에 넘긴다(자바 묶음). 그래서 엔진의 잠정
 *     (검사기의 잠정 판정·잠정 기간 말·PROVISIONAL 처방)이 창 파일을 따른다.</li>
 * <li>모델을 부르는 run은 카드 K05가 말하는 잠정 길이가 도구 자료의 잠정 길이와 다르면 멈춘다(자바 묶음, 5-3의 엔진 길이 지킴을 바꿈).</li>
 * <li>도구는 잠정을 쓰지 않는다(ai-core에서 잠정 창을 쓰는 곳은 Checker와 Window뿐). 그래서 정답 교차 대조는 N과 상관없다.</li>
 * </ul>
 */
public final class DataVersion {
    public static final String WINDOW_FILE = "window.txt";
    static final List<String> FILES = List.of("replay_trades_v1.csv", "replay_bundles_v1.csv", "validity_v1.csv");
    private static final Pattern LINE = Pattern.compile("([0-9]{6})~([0-9]{6}) ([1-9][0-9]{0,2})");

    private DataVersion() {}

    /** 카드 K05 핵심의 "마지막 N 달"에서 읽는 말(한~열두, 파이썬 prep.window.KO_COUNT와 같다). */
    static final List<String> KO_COUNT = List.of("한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉", "열", "열한", "열두");
    private static final Pattern CARD_LENGTH = Pattern.compile("마지막 (" + String.join("|", KO_COUNT) + ") 달");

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
    public static Window window(Path experiment, String data) throws IOException {
        Map<String, String> want = list(experiment, data);
        Path f = dir(experiment, data).resolve(WINDOW_FILE);
        Hashes.require(f, want.get(WINDOW_FILE));
        return parse(Files.readString(f, StandardCharsets.UTF_8), data + "/" + WINDOW_FILE);
    }

    /** 창 파일의 글(앞뒤 빈칸·줄끝을 뗀 한 줄 'YYYYMM~YYYYMM N') → 창(잠정 길이 N). 꼴이 다르거나 N이 창의 달 수보다 크면 멈춘다. */
    static Window parse(String text, String where) {
        Matcher m = LINE.matcher(text == null ? "" : text.strip());
        if (!m.matches()) {
            throw new IllegalArgumentException(where + "의 꼴은 한 줄 'YYYYMM~YYYYMM N'이다(N은 잠정 길이)");
        }
        try {
            return new Window(m.group(1), m.group(2), Integer.parseInt(m.group(3)));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(where + ": " + e.getMessage());
        }
    }

    /** 도구 자료. 재생 파일 셋·창 파일은 v2 해시 목록, 매물 입력은 expected_v1.txt, 이력 표는 못박은 값과 댄다. */
    public static DataSet load(Path experiment, String data) throws IOException {
        Map<String, String> want = list(experiment, data);
        Path d = dir(experiment, data);
        for (String n : FILES) {
            Hashes.require(d.resolve(n), want.get(n));
        }
        Window w = window(experiment, data);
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
                History.load(history, w), Files.exists(juso) ? AddressBook.load(juso) : AddressBook.empty(), w);
    }

    /** 지문의 data 칸에 넣을 것: 재생 파일 셋과 창 파일은 "v2/이름" 열쇠에 v2 해시 목록의 값(대문자). */
    static void digests(Path experiment, String data, Map<String, String> out) throws IOException {
        Map<String, String> want = list(experiment, data);
        for (String n : names()) {
            out.put(data + "/" + n, want.get(n).toUpperCase());
        }
    }

    /** 카드 K05 핵심이 말하는 잠정 길이("마지막 세 달" → 3). K05가 없거나 그 말이 하나가 아니면 0. */
    static int cardProvMonths(Cards cards) {
        Card k = cards.all().stream().filter(c -> c.id().equals("K05")).findFirst().orElse(null);
        if (k == null) {
            return 0;
        }
        Matcher m = CARD_LENGTH.matcher(k.core());
        int n = 0;
        int found = 0;
        while (m.find()) {
            n = KO_COUNT.indexOf(m.group(1)) + 1;
            found++;
        }
        return found == 1 ? n : 0;
    }

    /**
     * run 지킴(자바 묶음): 카드 K05가 말하는 잠정 길이가 도구 자료의 잠정 길이(창, v1은 재생 창의 두 달)와 다르면 멈출 글. 같으면 null.
     * 카드가 모델에게 가르치는 잠정과 검사기가 보는 잠정이 어긋난 채로 모델을 부르지 않게 한다(5-3의 엔진 길이 지킴을 바꿈).
     */
    static String cardsMismatch(Inputs in, RunSettings s) {
        int c = cardProvMonths(in.cards());
        int n = in.data().window().provMonths();
        if (c == n) {
            return null;
        }
        return "멈춤: 카드(" + s.files().cards() + ") K05의 잠정 길이(" + (c == 0 ? "읽지 못함" : c + "달") + ")가 자료 판 "
                + (s.files().data() == null ? "v1" : s.files().data()) + "의 잠정 길이(" + n + "달)와 다르다. 모델을 부르지 않았다";
    }

    /** 검사 줄의 창 부분: 창과 잠정(창 파일의 길이, 엔진이 그대로 쓴다). */
    public static String checkLine(Window w) {
        return "창 " + w.first() + "~" + w.last() + ", 잠정 " + w.provMonths() + "달 " + w.provFrom() + "~" + w.provTo();
    }
}
