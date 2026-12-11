package com.zipinfo.data.juso;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** 가짜 도로명주소 서버(3단계 설계 b판 7절). 127.0.0.1에만 묶는다. 키가 KEY가 아니거나 고정 인자가 빠지면 오류 코드를 준다. */
public final class FakeJuso implements AutoCloseable {
    static {
        // JDK HttpServer는 머리와 본문을 따로 써서, 소켓 지연(Nagle)과 받는 쪽의 지연 응답이 겹치면 응답마다 40ms쯤 늦는다.
        // 가짜 서버만의 일이다(실제 받기와 상관없다). 첫 서버를 만들기 전에 켠다.
        System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    public static final String KEY = "JUSO-GOOD-KEY";

    public record Req(String keyword, int page, int n) {}

    public record Reply(int status, byte[] body, long stallMillis) {
        public static Reply json(String s) {
            return new Reply(200, s.getBytes(StandardCharsets.UTF_8), 0);
        }
    }

    public interface Behavior {
        Reply reply(Req q);
    }

    private final HttpServer server;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    public final Map<String, AtomicInteger> byKeyword = new ConcurrentHashMap<>();
    public final AtomicInteger total = new AtomicInteger();
    private volatile Behavior behavior;

    public FakeJuso(Behavior behavior) throws IOException {
        this.behavior = behavior;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(pool);
        server.start();
    }

    /** 답하는 법을 바꾼다(7-0 시험: make 도중의 도로명주소 오류 갈래). */
    public void behavior(Behavior b) {
        this.behavior = b;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/addrlink/addrLinkApi.do";
    }

    public int calls(String keyword) {
        AtomicInteger a = byKeyword.get(keyword);
        return a == null ? 0 : a.get();
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            Map<String, String> q = new HashMap<>();
            String raw = ex.getRequestURI().getRawQuery();
            if (raw != null) {
                for (String kv : raw.split("&")) {
                    int i = kv.indexOf('=');
                    q.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                            URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
                }
            }
            String kw = q.getOrDefault("keyword", "");
            int n = byKeyword.computeIfAbsent(kw, k -> new AtomicInteger()).incrementAndGet();
            total.incrementAndGet();
            Reply r;
            boolean fixed = "100".equals(q.get("countPerPage")) && "json".equals(q.get("resultType"))
                    && "N".equals(q.get("hstryYn")) && "none".equals(q.get("firstSort")) && "N".equals(q.get("addInfoYn"));
            if (!KEY.equals(q.get("confmKey"))) {
                r = Reply.json(error("E0001", "승인되지 않은 KEY 입니다."));
            } else if (!fixed) {
                r = Reply.json(error("E9999", "고정 인자가 빠졌다"));
            } else {
                r = behavior.reply(new Req(kw, Integer.parseInt(q.getOrDefault("currentPage", "1")), n));
            }
            ex.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            ex.sendResponseHeaders(r.status(), r.body().length == 0 ? -1 : r.body().length);
            OutputStream os = ex.getResponseBody();
            if (r.stallMillis() > 0) {
                os.write(r.body(), 0, r.body().length / 2);
                os.flush();
                try {
                    Thread.sleep(r.stallMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                os.write(r.body(), r.body().length / 2, r.body().length - r.body().length / 2);
            } else if (r.body().length > 0) {
                os.write(r.body());
            }
            os.flush();
        } finally {
            ex.close();
        }
    }

    public static String error(String code, String msg) {
        return "{\"results\":{\"common\":{\"errorCode\":\"" + code + "\",\"errorMessage\":\"" + msg
                + "\",\"totalCount\":\"0\",\"currentPage\":\"1\",\"countPerPage\":\"100\"},\"juso\":null}}";
    }

    /** 결과 하나(칸 열하나 + 다른 칸). i로 값을 바꾼다. */
    public static Map<String, Object> item(int i) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("roadAddr", "가상시 가상로 " + i);
        m.put("roadAddrPart1", "가상시 가상로 " + i);
        m.put("jibunAddr", "가상시 가상동 " + i);
        m.put("admCd", "1100000000");
        m.put("zipNo", "01234");
        m.put("siNm", "가상시");
        m.put("sggNm", "");
        m.put("emdNm", "가상동");
        m.put("liNm", "");
        m.put("mtYn", "0");
        m.put("lnbrMnnm", String.valueOf(i));
        m.put("lnbrSlno", "0");
        m.put("bdMgtSn", String.valueOf(1000000 + i));
        return m;
    }

    public static String ok(Object totalCount, List<Map<String, Object>> items) {
        StringBuilder b = new StringBuilder("{\"results\":{\"common\":{\"errorCode\":\"0\",\"errorMessage\":\"정상\",\"totalCount\":");
        b.append(totalCount instanceof String s ? "\"" + s + "\"" : String.valueOf(totalCount));
        b.append("},\"juso\":[");
        for (int k = 0; k < items.size(); k++) {
            if (k > 0) {
                b.append(',');
            }
            b.append('{');
            int j = 0;
            for (Map.Entry<String, Object> e : items.get(k).entrySet()) {
                if (j++ > 0) {
                    b.append(',');
                }
                Object v = e.getValue();
                b.append('"').append(e.getKey()).append("\":").append(v == null ? "null" : v instanceof String s ? "\"" + s + "\"" : v);
            }
            b.append('}');
        }
        return b.append("]}}").toString();
    }

    /** total건을 100건씩 나눠 주는 behavior. */
    public static Behavior pages(int total) {
        return q -> {
            List<Map<String, Object>> items = new ArrayList<>();
            for (int i = (q.page() - 1) * 100; i < Math.min(total, q.page() * 100); i++) {
                items.add(item(i + 1));
            }
            return Reply.json(ok(String.valueOf(total), items));
        };
    }

    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }
}
