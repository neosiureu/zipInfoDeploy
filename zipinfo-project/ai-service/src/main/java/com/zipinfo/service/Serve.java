package com.zipinfo.service;

import com.sun.net.httpserver.HttpServer;
import com.zipinfo.ai.model.AnthropicModelClient;
import com.zipinfo.ai.model.ModelClient;
import com.zipinfo.data.Alerts;
import com.zipinfo.data.fetch.CallLog;
import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.juso.JusoClient;
import com.zipinfo.data.juso.JusoPager;
import com.zipinfo.data.juso.LiveAddress;
import com.zipinfo.data.juso.TailRepair;
import com.zipinfo.data.version.Root;
import com.zipinfo.service.engine.Engine;
import com.zipinfo.service.engine.OneRun;
import com.zipinfo.service.engine.RunLog;
import com.zipinfo.service.engine.Versions;
import com.zipinfo.service.input.Intake;
import com.zipinfo.service.jobs.Jobs;
import com.zipinfo.service.jobs.Spend;
import com.zipinfo.service.web.Api;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 일꾼 켜기(7-1 설계 g판 4.7의 serve 차례).
 * <ol>
 * <li>127.0.0.1 포트를 먼저 잡는다. 못 잡으면(다른 serve가 떠 있음) 파일을 건드리기 전에 끝난다(끝 코드 1). 그래서 serve 둘이 함께 떠서
 *     남이 덧붙이는 꼬리를 자를 길이 없다.</li>
 * <li>지킴: 얼린 것의 지문(Engine.load), 모델 키 변수, 일꾼 토큰 변수. 도로명주소 키 변수는 없어도 켜진다(경고).</li>
 * <li>쌓는 주소 파일({@code 자료 뿌리/juso/juso_road.csv})을 얼린 {@code juso_road_v1.csv}로 만들고 깨진 꼬리를 고친다(사본, 알림 줄).
 *     가운데가 깨졌으면 알림 줄을 남기고 끝난다.</li>
 * <li>판을 연다. 처음 판의 잠정 길이가 K05와 다르면 알림 줄을 남기고 끝난다. 판이 없으면 켜지고 일은 NO_VERSION이다(10분마다 다시 연다).</li>
 * <li>일 받기: 모델(AnthropicModelClient, 요청 120초, 설정의 모델 설정·캐시), 모델 스레드 넷, 일 줄, HTTP.</li>
 * </ol>
 * 끌 때(끄라는 신호): 일 줄부터 닫는다. 새 일은 받지 않고(POST는 503 busy), 돌고 있는 일을 200초까지 기다린다. 그동안 GET·health는 살아
 * 백엔드가 끝난 일의 답을 받아 간다. 일이 다 끝난 뒤 5초({@link #STOP_GRACE}) 더 열어 두고 HTTP를 닫는다(백엔드가 한 번 더 물을 틈, 상대 검토).
 * 로그에는 빌드 표지, 판 ID, 창만 남긴다(키·주소·지역 코드는 남기지 않는다).
 */
public final class Serve {
    public static final int DEFAULT_PORT = 8701;
    public static final String HISTORY_FILE = "frozen/codego/codego_history_v1.csv";
    public static final String ROAD_SEED = "frozen/juso_road_v1.csv";
    /** 일 줄을 닫은 뒤 HTTP를 더 열어 두는 시간. systemd TimeoutStopSec(안 240초)는 200초 + 이것보다 길어야 한다. */
    public static final Duration STOP_GRACE = Duration.ofSeconds(5);

    /** 시험에서 바꾸는 것. 운영은 {@link #production()}. */
    public record Deps(Clock clock, Function<String, ModelClient> model, Supplier<JusoClient> juso, Versions.Opener versions) {}

    /** 켜지지 않았다(끝 코드 1). 글은 화면에 이미 찍었다. */
    public static final class StartFailed extends Exception {
        StartFailed(String reason) {
            super(reason, null, false, false);
        }
    }

    /** 떠 있는 일꾼. */
    public static final class Running implements AutoCloseable {
        private final HttpServer server;
        private final Api api;
        private final Jobs jobs;
        private final Versions versions;
        private final ExecutorService modelPool;
        private final ScheduledExecutorService daily;
        private final CountDownLatch closed = new CountDownLatch(1);
        private final AtomicBoolean closing = new AtomicBoolean();

        Running(HttpServer server, Api api, Jobs jobs, Versions versions, ExecutorService modelPool, ScheduledExecutorService daily) {
            this.server = server;
            this.api = api;
            this.jobs = jobs;
            this.versions = versions;
            this.modelPool = modelPool;
            this.daily = daily;
        }

        public int port() {
            return server.getAddress().getPort();
        }

        public Jobs jobs() {
            return jobs;
        }

        public void await() throws InterruptedException {
            closed.await();
        }

        /** 끄기({@link #STOP_GRACE}만큼 더 열어 둔다). */
        @Override
        public void close() {
            close(STOP_GRACE);
        }

        /**
         * 끄기: 일 줄을 먼저 닫고(새 일 503, 도는 일을 200초까지 기다림, 그동안 GET·health는 산다), grace만큼 더 연 뒤 HTTP를 닫는다.
         * 두 번 불러도 한 번만 끈다.
         */
        public void close(Duration grace) {
            if (!closing.compareAndSet(false, true)) {
                return;
            }
            jobs.close();
            if (!grace.isZero() && !grace.isNegative()) {
                try {
                    Thread.sleep(grace.toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            api.stop();
            modelPool.shutdownNow();
            daily.shutdownNow();
            versions.close();
            closed.countDown();
        }
    }

    private Serve() {}

    /** 운영의 바꿀 것: 시스템 시계, 실제 모델, 실제 도로명주소, 실제 판 가게(null이면 Versions.of). */
    public static Deps production() {
        return new Deps(Clock.systemUTC(), null, null, null);
    }

    public static Running start(Path experiment, Path rootDir, int port, Map<String, String> env, PrintStream out, Deps deps)
            throws StartFailed {
        Consumer<String> log = out::println;
        HttpServer server;
        try {
            server = Api.bind(port);
        } catch (IOException e) {
            out.println("멈춤: 127.0.0.1:" + port + "를 잡지 못했다(다른 serve가 떠 있나). 파일은 건드리지 않았다");
            throw new StartFailed("포트");
        }
        try {
            return startAfterBind(experiment, rootDir, env, out, deps, server, log);
        } catch (StartFailed | RuntimeException e) {
            server.stop(0);
            throw e;
        }
    }

    private static Running startAfterBind(Path experiment, Path rootDir, Map<String, String> env, PrintStream out, Deps deps,
            HttpServer server, Consumer<String> log) throws StartFailed {
        Clock clock = deps.clock();
        Build build = Build.current();
        out.println(build.screen());
        Engine engine;
        try {
            engine = Engine.load(experiment);
        } catch (IOException | RuntimeException e) {
            out.println("멈춤: 얼린 것: " + e.getMessage());
            throw new StartFailed("얼린 것");
        }
        String modelKey = env.get(Checks.MODEL_KEY_ENV);
        String token = env.get(Api.TOKEN_ENV);
        if (modelKey == null || modelKey.isBlank()) {
            out.println("멈춤: 모델 키 변수(" + Checks.MODEL_KEY_ENV + ")가 없다");
            throw new StartFailed("모델 키");
        }
        if (token == null || token.isBlank()) {
            out.println("멈춤: 일꾼 토큰 변수(" + Api.TOKEN_ENV + ")가 없다");
            throw new StartFailed("토큰");
        }
        String jusoKey = env.get(JusoClient.KEY_ENV);
        if (jusoKey == null || jusoKey.isBlank()) {
            out.println("경고: 도로명주소 키 변수(" + JusoClient.KEY_ENV + ")가 없다. 쌓인 주소만 찾고 새 주소는 잠시 뒤 다시로 돌려보낸다");
        }
        Root root = new Root(rootDir);
        Supplier<JusoClient> juso = deps.juso() != null ? deps.juso() : jusoClients(root, clock, jusoKey, log);
        LiveAddress live;
        try {
            live = LiveAddress.openRepairing(root.road(), experiment.resolve(ROAD_SEED), juso, new JusoPager(clock, Thread::sleep, 200),
                    new TailRepair(rootDir.resolve("failed").resolve("juso"), rootDir, clock, "service", out));
        } catch (IOException e) {
            out.println("멈춤: 주소 쌓는 파일을 열지 못했다: " + e.getMessage());
            alert(rootDir, clock, "ADDRESS_FILE", "주소 쌓는 파일을 열지 못해 일꾼이 켜지지 않았다", log);
            throw new StartFailed("주소 파일");
        }
        Versions.Opener opener = deps.versions() != null ? deps.versions()
                : Versions.of(rootDir, experiment.resolve(HISTORY_FILE), live, log);
        Versions versions = new Versions(opener, engine.k05(), clock, rootDir, log);
        if (versions.startupProblem() != null) {
            out.println("멈춤: " + versions.startupProblem());
            alert(rootDir, clock, "K05", versions.startupProblem() + ": 일꾼이 켜지지 않았다", log);
            versions.close();
            throw new StartFailed("K05");
        }
        Spend spend;
        try {
            spend = new Spend(rootDir, clock, Spend.CAP);
            RunLog.prune(rootDir, ZonedDateTime.now(clock.withZone(Spend.KST)).toLocalDate(), RunLog.KEEP_DAYS);
        } catch (IOException e) {
            out.println("멈춤: 돈·기록 파일을 읽지 못했다: " + e.getMessage());
            versions.close();
            throw new StartFailed("돈·기록");
        }
        Function<String, ModelClient> models = deps.model() != null ? deps.model()
                : k -> new AnthropicModelClient(k, null, engine.settings().model(), OneRun.REQUEST_TIMEOUT, engine.settings().cache());
        ExecutorService modelPool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "model");
            t.setDaemon(true);
            return t;
        });
        OneRun one = new OneRun(engine, models.apply(modelKey), modelPool, System::nanoTime, Thread::sleep, OneRun.RUN_LIMIT, build.tag());
        Jobs jobs = new Jobs(new Intake(live), engine.questions(), versions, spend, one::run, rootDir, clock, log, build.tag());
        Api api = new Api(server, new Api.Backend() {
            @Override
            public Jobs.Reply submit(Jobs.Request r) {
                return jobs.submit(r);
            }

            @Override
            public Jobs.Reply get(String id) {
                return jobs.get(id);
            }

            @Override
            public Jobs.Reply health() {
                return jobs.health();
            }
        }, token, log);
        ScheduledExecutorService daily = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "daily");
            t.setDaemon(true);
            return t;
        });
        daily.scheduleAtFixedRate(() -> {
            try {
                RunLog.prune(rootDir, ZonedDateTime.now(clock.withZone(Spend.KST)).toLocalDate(), RunLog.KEEP_DAYS);
            } catch (IOException | RuntimeException e) {
                log.accept("기록 지우기를 하지 못했다: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.DAYS);
        api.start();
        versions.pin().ifPresentOrElse(
                p -> out.println("판 " + p.id() + ", 창 " + p.data().window().first() + "~" + p.data().window().last() + ", 잠정 "
                        + p.data().window().provMonths() + "달"),
                () -> out.println("판 없음: 일은 판 없음으로 돌려보내고 10분마다 다시 연다"));
        out.println("일 받기: 127.0.0.1:" + server.getAddress().getPort());
        return new Running(server, api, jobs, versions, modelPool, daily);
    }

    /** 운영의 도로명주소 부르는 쪽: Http(10초, 30초), 기본 URL, 키, 2·5초. 부르기마다 calls/<한국 날짜>.log에 juso·serve로 적는다(쓰기 실패는 삼킨다). */
    static Supplier<JusoClient> jusoClients(Root root, Clock clock, String key, Consumer<String> log) {
        return jusoClients(root, clock, key, log, JusoClient.DEFAULT_URL, new Http(Duration.ofSeconds(10), Duration.ofSeconds(30)),
                Thread::sleep);
    }

    /** 시험이 주소·통신·기다림을 바꾸는 길. 부르기 기록을 열지 못하면 적지 않고 부르기는 한다. */
    static Supplier<JusoClient> jusoClients(Root root, Clock clock, String key, Consumer<String> log, String url,
            com.zipinfo.data.fetch.Transport http, com.zipinfo.data.fetch.Molit.Sleeper sleeper) {
        CallLog calls;
        try {
            calls = new CallLog(root.calls(), clock, "serve");
        } catch (IOException e) {
            log.accept("경고: 부르기 기록(calls)을 열지 못했다. 도로명주소 부르기를 적지 않는다");
            calls = null;
        }
        CallLog c = calls;
        return () -> new JusoClient(http, url, key, List.of(2, 5), sleeper, () -> {
                    if (c == null) {
                        return;
                    }
                    try {
                        c.attempt("juso", null);
                    } catch (IOException | RuntimeException e) {
                        log.accept("도로명주소 부르기를 기록하지 못했다");
                    }
                });
    }

    private static void alert(Path rootDir, Clock clock, String kind, String text, Consumer<String> log) {
        try {
            Alerts.append(rootDir, clock, "service", kind, text);
        } catch (IOException e) {
            log.accept("알림 줄을 쓰지 못했다: " + e.getMessage());
        }
    }

    /** {@code serve --experiment … --root … [--port 8701]}: 끌 때까지 돈다. 켜지지 않으면 1. */
    static int main(Map<String, String> o, Map<String, String> env, PrintStream out) {
        int port = DEFAULT_PORT;
        if (o.containsKey("port")) {
            try {
                port = Integer.parseInt(o.get("port"));
            } catch (NumberFormatException e) {
                return 2;
            }
        }
        Running r;
        try {
            r = start(Path.of(o.get("experiment")), Path.of(o.get("root")), port, env, out, production());
        } catch (StartFailed e) {
            return 1;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(r::close, "stop"));
        try {
            r.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return 0;
    }
}
