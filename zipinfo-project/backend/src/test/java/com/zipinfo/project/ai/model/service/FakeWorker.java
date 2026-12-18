package com.zipinfo.project.ai.model.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** 시험용 가짜 일꾼(JDK HttpServer, 127.0.0.1). 요청마다 받은 것을 적고, 정한 답을 준다. */
final class FakeWorker implements AutoCloseable {
    /** 받은 요청. */
    record Seen(String method, String path, String token, String body) {
    }

    /** 줄 답. cut이면 답 머리를 보내지 않고 끊는다. delayMs만큼 기다린 뒤 답한다. */
    record Reply(int status, String body, long delayMs, boolean cut) {
        static Reply json(int status, String body) {
            return new Reply(status, body, 0, false);
        }
    }

    final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    volatile Function<Seen, Reply> reply = s -> Reply.json(202, "{\"job\":\"" + FakeWorker.JOB + "\",\"status\":\"queued\",\"new\":true}");
    private final HttpServer server;
    private final ExecutorService pool = Executors.newFixedThreadPool(32);

    static final String JOB = "0f8fad5b-d9cb-469f-a165-70867728950e";

    FakeWorker() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50);
        server.setExecutor(pool);
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    int posts() {
        synchronized (seen) {
            return (int) seen.stream().filter(s -> s.method().equals("POST")).count();
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Seen s = new Seen(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestHeaders().getFirst(WorkerClient.TOKEN_HEADER), body);
        seen.add(s);
        Reply r = reply.apply(s);
        try {
            if (r.delayMs() > 0) {
                Thread.sleep(r.delayMs());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (r.cut()) {
            ex.close();
            return;
        }
        byte[] out = r.body() == null ? new byte[0] : r.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(r.status(), out.length == 0 ? -1 : out.length);
        if (out.length > 0) {
            try (OutputStream o = ex.getResponseBody()) {
                o.write(out);
            }
        }
        ex.close();
    }

    /** 아무도 듣지 않는 127.0.0.1 포트. */
    static int closedPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }
}
