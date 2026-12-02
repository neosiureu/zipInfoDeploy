package com.zipinfo.data.fetch;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 가짜 국토부 서버(3단계 설계 b판 7절). 127.0.0.1에만 묶는다(윈도 방화벽 창이 뜨지 않게).
 * 수집기 시험(mock_molit·mock_molit2)의 갈래를 옮겼다. 응답은 behavior가 정하고, 기본은 코드마다 5건이다.
 * 키가 "GOOD KEY/+="(인코딩 두 꼴 모두)가 아니면 공통 오류 30을 준다.
 */
public final class FakeMolit implements AutoCloseable {
    static {
        // JDK HttpServer는 머리와 본문을 따로 써서, 소켓 지연(Nagle)과 받는 쪽의 지연 응답이 겹치면 응답마다 40ms쯤 늦는다.
        // 가짜 서버만의 일이다(실제 받기와 상관없다). 첫 서버를 만들기 전에 켠다.
        System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    public static final String KEY = "GOOD KEY/+=";
    public static final String KEY_ENCODED = "GOOD%20KEY%2F%2B%3D";

    /** 요청 하나. n은 이 코드로 온 몇 번째 요청인지(1부터). */
    public record Req(String path, String api, String key, String code, String ym, int page, int rows, int n) {}

    /** 응답 하나. mode: plain, gzip, truncated_gzip, corrupt_gzip, short_body, stall(머리 뒤 본문 멈춤). */
    public record Reply(int status, byte[] body, String mode, long stallMillis) {
        public static Reply ok(byte[] body) {
            return new Reply(200, body, "gzip", 0);
        }

        public static Reply of(int status, byte[] body) {
            return new Reply(status, body, "gzip", 0);
        }
    }

    public interface Behavior {
        Reply reply(Req q);
    }

    private final HttpServer server;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    public final Map<String, AtomicInteger> byCode = new ConcurrentHashMap<>();
    public final Map<String, AtomicInteger> byPath = new ConcurrentHashMap<>();
    public final AtomicInteger total = new AtomicInteger();
    public final List<String> rawQueries = java.util.Collections.synchronizedList(new ArrayList<>());
    private volatile Behavior behavior;

    public FakeMolit(Behavior behavior) throws IOException {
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
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/1613000";
    }

    public int calls(String code) {
        AtomicInteger a = byCode.get(code);
        return a == null ? 0 : a.get();
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getRawPath();
            String raw = ex.getRequestURI().getRawQuery();
            rawQueries.add(raw == null ? "" : raw);
            Map<String, String> q = new HashMap<>();
            if (raw != null) {
                for (String kv : raw.split("&")) {
                    int i = kv.indexOf('=');
                    q.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                            URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
                }
            }
            String code = q.getOrDefault("LAWD_CD", "");
            int n = byCode.computeIfAbsent(code, k -> new AtomicInteger()).incrementAndGet();
            byPath.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
            total.incrementAndGet();
            String api = null;
            for (Map.Entry<String, String> e : Molit.PATHS.entrySet()) {
                if (path.equals("/1613000/" + e.getValue())) {
                    api = e.getKey();
                }
            }
            Reply r;
            if (!KEY.equals(q.get("serviceKey"))) {
                r = Reply.ok(commonError("30", "SERVICE_KEY_IS_NOT_REGISTERED_ERROR"));
            } else if (api == null) {
                r = new Reply(404, "<html>not found</html>".getBytes(StandardCharsets.UTF_8), "plain", 0);
            } else {
                r = behavior.reply(new Req(path, api, q.get("serviceKey"), code, q.getOrDefault("DEAL_YMD", ""),
                        Integer.parseInt(q.getOrDefault("pageNo", "1")), Integer.parseInt(q.getOrDefault("numOfRows", "10")), n));
            }
            send(ex, r);
        } catch (RuntimeException e) {
            ex.sendResponseHeaders(500, -1);
        } finally {
            ex.close();
        }
    }

