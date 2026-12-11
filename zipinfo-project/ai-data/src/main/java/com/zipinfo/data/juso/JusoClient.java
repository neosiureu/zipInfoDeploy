package com.zipinfo.data.juso;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.data.clean.PyText;
import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.fetch.Molit;
import com.zipinfo.data.fetch.Transport;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 도로명주소 검색 API 한 쪽 부르기(파이썬 picker/juso.py와 prep/juso_road.py의 _call을 옮김, 3단계 설계 b판 4.2·4.3).
 * 고정 인자, 다시 부르기(통신 오류만 2·5초 뒤), 응답 꼴과 칸 꼴 확인이 파이썬과 같다. 다른 것은 제한 시간(Http)과,
 * 시도마다 부르는 셈(attempt, 하루 호출 기록)이다.
 * 응답 읽기도 파이썬 json.loads에 맞췄다: UTF-8이 아니거나 BOM이 있거나 뒤에 다른 글이 붙으면 꼴이 다르다고 멈추고,
 * juso 칸은 파이썬처럼 거짓 값(없음, null, 빈 목록·글, 0, false)이면 결과 없음으로 본다.
 * 실패는 {@link JusoException}이다. 글에는 키와 값(주소)을 넣지 않는다(칸 이름만).
 */
public final class JusoClient {
    public static final String DEFAULT_URL = "https://business.juso.go.kr/addrlink/addrLinkApi.do";
    public static final String KEY_ENV = "JUSO_KEY";
    /** 결과를 바꿀 수 있는 요청 값은 기본값에 맡기지 않고 적는다(파이썬 FIXED, 같은 차례). */
    static final Map<String, String> FIXED;
    static final List<Integer> RETRY_WAITS = List.of(2, 5);
    /**
     * 키 갈래의 오류 코드(7-0 설계 d판 5.5절): E0001 승인되지 않은 KEY, E0002 승인되지 않은 사이트, E0003 정상적인 경로로 접속하시기 바랍니다,
     * E0014 개발승인키 기간 만료. 기다려도 풀리지 않는 승인·경로 문제다. 검색어 꼴 오류(E0005~E0013, E0015)와 시스템 오류(-999)는 부르기 갈래다.
     */
    static final java.util.Set<String> KEY_CODES = java.util.Set.of("E0001", "E0002", "E0003", "E0014");
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("countPerPage", "100");
        m.put("resultType", "json");
        m.put("hstryYn", "N");
        m.put("firstSort", "none");
        m.put("addInfoYn", "N");
        FIXED = java.util.Collections.unmodifiableMap(m);
    }

    /** 칸 꼴: 정규식(전체가 맞아야), 비지 않은 글(NONBLANK), 아무 글(ANY). 글이 아닌 값(null, 숫자)은 늘 어긋남이다. */
    public record Form(Pattern regex, boolean nonBlank) {
        public static final Form NONBLANK = new Form(null, true);
        public static final Form ANY = new Form(null, false);

        public static Form of(String rx) {
            return new Form(Pattern.compile(rx), false);
        }

        boolean ok(JsonNode v) {
            if (v == null || !v.isTextual()) {
                return false;
            }
            String s = v.textValue();
            if (regex != null) {
                return regex.matcher(s).matches();
            }
            return !nonBlank || !PyText.strip(s).isEmpty();
        }
    }

    /** 지번 검색(picker/juso.py FIELD_FORMS) 칸 일곱. */
    public static final Map<String, Form> JIBUN;
    /** 매물 주소 검색(prep/juso_road.py FORMS) 칸 열하나. */
    public static final Map<String, Form> ROAD;

    static {
        Map<String, Form> j = new LinkedHashMap<>();
        j.put("admCd", Form.of("[0-9]{10}"));
        j.put("zipNo", Form.of("[0-9]{5}"));
        j.put("roadAddrPart1", Form.NONBLANK);
        j.put("mtYn", Form.of("[01]"));
        j.put("lnbrMnnm", Form.of("[0-9]+"));
        j.put("lnbrSlno", Form.of("[0-9]+"));
        j.put("bdMgtSn", Form.of("[0-9]+"));
        JIBUN = java.util.Collections.unmodifiableMap(j);
        Map<String, Form> r = new LinkedHashMap<>();
        r.put("admCd", Form.of("[0-9]{10}"));
        r.put("zipNo", Form.of("[0-9]{5}"));
        r.put("roadAddrPart1", Form.NONBLANK);
        r.put("siNm", Form.NONBLANK);
        r.put("sggNm", Form.ANY);
        r.put("emdNm", Form.NONBLANK);
        r.put("liNm", Form.ANY);
        r.put("mtYn", Form.of("[01]"));
        r.put("lnbrMnnm", Form.of("[0-9]+"));
        r.put("lnbrSlno", Form.of("[0-9]+"));
        r.put("bdMgtSn", Form.of("[0-9]+"));
        ROAD = java.util.Collections.unmodifiableMap(r);
    }

    public record Page(BigInteger total, List<List<String>> rows) {}

    private final Transport http;
    private final String url;
    private final String key;
    private final List<Integer> waits;
    private final Molit.Sleeper sleeper;
    private final Runnable attempt;
    private int calls;

    /** attempt는 HTTP 시도마다(다시 부르기 포함) 한 번씩 불린다(하루 호출 기록). */
    public JusoClient(Transport http, String url, String key, List<Integer> waits, Molit.Sleeper sleeper, Runnable attempt) {
        if (key == null || key.isBlank()) {
            throw new JusoException("부르기 모드에는 환경 변수 " + KEY_ENV + "가 있어야 한다", true);
        }
        this.http = http;
        this.url = url;
        this.key = key.strip();
        this.waits = waits;
        this.sleeper = sleeper;
        this.attempt = attempt;
    }

    public synchronized int calls() {
        return calls;
    }

    private synchronized void counted() {
        calls++;
    }

    URI uri(String query, int page) {
        StringBuilder q = new StringBuilder();
        Map<String, String> params = new LinkedHashMap<>(FIXED);
        params.put("confmKey", key);
        params.put("currentPage", String.valueOf(page));
        params.put("keyword", query);
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (q.length() > 0) {
                q.append('&');
            }
            q.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        try {
            return URI.create(url + "?" + q);
        } catch (IllegalArgumentException e) {
            throw new JusoException("도로명주소 주소를 만들 수 없다(주소 꼴)");
        }
    }

    String mask(String text) {
        String t = Http.mask(text);
        for (String s : List.of(key, URLEncoder.encode(key, StandardCharsets.UTF_8))) {
            if (!s.isEmpty()) {
                t = t.replace(s, "***");
            }
        }
        return t;
    }

    /** 한 쪽. 파이썬 _call과 같은 곳에서 실패한다. */
    public Page call(String query, int page, Map<String, Form> forms) throws InterruptedException {
        Http.Response r = null;
        List<Integer> plan = new ArrayList<>(waits);
        plan.add(null);
        for (Integer wait : plan) {
            attempt.run();
            try {
                r = http.get(uri(query, page), "zipinfo-example-picker");
                counted();
                break;
            } catch (IOException e) {
                counted();
                if (wait == null) {
                    throw new JusoException("도로명주소 통신 오류: " + e.getClass().getSimpleName() + ": " + mask(e.getMessage()));
                }
                sleeper.sleep(wait * 1000L);
            } catch (IllegalArgumentException e) {
                // 주소 꼴을 HttpClient가 거절했다. 그 글에는 키가 든 주소가 실리므로 내지 않는다.
                throw new JusoException("도로명주소 주소로 부를 수 없다(주소 꼴)");
            }
        }
        if (r.status() != 200) {
            throw new JusoException("도로명주소 HTTP " + r.status());
        }
        JsonNode res;
        JsonNode common;
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(r.body())).toString();
            if (text.startsWith("\uFEFF")) {
                throw new JusoException("도로명주소 응답 꼴이 다르다");
            }
            JsonNode doc = JSON.readTree(text);
            res = doc == null ? null : doc.get("results");
            common = res == null ? null : res.get("common");
            if (res == null || !res.isObject() || common == null || !common.isObject()) {
                throw new JusoException("도로명주소 응답 꼴이 다르다");
            }
        } catch (IOException e) {
            throw new JusoException("도로명주소 응답 꼴이 다르다");
        }
        String code = pyStr(common.get("errorCode"));
        if (!code.equals("0")) {
            throw new JusoException("도로명주소 오류 " + code + ": " + mask(pyStr(common.get("errorMessage"))), KEY_CODES.contains(code));
        }
        BigInteger total = PyText.readDigits(pyStr(common.get("totalCount")));
        if (total == null) {
            throw new JusoException("도로명주소 totalCount 꼴");
        }
        JsonNode items = res.get("juso");
        List<List<String>> out = new ArrayList<>();
        if (!pyFalsy(items)) {
            if (!items.isArray()) {
                throw new JusoException("도로명주소 응답 꼴이 다르다");
            }
            int i = 0;
            for (JsonNode it : items) {
                i++;
                if (!it.isObject()) {
                    throw new JusoException("도로명주소 응답 꼴이 다르다");
                }
                List<String> bad = new ArrayList<>();
                List<String> vals = new ArrayList<>();
                for (Map.Entry<String, Form> f : forms.entrySet()) {
                    JsonNode v = it.get(f.getKey());
                    if (!f.getValue().ok(v)) {
                        bad.add(f.getKey());
                    }
                    vals.add(v != null && v.isTextual() ? v.textValue() : "");
                }
                if (!bad.isEmpty()) {
                    throw new JusoException("도로명주소 결과 칸의 꼴이 다르다(" + page + "쪽 " + i + "번째 결과): " + String.join(", ", bad));
                }
                out.add(vals);
            }
        }
        return new Page(total, out);
    }

    /** 파이썬 truthiness의 거짓: 없음, null, false, 0, 빈 글, 빈 목록, 빈 사전. */
    static boolean pyFalsy(JsonNode v) {
        if (v == null || v.isNull() || v.isMissingNode()) {
            return true;
        }
        if (v.isBoolean()) {
            return !v.booleanValue();
        }
        if (v.isNumber()) {
            return v.isIntegralNumber() ? v.bigIntegerValue().signum() == 0 : v.doubleValue() == 0.0;
        }
        if (v.isTextual()) {
            return v.textValue().isEmpty();
        }
        return (v.isArray() || v.isObject()) && v.size() == 0;
    }

    /** 파이썬 str(dict.get(k, "")): 없으면 "", null이면 "None", 글이면 그대로, 수면 그 글. */
    static String pyStr(JsonNode v) {
        if (v == null) {
            return "";
        }
        if (v.isNull()) {
            return "None";
        }
        if (v.isTextual()) {
            return v.textValue();
        }
        if (v.isBoolean()) {
            return v.booleanValue() ? "True" : "False";
        }
        return v.asText();
    }
}
