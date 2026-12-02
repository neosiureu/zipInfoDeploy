package com.zipinfo.data.fetch;

import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.PyText;
import com.zipinfo.data.raw.SnapshotZip;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.w3c.dom.Element;

/**
 * 국토부 실거래가 API 부르기(파이썬 수집기 molit_snapshot.py의 APIS·build_url·classify·call_with_retry를 옮김, 3단계 설계 b판 3.1).
 * 다른 것은 제한 시간(Http)과, 시도마다 부르는 셈(attempt)뿐이다.
 */
public final class Molit {
    public static final String DEFAULT_BASE = "https://apis.data.go.kr/1613000";
    public static final String KEY_ENV = "MOLIT_SERVICE_KEY";
    /** 경로는 데이터셋 화면의 호출 주소대로다(수집기 APIS 표, 2026-11-08 대조). 차례도 수집기와 같다. */
    public static final Map<String, String> PATHS;
    public static final int NUM_ROWS = 1000;
    public static final List<Integer> RETRY_WAITS = List.of(2, 4, 8, 16, 30, 60);
    static final Set<String> OK_CODES = Set.of("00", "000");
    static final String QUOTA_TEXT = "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR";

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("apt_trade", "RTMSDataSvcAptTradeDev/getRTMSDataSvcAptTradeDev");
        m.put("apt_rent", "RTMSDataSvcAptRent/getRTMSDataSvcAptRent");
        m.put("rh_trade", "RTMSDataSvcRHTrade2/getRTMSDataSvcRHTrade2");
        m.put("rh_rent", "RTMSDataSvcRHRent/getRTMSDataSvcRHRent");
        m.put("offi_trade", "RTMSDataSvcOffiTrade/getRTMSDataSvcOffiTrade");
        m.put("offi_rent", "RTMSDataSvcOffiRent/getRTMSDataSvcOffiRent");
        PATHS = java.util.Collections.unmodifiableMap(m);
    }

    /** 가른 끝: status는 ok(건 있음)·zero(성공, 0건)·throttle(초당 한도)·quota(일일 한도)·auth(키 문제)·error. */
    public record Result(String status, String resultCode, String total, String items, String note) {}

    /** 시도 하나의 끝(다시 부르기를 다 한 뒤의 마지막 것). */
    public record Call(Result result, byte[] body, int wire, double seconds, int httpStatus) {}

    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final Transport http;
    private final String base;
    private final String key;
    private final List<Integer> waits;
    private final Sleeper sleeper;

    public Molit(Transport http, String base, String key, List<Integer> waits, Sleeper sleeper) {
        if (key == null || key.isBlank()) {
            throw new Stop("환경 변수 " + KEY_ENV + "가 비어 있다");
        }
        this.http = http;
        this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.key = key.strip();
        this.waits = waits;
        this.sleeper = sleeper;
        if (!usableInQuery(this.key)) {
            throw new Stop("환경 변수 " + KEY_ENV + "의 꼴을 주소에 쓸 수 없다(따옴표나 빈칸이 섞였거나 %가 깨졌을 수 있다). 키를 다시 넣는다");
        }
    }

    /**
     * 키를 주소에 그대로 넣을 수 있는가(상대 a판 묶음 검토: %가 든 키는 다시 인코딩하지 않으므로, 꼴이 깨지면 주소를 만들다
     * IllegalArgumentException이 나고 그 글에 키가 통째로 실린다). 글은 어디에도 내지 않고 참·거짓만 낸다.
     */
    static boolean usableInQuery(String key) {
        String k = key.contains("%") ? key : enc(key);
        try {
            URI u = URI.create("http://h/p?serviceKey=" + k);
            return ("serviceKey=" + k).equals(u.getRawQuery());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 수집기 build_url: %가 든 키(이미 인코딩된 키)는 다시 인코딩하지 않는다. 인자 차례는 serviceKey, LAWD_CD, DEAL_YMD, numOfRows, pageNo. */
    URI url(String api, String code, String ym, int rows, int page) {
        String path = PATHS.get(api);
        if (path == null) {
            throw new IllegalArgumentException("모르는 API 이름: " + api);
        }
        String k = key.contains("%") ? key : enc(key);
        String q = "serviceKey=" + k + "&LAWD_CD=" + enc(code) + "&DEAL_YMD=" + enc(ym) + "&numOfRows=" + rows + "&pageNo="
                + page;
        try {
            return URI.create(base + "/" + path + "?" + q);
        } catch (IllegalArgumentException e) {
            throw new Stop("국토부 주소를 만들 수 없다(주소 꼴)");
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** 키를 가린 글(정규식으로 인자를 가리고, 키 글자 그대로와 인코딩한 것도 가린다). */
    public String mask(String text) {
        String t = Http.mask(text);
        for (String s : List.of(key, enc(key))) {
            if (!s.isEmpty()) {
                t = t.replace(s, "***");
            }
        }
        return t;
    }

    /** 수집기 classify(같은 차례). 일일 한도는 HTTP 상태보다 먼저 가른다. */
    static Result classify(int httpStatus, byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        Element root = body.length == 0 ? null : SnapshotZip.tryParse(body);
        String tag = root == null ? "" : SnapshotZip.name(root);
        if (tag.equals("OpenAPI_ServiceResponse")) {
            String authMsg = SnapshotZip.findText(root, "cmmMsgHeader", "returnAuthMsg");
            String reason = PyText.strip(SnapshotZip.findText(root, "cmmMsgHeader", "returnReasonCode"));
            String errMsg = SnapshotZip.findText(root, "cmmMsgHeader", "errMsg");
            String note = PyText.strip("HTTP " + httpStatus + " " + errMsg + " " + authMsg + " (" + reason + ")");
            if (reason.equals("22") || (authMsg.contains("EXCEEDS") && !authMsg.contains("PER_SECOND"))) {
                return new Result("quota", reason, "", "", note);
            }
            if (httpStatus == 429 || authMsg.contains("PER_SECOND")) {
                return new Result("throttle", reason, "", "", note);
            }
            if (Set.of("20", "30", "31", "32").contains(reason) || authMsg.contains("SERVICE_KEY")
                    || authMsg.contains("ACCESS_DENIED")) {
                return new Result("auth", reason, "", "", note);
            }
            return new Result("error", reason, "", "", note);
        }
        if (text.contains(QUOTA_TEXT) && !text.contains("PER_SECOND")) {
            return new Result("quota", "", "", "", "HTTP " + httpStatus + " 일일 한도 문구");
        }
        if (httpStatus == 429 || text.contains("PER_SECOND")) {
            return new Result("throttle", "", "", "", "HTTP " + httpStatus + " 초당 한도");
        }
        if (!tag.equals("response")) {
            String head = text.codePointCount(0, text.length()) > 120 ? text.substring(0, text.offsetByCodePoints(0, 120))
                    : text;
            String snippet = head.replaceAll("(?U)\\s+", " ");
            return new Result("error", "", "", "", "HTTP " + httpStatus + ", XML 아님(점검·장애 가능성): " + snippet);
        }
        String code = PyText.strip(SnapshotZip.findText(root, "header", "resultCode"));
        String msg = PyText.strip(SnapshotZip.findText(root, "header", "resultMsg"));
        if (httpStatus >= 400) {
            return new Result("error", code, "", "", PyText.strip("HTTP " + httpStatus + " " + msg));
        }
        if (!OK_CODES.contains(code)) {
            return new Result("error", code, "", "", msg.isEmpty() ? "resultCode 오류" : msg);
        }
        int items = 0;
        for (Element b : SnapshotZip.children(root, "body")) {
            for (Element its : SnapshotZip.children(b, "items")) {
                items += SnapshotZip.children(its, "item").size();
            }
        }
        String totalText = PyText.strip(SnapshotZip.findText(root, "body", "totalCount"));
        BigInteger t = PyText.readDigits(totalText);
        BigInteger total = t != null ? t : BigInteger.valueOf(items);
        return new Result(total.signum() > 0 ? "ok" : "zero", code, total.toString(), String.valueOf(items), msg);
    }

    /**
     * 수집기 call_with_retry: 한도·통신·서버 장애는 기다렸다가 다시 부른다. quota·auth와 4xx는 바로 돌려준다.
     * attempt는 HTTP 시도마다(재시도 포함) 한 번씩 불린다(하루 호출 수 세기).
     */
    public Call call(String api, String code, String ym, int rows, int page, Runnable attempt) throws InterruptedException {
        Call last = null;
        List<Integer> plan = new ArrayList<>(waits);
        plan.add(null);
        for (Integer wait : plan) {
            long started = System.nanoTime();
            attempt.run();
            int httpStatus;
            byte[] body;
            int wire;
            Result result;
            try {
                Http.Response r = http.get(url(api, code, ym, rows, page), "molit-snapshot/1.0");
                httpStatus = r.status();
                body = r.body();
                wire = r.wireBytes();
                result = classify(httpStatus, body);
            } catch (IOException e) {
                httpStatus = 0;
                body = new byte[0];
                wire = 0;
                result = new Result("error", "", "", "", "통신 오류: " + e.getClass().getSimpleName() + ": " + mask(e.getMessage()));
            } catch (IllegalArgumentException e) {
                // 주소 꼴(예: 호스트 없는 주소)을 HttpClient가 거절했다. 그 글에는 키가 든 주소가 실리므로 내지 않는다.
                throw new Stop("국토부 주소로 부를 수 없다(주소 꼴)");
            }
            double seconds = Math.round((System.nanoTime() - started) / 1e7) / 100.0;
            last = new Call(new Result(result.status(), result.resultCode(), result.total(), result.items(),
                    mask(result.note())), body, wire, seconds, httpStatus);
            String st = result.status();
            if (st.equals("ok") || st.equals("zero") || st.equals("quota") || st.equals("auth") || wait == null) {
                return last;
            }
            boolean retryable = st.equals("throttle") || httpStatus == 0 || httpStatus >= 500
                    || (httpStatus == 200 && result.note().contains("XML 아님"));
            if (!retryable) {
                return last;
            }
            sleeper.sleep(wait * 1000L);
        }
        return last;
    }
}
