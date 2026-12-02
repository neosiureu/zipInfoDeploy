package com.zipinfo.data.version;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.CallLog;
import com.zipinfo.data.fetch.Molit;
import com.zipinfo.data.juso.JusoClient;
import com.zipinfo.data.juso.JusoException;
import com.zipinfo.data.raw.SnapshotZip;
import com.zipinfo.data.replay.Inputs;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * 키와 경로 보기(3단계 설계 b판 6절, 수집기 probe와 같다): 국토부 API마다 한 번(코드 목록의 첫 코드, 두 달 전, 1건),
 * 도로명주소 한 번(얼린 매물 주소 파일의 첫 검색어). 화면에는 상태와 수, 칸 이름만 낸다(코드·검색어·값은 내지 않는다).
 * 호출은 판 밖 하루 기록에 센다(명령 probe). 파일은 쓰지 않는다.
 */
public final class Probe {
    private Probe() {}

    public static int run(Root root, Path codesFile, Path roadCsv, Clock clock, Supplier<Molit> molitMaker,
                          Function<Runnable, JusoClient> jusoMaker, PrintStream out) throws IOException, InterruptedException {
        CallLog calls = new CallLog(root.calls(), clock, "probe");
        List<String> codes = Inputs.codes(codesFile);
        if (codes.isEmpty()) {
            throw new Stop("코드 목록이 비었다");
        }
        String code = codes.get(0);
        String ym = YearMonth.from(ZonedDateTime.now(clock.withZone(CallLog.KST))).minusMonths(2)
                .format(DateTimeFormatter.ofPattern("yyyyMM"));
        out.println("시험 호출: 코드 목록의 첫 코드, 달 " + ym + ", numOfRows=1");
        int bad = 0;
        Molit molit = molitMaker.get();
        for (String api : Molit.PATHS.keySet()) {
            Molit.Call c = molit.call(api, code, ym, 1, 1, hook(calls, api));
            Molit.Result r = c.result();
            out.println("- " + api + " " + r.status() + " resultCode=" + (r.resultCode().isEmpty() ? "-" : r.resultCode())
                    + " totalCount=" + (r.total().isEmpty() ? "-" : r.total()) + " " + c.wire() + "B " + c.seconds() + "s "
                    + r.note());
            if (r.status().equals("ok") || r.status().equals("zero")) {
                List<String> tags = firstItemTags(c.body());
                if (!tags.isEmpty()) {
                    out.println("    칸 " + tags.size() + "개: " + String.join(", ", tags));
                }
            } else {
                bad++;
            }
        }
        String query = firstQuery(roadCsv);
        if (query == null) {
            out.println("- 도로명주소: 얼린 매물 주소 파일에 검색어가 없어 부르지 않았다");
            bad++;
        } else {
            try {
                JusoClient j = jusoMaker.apply(hook(calls, "juso"));
                JusoClient.Page p = j.call(query, 1, JusoClient.ROAD);
                out.println("- 도로명주소 ok totalCount=" + p.total() + " 이 쪽 결과 " + p.rows().size() + "개 (시도 " + j.calls() + "번)");
            } catch (JusoException e) {
                out.println("- 도로명주소 오류: " + e.getMessage());
                bad++;
            }
        }
        out.println("오늘 하루 기록(probe 포함): " + new java.util.TreeMap<>(calls.snapshot()));
        return bad == 0 ? 0 : 1;
    }

    private static Runnable hook(CallLog calls, String api) {
        return () -> {
            try {
                calls.attempt(api, null);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    static List<String> firstItemTags(byte[] body) {
        List<String> out = new ArrayList<>();
        Element root = SnapshotZip.tryParse(body);
        if (root == null) {
            return out;
        }
        for (Element b : SnapshotZip.children(root, "body")) {
            for (Element its : SnapshotZip.children(b, "items")) {
                for (Element it : SnapshotZip.children(its, "item")) {
                    for (Node n = it.getFirstChild(); n != null; n = n.getNextSibling()) {
                        if (n instanceof Element e) {
                            out.add(SnapshotZip.name(e));
                        }
                    }
                    return out;
                }
            }
        }
        return out;
    }

    /** 얼린 매물 주소 파일의 첫 줄 검색어(화면에 내지 않는다). */
    static String firstQuery(Path roadCsv) throws IOException {
        if (roadCsv == null || !Files.exists(roadCsv)) {
            return null;
        }
        List<List<String>> rows = PyCsv.readAll(roadCsv);
        if (rows.size() < 2) {
            return null;
        }
        if (!rows.get(0).equals(AddressBook.HEADER)) {
            throw new Stop(roadCsv.getFileName() + ": 머리줄이 다르다");
        }
        return rows.get(1).get(0);
    }
}
