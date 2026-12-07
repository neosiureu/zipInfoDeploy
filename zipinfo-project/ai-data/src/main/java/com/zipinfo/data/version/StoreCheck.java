package com.zipinfo.data.version;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.data.clean.PyCsv;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 지금 판을 엔진처럼 열어 본다(읽기만, 3단계 설계 b판 7절의 마지막 확인). VersionStore로 열고 묶음·거래·유효성 줄 수를 낸다.
 * 실험 폴더에 순서 2 결과(prep/out)가 있으면 DataFiles.load(실험 폴더)로도 열어, 묶음 수·묶음마다 거래 수·유효성 판정이 같은지 댄다.
 * 판의 창(첫 달~마지막 달)이 DataFiles.WINDOW_V1과 다르면 대지 않는다(창이 다르면 묶음부터 다르다, 5단계 d판 3절).
 * 잠정 길이는 대지 않는다(판은 규칙 값, 재생 자료는 두 달이다. 대는 묶음·거래·유효성은 잠정과 상관없다, 자바 묶음).
 */
public final class StoreCheck {
    private StoreCheck() {}

    public static int run(Root root, Path experiment, PrintStream out) throws IOException {
        Path history = experiment.resolve("frozen/codego/codego_history_v1.csv");
        Path road = experiment.resolve("frozen/juso_road_v1.csv");
        AddressBook addr = Files.exists(road) ? AddressBook.load(road) : AddressBook.empty();
        try (VersionStore store = VersionStore.open(root.dir, history, addr, line -> { })) {
            VersionStore.Pinned p = store.pin();
            Path v = root.version(p.id());
            List<List<String>> bundles = PyCsv.readAll(v.resolve("replay_bundles_v1.csv"));
            List<List<String>> validity = PyCsv.readAll(v.resolve("validity_v1.csv"));
            TradeStore t = (TradeStore) p.data().trades();
            Window w = VersionWindow.of(VersionInfo.read(v.resolve(VersionInfo.NAME)));
            out.println("판 " + p.id() + "을 열었다: 창 " + VersionWindow.text(w) + ", 묶음 " + t.bundleCount() + ", 거래 "
                    + trades(t, bundles) + ", 유효성 줄 " + (validity.size() - 1));
            if (!VersionWindow.text(w).equals(VersionWindow.text(DataFiles.WINDOW_V1))) {
                out.println("판의 창이 " + VersionWindow.text(DataFiles.WINDOW_V1) + "가 아니라 DataFiles.load(실험 폴더)와 대지 않았다");
                return 0;
            }
            if (!Files.exists(experiment.resolve("prep/out/replay_trades_v1.csv"))) {
                out.println("실험 폴더에 prep/out이 없어 DataFiles.load와 대지 않았다");
                return 0;
            }
            DataSet ref = DataFiles.load(experiment);
            TradeStore r = (TradeStore) ref.trades();
            boolean sameBundles = r.bundleCount() == t.bundleCount();
            long diffTrades = 0;
            for (List<String> b : bundles.subList(1, bundles.size())) {
                if (r.trades(b.get(0), b.get(1), b.get(2)).size() != t.trades(b.get(0), b.get(1), b.get(2)).size()
                        || !Objects.equals(r.received(b.get(0), b.get(1), b.get(2)), t.received(b.get(0), b.get(1), b.get(2)))) {
                    diffTrades++;
                }
            }
            long diffValidity = 0;
            for (List<String> row : validity.subList(1, validity.size())) {
                if (!ref.validity().judge(row.get(0), row.get(1), row.get(2), row.get(3))
                        .equals(p.data().validity().judge(row.get(0), row.get(1), row.get(2), row.get(3)))) {
                    diffValidity++;
                }
            }
            boolean same = sameBundles && diffTrades == 0 && diffValidity == 0;
            out.println("DataFiles.load(실험 폴더)와: 묶음 수 " + (sameBundles ? "같음" : "다름") + ", 거래 수가 다른 묶음 " + diffTrades
                    + ", 판정이 다른 유효성 줄 " + diffValidity + " → " + (same ? "같음" : "다름"));
            return same ? 0 : 1;
        }
    }

    static long trades(TradeStore t, List<List<String>> bundles) {
        long n = 0;
        for (List<String> b : bundles.subList(1, bundles.size())) {
            n += t.trades(b.get(0), b.get(1), b.get(2)).size();
        }
        return n;
    }
}