    private static void send(HttpExchange ex, Reply r) throws IOException {
        byte[] out = r.body();
        boolean gz = !r.mode().equals("plain");
        if (gz) {
            out = gzip(out);
        }
        switch (r.mode()) {
            case "truncated_gzip" -> out = java.util.Arrays.copyOf(out, out.length / 2);
            case "corrupt_gzip" -> {
                out = out.clone();
                for (int i = 10; i < Math.min(out.length - 8, 40); i++) {
                    out[i] ^= 0x5A;
                }
            }
            default -> { }
        }
        ex.getResponseHeaders().add("Content-Type", "application/xml");
        if (gz) {
            ex.getResponseHeaders().add("Content-Encoding", "gzip");
        }
        long declared = out.length + (r.mode().equals("short_body") ? 500 : 0);
        ex.sendResponseHeaders(r.status(), declared == 0 ? -1 : declared);
        OutputStream os = ex.getResponseBody();
        if (r.mode().equals("stall")) {
            os.write(out, 0, out.length / 2);
            os.flush();
            try {
                Thread.sleep(r.stallMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            os.write(out, out.length / 2, out.length - out.length / 2);
        } else if (out.length > 0) {
            os.write(out);
        }
        os.flush();
    }

    static byte[] gzip(byte[] b) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bo)) {
            g.write(b);
        }
        return bo.toByteArray();
    }

    /** 수집기 mock의 ok_xml: total건 가운데 이 쪽의 것. */
    public static byte[] okXml(long total, int page, int rows, String code) {
        long start = (long) (page - 1) * rows;
        long n = Math.max(0, Math.min(rows, total - start));
        StringBuilder items = new StringBuilder();
        for (long i = 0; i < n; i++) {
            items.append("<item><aptNm>단지").append(start + i).append("</aptNm><dealAmount>50,000</dealAmount><sggCd>")
                    .append(code).append("</sggCd><umdNm>가동</umdNm></item>");
        }
        return ("<?xml version='1.0' encoding='UTF-8'?><response><header><resultCode>000</resultCode><resultMsg>OK</resultMsg>"
                + "</header><body><items>" + items + "</items><numOfRows>" + rows + "</numOfRows><pageNo>" + page
                + "</pageNo><totalCount>" + total + "</totalCount></body></response>").getBytes(StandardCharsets.UTF_8);
    }

    /** 이 쪽에 items개를 두고 totalCount는 total로 적는다(받는 도중 totalCount가 바뀌는 묶음용). */
    public static byte[] pageXml(long total, int items, String code) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < items; i++) {
            b.append("<item><aptNm>단지").append(i).append("</aptNm><sggCd>").append(code).append("</sggCd></item>");
        }
        return ("<?xml version='1.0' encoding='UTF-8'?><response><header><resultCode>000</resultCode><resultMsg>OK</resultMsg>"
                + "</header><body><items>" + b + "</items><numOfRows>1000</numOfRows><pageNo>1</pageNo><totalCount>" + total
                + "</totalCount></body></response>").getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] commonError(String reason, String msg) {
        return ("<OpenAPI_ServiceResponse><cmmMsgHeader><errMsg>SERVICE ERROR</errMsg><returnAuthMsg>" + msg
                + "</returnAuthMsg><returnReasonCode>" + reason + "</returnReasonCode></cmmMsgHeader></OpenAPI_ServiceResponse>")
                .getBytes(StandardCharsets.UTF_8);
    }

    /** 원문 zip의 쪽들을 (api, 코드, 달) → 쪽 번호 차례의 XML로 읽는다(가짜 서버가 그대로 내준다). */
    public static Map<String, TreeMap<Integer, byte[]>> pagesOf(Path zip) throws IOException {
        Pattern page = Pattern.compile(".*/raw/([a-z_]+)/(\\d{5})/(\\d{6})_p(\\d+)\\.xml\\.gz");
        Map<String, TreeMap<Integer, byte[]>> out = new HashMap<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                Matcher m = page.matcher(e.getName());
                if (!m.matches()) {
                    continue;
                }
                byte[] xml;
                try (InputStream in = new GZIPInputStream(zf.getInputStream(e))) {
                    xml = in.readAllBytes();
                }
                out.computeIfAbsent(m.group(1) + "|" + m.group(2) + "|" + m.group(3), k -> new TreeMap<>())
                        .put(Integer.parseInt(m.group(4)), xml);
            }
        }
        return out;
    }

    /** 원문 zip을 내주는 behavior: 있는 묶음은 그 쪽을, 없는 묶음은 0건을 준다. */
    public static Behavior serving(Map<String, TreeMap<Integer, byte[]>> pages) {
        return q -> {
            TreeMap<Integer, byte[]> ps = pages.get(q.api() + "|" + q.code() + "|" + q.ym());
            if (ps == null) {
                return Reply.ok(okXml(0, q.page(), q.rows(), q.code()));
            }
            byte[] b = ps.get(q.page());
            return b == null ? Reply.ok(okXml(0, q.page(), q.rows(), q.code())) : Reply.ok(b);
        };
    }

    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }
}
