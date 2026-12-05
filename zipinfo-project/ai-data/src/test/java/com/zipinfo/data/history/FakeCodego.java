package com.zipinfo.data.history;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

/**
 * 가짜 code.go.kr(5단계 d판 4절). 127.0.0.1에만 묶는다. GET /stdcode/regCodeL.do의 물음 칸이 얼린 쪽을 받은 고리와 같아야 하고
 * (시도·시군구 말고), 다르면 400이다. 답은 behavior가 정한다. 기본은 폴더의 같은 이름 쪽(시도_시군구.html, 시도 통째는
 * 시도_all.html)이고 없으면 404다. 본문은 gzip으로 보낸다.
 */
public final class FakeCodego implements AutoCloseable {
    static {
        System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    /** 시도·시군구 말고 늘 같은 칸(얼린 쪽을 받은 고리). */
    public static final Map<String, String> FIXED = fixed();

    private static Map<String, String> fixed() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String kv : List.of("cPage=1", "pageSize=300", "umdCd=*", "riCd=*", "disuseAt=ALL", "codeseId=00002", "chkHigh=0",
                "chkCrtDt=0", "chkClsDt=0", "chkWantCnt=3", "searchOk=0")) {
            String[] p = kv.split("=");
            m.put(p[0], p[1]);
        }
        return Collections.unmodifiableMap(m);
    }

    /** 답 하나. status가 0이면 머리도 보내지 않고 연결을 끊는다. */
    public record Reply(int status, byte[] body) {
        public static Reply page(String text) {
            return new Reply(200, text.getBytes(StandardCharsets.UTF_8));
        }

        public static Reply drop() {
            return new Reply(0, new byte[0]);
        }
    }

    /** page는 "99_999"·"99_all" 꼴(시도_시군구, 시도 통째), n은 그 쪽으로 온 몇 번째 요청인지(1부터). */
    public interface Behavior {
        Reply reply(String page, int n) throws IOException;
    }

    /** 폴더의 쪽을 그대로 준다. */
    public static Behavior serving(Path dir) {
        return (page, n) -> {
            Path f = dir.resolve(page + ".html");
            return Files.exists(f) ? new Reply(200, Files.readAllBytes(f)) : new Reply(404, "없다".getBytes(StandardCharsets.UTF_8));
        };
    }

    private final HttpServer server;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    public final AtomicInteger total = new AtomicInteger();
    public final Map<String, AtomicInteger> byPage = new ConcurrentHashMap<>();
    public final List<String> rawQueries = Collections.synchronizedList(new ArrayList<>());
    private volatile Behavior behavior;

    public FakeCodego(Behavior behavior) throws IOException {
        this.behavior = behavior;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(pool);
        server.start();
    }

    public void behavior(Behavior b) {
        this.behavior = b;
    }

    public String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public int calls(String page) {
        AtomicInteger a = byPage.get(page);
        return a == null ? 0 : a.get();
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String raw = ex.getRequestURI().getRawQuery();
            rawQueries.add(raw == null ? "" : raw);
            total.incrementAndGet();
            Map<String, String> q = new LinkedHashMap<>();
            if (raw != null) {
                for (String kv : raw.split("&")) {
                    int i = kv.indexOf('=');
                    q.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                            URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
                }
            }
            String sido = q.remove("sidoCd");
            String sgg = q.remove("sggCd");
            if (!ex.getRequestMethod().equals("GET") || !ex.getRequestURI().getRawPath().equals("/stdcode/regCodeL.do")
                    || !q.equals(FIXED) || sido == null || !sido.matches("[0-9]{2}") || sgg == null
                    || !sgg.matches("[0-9]{3}|\\*")) {
                send(ex, new Reply(400, "물음 꼴이 다르다".getBytes(StandardCharsets.UTF_8)));
                return;
            }
            String page = sido + "_" + (sgg.equals("*") ? "all" : sgg);
            int n = byPage.computeIfAbsent(page, k -> new AtomicInteger()).incrementAndGet();
            Reply r = behavior.reply(page, n);
            if (r.status() == 0) {
                ex.close();
                return;
            }
            send(ex, r);
        } catch (RuntimeException | IOException e) {
            ex.close();
        }
    }

    private static void send(HttpExchange ex, Reply r) throws IOException {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(gz)) {
            g.write(r.body());
        }
        byte[] wire = gz.toByteArray();
        ex.getResponseHeaders().set("Content-Type", "text/html;charset=UTF-8");
        ex.getResponseHeaders().set("Content-Encoding", "gzip");
        ex.sendResponseHeaders(r.status(), wire.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(wire);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }
}
