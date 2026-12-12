package com.zipinfo.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.juso.JusoClient;
import com.zipinfo.data.version.Root;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 일꾼의 도로명주소 부르기도 calls/<한국 날짜>.log에 juso로 적는다(명령 칸 serve). make·probe와 같은 파일이다(상대 검토, 7-1 중간 판).
 * 기록을 쓰지 못해도 부르기는 한다(도구 안에서 예외가 나 실행이 EXCEPTION으로 끝나지 않게).
 */
class JusoCallsTest {
    static final String ZERO = "{\"results\":{\"common\":{\"errorCode\":\"0\",\"errorMessage\":\"ok\",\"totalCount\":\"0\"},\"juso\":[]}}";

    @Test
    void attemptsAreLoggedAsServe(@TempDir Path tmp) throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        srv.createContext("/", ex -> {
            byte[] b = ZERO.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        srv.start();
        try {
            String url = "http://127.0.0.1:" + srv.getAddress().getPort() + "/";
            Clock clock = Clock.fixed(Instant.parse("2026-12-12T03:00:00Z"), ZoneOffset.UTC);
            List<String> log = new ArrayList<>();
            Root root = new Root(tmp.resolve("root"));
            JusoClient c = Serve.jusoClients(root, clock, "test-key", log::add, url, new Http(Duration.ofSeconds(1), Duration.ofSeconds(1)), ms -> { })
                    .get();
            assertEquals(0, c.call("가나시 마바로 1", 1, JusoClient.ROAD).rows().size());
            List<String> lines = Files.readAllLines(root.calls().resolve("2026-12-12.log"), StandardCharsets.UTF_8);
            assertEquals(1, lines.size());
            assertTrue(lines.get(0).endsWith(",juso,serve"));

            Path broken = tmp.resolve("broken");
            Files.createDirectories(broken);
            Files.writeString(broken.resolve("calls"), "파일이라 폴더를 만들 수 없다");
            List<String> log2 = new ArrayList<>();
            JusoClient c2 = Serve.jusoClients(new Root(broken), clock, "test-key", log2::add, url,
                    new Http(Duration.ofSeconds(1), Duration.ofSeconds(1)), ms -> { }).get();
            assertEquals(0, c2.call("가나시 마바로 1", 1, JusoClient.ROAD).rows().size(), "기록을 쓰지 못해도 부른다");
            assertTrue(log2.stream().anyMatch(s -> s.contains("부르기")));
            assertTrue(log.stream().noneMatch(s -> s.contains("test-key")) && log2.stream().noneMatch(s -> s.contains("test-key")));
        } finally {
            srv.stop(0);
        }
    }
}
