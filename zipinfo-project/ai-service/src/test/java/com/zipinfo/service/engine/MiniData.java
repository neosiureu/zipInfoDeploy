package com.zipinfo.service.engine;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.History;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.ai.data.ListingMeta;
import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.ai.tools.DataSet;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 시험용 작은 판 자료(ai-core 시험의 Fixture와 같은 모양). 이름과 코드는 모두 지어낸 것이다(가나도 다라시 마바구, 99991 등).
 * 아파트 매매 네 건(202610)이 있어 trade_stats·compare_prices·submit_report로 실행 하나를 끝까지 돌릴 수 있다.
 */
public final class MiniData {
    public static final String CID = "apt|99991|가동|0|12|0";
    public static final String ROAD = "가나도 다라시 마바구 가로 1";

    private MiniData() {}

    static void write(Path p, String... lines) throws IOException {
        Files.writeString(p, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    public static DataSet data(Path dir) throws IOException {
        return data(dir, null);
    }

    /** addresses가 null이면 작은 주소 파일 하나(ROAD)를 쓴다. */
    public static DataSet data(Path dir, AddressSource addresses) throws IOException {
        return data(dir, addresses, DataFiles.WINDOW_V1);
    }

    /** 창을 정해서(판 바꾸기 시험용). 거래는 202610뿐이라 창 안이면 된다. */
    public static DataSet data(Path dir, AddressSource addresses, com.zipinfo.ai.data.Window window) throws IOException {
        Files.createDirectories(dir);
        write(dir.resolve("bundles.csv"), String.join(",", TradeStore.BUNDLE_HEADER),
                "apt_trade,99991,202609,0,0,0,0", "apt_trade,99991,202610,4,4,0,0", "apt_trade,99990,202610,0,0,0,0",
                "apt_rent,99991,202610,0,0,0,0", "apt_rent,99991,202609,0,0,0,0");
        String h = String.join(",", TradeStore.TRADE_HEADER);
        write(dir.resolve("trades.csv"), h,
                "apt_trade,99991,202610,1,0,3,매매,apt|99991|가동|0|12|0,9999110100,가동,12,가단지,84.97,5,2001,30000,,,가동",
                "apt_trade,99991,202610,1,1,9,매매,apt|99991|가동|0|12|0,9999110100,가동,12,가단지,59.5,3,2001,24000,,,가동",
                "apt_trade,99991,202610,1,2,11,매매,apt|99991|나동|1|7|3,9999110200,나동,산7-3,나단지,100,10,2010,52000,,,나동",
                "apt_trade,99991,202610,1,3,20,매매,apt|99991|가동|0|20|0,9999110100,가동,20,다단지,84,7,1999,33600,,,가동");
        write(dir.resolve("history.csv"), String.join(",", History.HEADER),
                "9999000000,가나도 다라시,,,현존,9900000000,99_990",
                "9999010100,가나도 다라시 가동,,20260131,폐지,9999000000,99_990",
                "9999100000,가나도 다라시 마바구,20260201,,현존,9900000000,99_991",
                "9999110100,가나도 다라시 마바구 가동,20260201,,현존,9999100000,99_991",
                "9999110200,가나도 다라시 마바구 나동,20260201,,현존,9999100000,99_991");
        write(dir.resolve("validity.csv"), String.join(",", ValidityTable.HEADER),
                "99991,apt_trade,202609,99990,0,1,,true_zero", "99991,apt_trade,202609,99991,0,1,,true_zero",
                "99991,apt_trade,202610,99990,0,0,99991,one", "99991,apt_trade,202610,99991,4,1,,one");
        write(dir.resolve("juso.csv"), String.join(",", AddressBook.HEADER),
                ROAD + ",1,1,T,1,9999110100,99000," + ROAD + ",가나도,다라시 마바구,가동,,0,12,0,9999110100100120000000001");
        return new DataSet(TradeStore.load(dir.resolve("trades.csv"), dir.resolve("bundles.csv")),
                ValidityTable.load(dir.resolve("validity.csv")), History.load(dir.resolve("history.csv"), window),
                addresses == null ? AddressBook.load(dir.resolve("juso.csv")) : addresses, window);
    }

    /** 매매 3억 5천, 84㎡, 5층 매물. */
    public static Listing listing(String key) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("stockName", "가단지");
        f.put("stockAddress", "99000^^^" + ROAD + "^^^");
        f.put("stockForm", "1");
        f.put("stockType", "0");
        f.put("stockSellPrice", "350000000");
        f.put("stockFeeMonth", "0");
        f.put("exclusiveArea", "84");
        f.put("currentFloor", "5");
        f.put("useApprovalDate", "2001-05-01");
        Map<String, Long> ev = new LinkedHashMap<>();
        ev.put("매물.가격", 350_000_000L);
        ev.put("매물.월세", 0L);
        ev.put("매물.면적", 84L);
        ev.put("매물.층", 5L);
        return new Listing(key, f, ev);
    }

    /** 백엔드가 넘기는 DB 꼴 아홉 칸(월세 칸은 null). price는 가격 글(다시 쓰기 열쇠를 바꿀 때 쓴다). */
    public static java.util.Map<String, String> dbForm(String price) {
        java.util.Map<String, String> m = new java.util.HashMap<>(listing("x").fields());
        m.put("stockSellPrice", price);
        m.put("stockFeeMonth", null);
        return m;
    }

    public static ListingMeta meta(String key) {
        return new ListingMeta(key, CID, "매매", "-", "service");
    }
}
