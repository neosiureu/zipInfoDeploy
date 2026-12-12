package com.zipinfo.service.engine;

import com.zipinfo.ai.data.Listing;
import com.zipinfo.ai.data.ListingMeta;
import com.zipinfo.ai.loop.QuestionLoop;
import com.zipinfo.ai.loop.RunRecord;
import com.zipinfo.ai.model.ModelClient;
import com.zipinfo.ai.model.ModelError;
import com.zipinfo.ai.model.ModelTurn;
import com.zipinfo.ai.reflex.Setup;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.ai.tools.RunState;
import com.zipinfo.ai.tools.Tools;
import com.zipinfo.data.juso.LiveAddressException;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import com.zipinfo.service.input.Questions;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 한 실행(7-1 설계 g판 4.5). 하네스 {@code Runner.runOne}과 같은 길로 고리를 돌린다:
 * {@code new QuestionLoop(감싼 모델, new Tools(판 자료), 판 자료, setup.config()).start(setup.system(), setup.specs(), 질문, new RunState(매물, 메타))}.
 * <ul>
 * <li><b>3분:</b> 모델 부르기만 {@link TimedClient}가 남은 시간 안에서 한다. 도구는 루프 스레드에서 끝까지 돈다.</li>
 * <li><b>재시도:</b> RETRY 갈래 오류면 {@code QuestionLoop.resume()}으로 같은 요청을 다시 보낸다(하네스와 같은 다시 보내기, 턴으로 세지 않는다).
 *     요청마다 센다: 첫 시도를 넣어 네 번까지이고 기다림은 2·4·8초다(retry-after가 있으면 그 값과 큰 쪽). 다시 보내기로 산 뒤 다음 요청이
 *     실패하면 0부터 다시 센다(하네스 RunClient.again과 같다). 요청은 고리의 턴 수로 가른다(성공한 응답마다 는다). 기다림이 남은 시간 안에
 *     들지 않으면 다시 보내지 않고 {@code RETRY_LATER}(MODEL)다.</li>
 * <li><b>멈춤:</b> RESUME_LATER·STOP_AND_LOOK 갈래는 {@code PAUSED}다. 상태 코드·type·code를 결과에 담는다(알림 줄용, 메시지는 담지 않는다).</li>
 * <li><b>주소 API:</b> 실행 중 주소 부르기 실패(LiveAddressException)는 {@code RETRY_LATER}(ADDRESS_CALL)이고, 키 갈래면 표시한다.</li>
 * <li><b>돈:</b> 응답마다 {@link Prices#withCache}로 센다. 끊긴 부름은 사용량이 없어 하나마다 $0.012를 더한다.</li>
 * <li><b>끝:</b> SUBMITTED면 답 글을 낸다. 다른 끝 꼴은 {@code NO_ANSWER}다. 뜻밖의 예외도 {@code NO_ANSWER}(EXCEPTION)이고 결과에
 *     예외 클래스 이름을 담는다. EXCEPTION·STOP_REASONING_EXTRACTION·STOP_OTHER_STOP_REASON은 기다려도 풀리지 않을 수 있어 7-1c가 처음 났을 때
 *     알림 줄을 쓴다(끝 꼴 이름과 예외 클래스 이름만).</li>
 * </ul>
 * 일꾼 값(요청 시간 초과 120초, 한 실행 3분, 기다림)은 모델이 보는 것이 아니다.
 */
public final class OneRun {
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);
    public static final Duration RUN_LIMIT = Duration.ofMinutes(3);
    public static final List<Integer> RETRY_WAITS = List.of(2, 4, 8);
    /**
     * 끊긴 부름 하나의 돈. 끊긴 부름은 사용량을 받지 못해 이 값으로 센다. 5-4(일꾼이 도는 구성)의 요청 하나는 가장 큰 프롬프트(17,732토큰)를
     * 모두 캐시 쓰기로 쳐도 $0.0022, 출력 상한 16,000토큰이 $0.008이라 합해 약 $0.010이다. 일마다 묶는 돈은 7-1c가 따로 정한다
     * (5-4 한 실행의 캐시 없음 최댓값 $0.0146).
     */
    public static final BigDecimal CUT_CALL_USD = new BigDecimal("0.012");

    /** 기다리기(시험은 가짜). */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** 한 실행의 결과. kind가 null이면 SUBMITTED이고 answer가 있다. errorClass는 끝 꼴이 EXCEPTION일 때 예외 클래스 이름이다. */
    public record Result(Kind kind, Refusal.Cause cause, boolean jusoKey, String outcome, String answer, int turns, BigDecimal costUsd,
            int cutCalls, PauseInfo pause, String errorClass) {
        public boolean done() {
            return kind == null;
        }

        /** 글 없이(답 글은 넣지 않는다). */
        @Override
        public String toString() {
            return "Result[갈래=" + (kind == null ? "DONE" : kind) + (cause == null ? "" : "/" + cause) + ", 끝=" + outcome + ", 턴=" + turns
                    + ", 돈=" + costUsd.toPlainString() + "]";
        }
    }

    /** 멈춤 갈래의 오류 표지(알림 줄에 적는다). */
    public record PauseInfo(String category, int status, String type, String code) {}

    /** 실행 하나에 넘기는 것. */
    public record Job(String id, Listing listing, ListingMeta meta, Questions.Question question, String versionId, DataSet data) {
        /** 글 없이. */
        @Override
        public String toString() {
            return "Job[" + id + ", " + question + ", 판=" + versionId + "]";
        }
    }

    private final Engine engine;
    private final ModelClient model;
    private final ExecutorService modelPool;
    private final LongSupplier nanos;
    private final Sleeper sleeper;
    private final Duration limit;
    private final String build;

    /**
     * @param model     실제 모델(운영은 AnthropicModelClient: 키, 기본 URL, 설정의 모델 설정, 요청 시간 초과 120초, 설정의 캐시)
     * @param modelPool 모델 스레드 묶음(운영은 4개)
     * @param limit     한 실행의 시간(운영은 3분, 시험은 짧게)
     * @param build     일꾼 빌드 표지(기록 머리에 적는다)
     */
    public OneRun(Engine engine, ModelClient model, ExecutorService modelPool, LongSupplier nanos, Sleeper sleeper, Duration limit,
            String build) {
        this.engine = engine;
        this.model = model;
        this.modelPool = modelPool;
        this.nanos = nanos;
        this.sleeper = sleeper;
        this.limit = limit;
        this.build = build;
    }

    /** 기록 머리(4.8): 빌드, 지문, 판, 창, 질문(유형·달 수·틀 번호·글), 모델 설정, 일꾼 값. */
    Map<String, Object> header(Job job) {
        Settings s = engine.settings();
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("type", "service_run");
        h.put("job", job.id());
        h.put("build", build);
        h.put("variant", engine.variant().id());
        Map<String, Object> locks = new LinkedHashMap<>();
        locks.put("settings", Locks.SETTINGS);
        locks.put("variants", Locks.VARIANTS);
        locks.put("cards", Locks.CARDS);
        locks.put("templates", com.zipinfo.service.input.Questions.SHA256);
        h.put("locks", locks);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", job.versionId());
        v.put("window", job.data().window().first() + "~" + job.data().window().last());
        v.put("prov_months", job.data().window().provMonths());
        h.put("version", v);
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("type", job.question().type());
        q.put("months", job.question().months());
        q.put("template", job.question().index());
        q.put("text", job.question().text());
        h.put("question", q);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("model", s.model().model());
        m.put("max_tokens", s.model().maxTokens());
        m.put("thinking", s.model().thinking().name());
        m.put("effort", s.model().effort());
        h.put("model_settings", m);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("system", s.cache().system());
        c.put("conversation", s.cache().conversation());
        c.put("ttl", s.cache().ttl());
        h.put("cache", c);
        h.put("max_turns", s.maxTurns());
        h.put("prices_date", s.prices().date());
        h.put("run_limit_seconds", limit.toSeconds());
        h.put("retry_waits", RETRY_WAITS);
        return h;
    }

    public Result run(Job job, RunLog log) {
        return run(job, log, e -> { });
    }

    /**
     * {@link #run(Job, RunLog)}와 같고, 고리 사건마다 기록에 쓴 뒤 watch에도 넘긴다. 5-4 기록 되살리기 대조(P1)가 하네스 Replayer로
     * 사건을 대 보려고 쓴다. 운영은 두 인수 run을 쓴다. watch가 던진 예외는 고리 밖으로 나가 뜻밖의 예외(EXCEPTION)로 끝난다.
     */
    public Result run(Job job, RunLog log, Consumer<Map<String, Object>> watch) {
        Settings s = engine.settings();
        log.write(header(job));
        BigDecimal[] spent = {BigDecimal.ZERO};
        TimedClient client = new TimedClient(model, modelPool, nanos, nanos.getAsLong() + limit.toNanos(), (ModelTurn t) -> {
            synchronized (spent) {
                spent[0] = spent[0].add(s.prices().withCache(s.model().model(), Prices.use(t.inputTokens(), t.cacheReadTokens(),
                        t.cacheWriteTokens(), t.outputTokens(), t.raw(), s.cache().ttl())));
            }
        });
        Setup setup = engine.setup(job.data());
        QuestionLoop loop = new QuestionLoop(client, new Tools(job.data()), job.data(), setup.config());
        loop.record().onEvent(e -> {
            log.write(e);
            watch.accept(e);
        });
        Result r;
        try {
            r = drive(job, setup, loop, client, log);
        } catch (TimedClient.RunTimeout e) {
            r = fail(Kind.RETRY_LATER, Refusal.Cause.TIME, false, "TIME", loop, null, null);
        } catch (LiveAddressException e) {
            r = fail(Kind.RETRY_LATER, Refusal.Cause.ADDRESS_CALL, e.key(), "ADDRESS_CALL", loop, null, null);
        } catch (RuntimeException e) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "exception");
            m.put("class", e.getClass().getName());
            m.put("message", e.getMessage());
            safeWrite(log, m);
            r = fail(Kind.NO_ANSWER, null, false, "EXCEPTION", loop, null, e.getClass().getName());
        }
        BigDecimal cost;
        synchronized (spent) {
            cost = spent[0].add(CUT_CALL_USD.multiply(BigDecimal.valueOf(client.cut())));
        }
        r = new Result(r.kind(), r.cause(), r.jusoKey(), r.outcome(), r.answer(), r.turns(), cost, client.cut(), r.pause(), r.errorClass());
        Map<String, Object> end = new LinkedHashMap<>();
        end.put("type", "end");
        end.put("outcome", r.outcome());
        end.put("kind", r.kind() == null ? null : r.kind().name());
        end.put("cause", r.cause() == null ? null : r.cause().name());
        end.put("juso_key", r.jusoKey());
        end.put("turns", r.turns());
        end.put("cost_usd", cost);
        end.put("cut_calls", r.cutCalls());
        end.put("error_class", r.errorClass());
        end.put("answer", r.answer());
        safeWrite(log, end);
        return r;
    }

    private Result drive(Job job, Setup setup, QuestionLoop loop, TimedClient client, RunLog log) {
        RunState state = new RunState(job.listing(), job.meta());
        int failures = 0;
        int failTurn = -1;
        boolean started = false;
        while (true) {
            RunRecord rec;
            try {
                if (!started) {
                    started = true;
                    rec = loop.start(setup.system(), setup.specs(), job.question().text(), state);
                } else {
                    rec = loop.resume();
                }
            } catch (ModelError e) {
                int turn = loop.record().turns();
                if (turn != failTurn) {
                    failTurn = turn;
                    failures = 0;
                }
                failures++;
                long waitMillis = e.category() == ModelError.Category.RETRY && failures <= RETRY_WAITS.size() ? waitMillis(e, failures) : -1;
                boolean fits = waitMillis >= 0 && TimeUnit.MILLISECONDS.toNanos(waitMillis) < client.left();
                attempt(log, e, turn + 1, failures, fits ? waitMillis : -1);
                if (e.category() != ModelError.Category.RETRY) {
                    return fail(Kind.PAUSED, null, false, e.category().name(), loop,
                            new PauseInfo(e.category().name(), e.status(), e.type(), e.code()), null);
                }
                if (!fits) {
                    return fail(Kind.RETRY_LATER, Refusal.Cause.MODEL, false, "RETRY_EXHAUSTED", loop, null, null);
                }
                try {
                    sleeper.sleep(waitMillis);
                } catch (InterruptedException x) {
                    Thread.currentThread().interrupt();
                    throw new TimedClient.RunTimeout();
                }
                continue;
            }
            if (rec.outcome() == RunRecord.Outcome.SUBMITTED) {
                return new Result(null, null, false, rec.outcome().name(), rec.answer(), rec.turns(), BigDecimal.ZERO, 0, null, null);
            }
            return new Result(Kind.NO_ANSWER, null, false, rec.outcome().name(), null, rec.turns(), BigDecimal.ZERO, 0, null, null);
        }
    }

    /** 그 요청의 n번째 실패 뒤 기다림(밀리초): 2·4·8초와 retry-after 가운데 큰 쪽. */
    static long waitMillis(ModelError e, int n) {
        long s = RETRY_WAITS.get(n - 1);
        if (e.retryAfterSeconds() != null) {
            s = Math.max(s, e.retryAfterSeconds());
        }
        return s * 1000;
    }

    private static Result fail(Kind kind, Refusal.Cause cause, boolean key, String outcome, QuestionLoop loop, PauseInfo pause,
            String errorClass) {
        return new Result(kind, cause, key, outcome, null, loop.record().turns(), BigDecimal.ZERO, 0, pause, errorClass);
    }

    /** 하네스 RunClient의 attempt 사건과 같은 칸이다(turn은 그 요청이 받을 턴 번호). */
    private static void attempt(RunLog log, ModelError e, int turn, int n, long wait) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "attempt");
        m.put("turn", turn);
        m.put("attempt", n);
        m.put("category", e.category().name());
        m.put("status", e.status());
        m.put("error_type", e.type());
        m.put("code", e.code());
        m.put("message", e.getMessage());
        m.put("retry_after", e.retryAfterSeconds());
        m.put("wait_seconds", wait < 0 ? null : wait / 1000.0);
        log.write(m);
    }

    /** 끝 사건은 기록을 쓰지 못해도 결과를 막지 않는다(디스크 문제는 일 줄이 따로 알린다). */
    private static void safeWrite(RunLog log, Map<String, Object> m) {
        try {
            log.write(m);
        } catch (RuntimeException ignored) {
            // 기록을 쓰지 못한 것은 결과를 바꾸지 않는다
        }
    }
}
