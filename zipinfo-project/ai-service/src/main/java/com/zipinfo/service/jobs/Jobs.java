package com.zipinfo.service.jobs;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.data.Alerts;
import com.zipinfo.data.version.VersionStore;
import com.zipinfo.service.BadRequest;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Prints;
import com.zipinfo.service.Refusal;
import com.zipinfo.service.engine.OneRun;
import com.zipinfo.service.engine.RunLog;
import com.zipinfo.service.engine.Versions;
import com.zipinfo.service.input.Intake;
import com.zipinfo.service.input.Questions;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 일 줄, 하루 돈, 다시 쓰기(7-1 설계 g판 4.6·4.9).
 * <ul>
 * <li><b>받기:</b> 멈춤이면 PAUSED, 판이 없으면 NO_VERSION. 매물 칸·주소·범위({@link Intake})에서 막히면 그 갈래. 유형·달 수가 틀리면 400.
 *     다시 쓰기 열쇠에 담긴 답이 있으면 그 답(200 done, 돈 0). 같은 열쇠의 일이 줄에 있거나 돌고 있으면 그 일 ID(202, new false).
 *     하루 돈이 모자라면 LIMIT, 줄이 차면 503 busy. 아니면 새 일(202, new true).</li>
 * <li><b>매물 받기:</b> 쌓이지 않은 주소면 도로명주소 API를 부른다. 4초까지만 기다린다({@link #INTAKE_WAIT}). 넘으면 RETRY_LATER(ADDRESS_CALL)로
 *     답하고, 주소 찾기는 뒤에서 끝까지 돌아 쌓인다(다음 요청은 바로 풀린다). 뒤에서 도는 받기는 열여섯까지이고, 다 돌고 있으면 바로
 *     RETRY_LATER(ADDRESS_CALL)다.</li>
 * <li><b>4.5초 지킴({@link #ACCEPT_LIMIT}):</b> 받기를 시작한 때부터 잰다. 판을 다시 여느라(판이 없을 때 10분마다 그 자리에서 연다) 늦었거나
 *     자물쇠를 기다리느라 늦었으면, 새 일을 만들기 바로 앞에서 RETRY_LATER(TIME)로 답하고 일을 만들지 않는다. 매물 받기의 기다림도 남은 시간 안이다.
 *     백엔드의 시간 초과(5초)보다 먼저 답해서, 백엔드가 포기한 요청으로 일이 만들어져 회원 횟수에 들지 않은 채 돈을 쓰는 일이 없다.
 *     다시 쓰기와 겹친 요청은 돈이 들지 않으므로 늦어도 그대로 답한다. HTTP 스레드 줄에서 기다린 시간은 일꾼이 잴 수 없다(백엔드가 맡는다).</li>
 * <li><b>돌리기:</b> 일꾼 둘. 꺼낼 때 멈춤·하루 돈을 다시 본다. 끝나면 돈을 적고, SUBMITTED만 다시 쓰기에 담는다.</li>
 * <li><b>열쇠:</b> SHA-256(엔진에 넘긴 아홉 칸·근거 JSON, 유형, 달 수, 틀 번호, 판 ID). 판이 바뀌면 열쇠가 저절로 바뀐다. 1,000개까지 둔다.</li>
 * <li><b>일 ID:</b> 무작위 UUID. 끝난 일은 한 시간 둔다.</li>
 * <li><b>멈춤:</b> 실행이 PAUSED로 끝나면 줄에 있던 일도 PAUSED로 끝내고 새 일을 받지 않는다. 다시 켜야 풀린다.</li>
 * <li><b>알림 줄(처음 났을 때 한 번):</b> PAUSED, JUSO_KEY, NO_ANSWER(끝 꼴이 EXCEPTION·STOP_REASONING_EXTRACTION·STOP_OTHER_STOP_REASON,
 *     끝 꼴과 예외 클래스 이름만), RECORD·SPEND(기록·돈 파일을 쓰지 못함). 글에 매물 글·키는 넣지 않는다.</li>
 * <li><b>끄기:</b> 새 일을 받지 않고(503 busy), 돌고 있는 일을 200초까지 기다린다. 일 스레드는 끊지 않는다. 그동안 GET·health는 산다
 *     (HTTP는 serve가 이 뒤에 닫는다).</li>
 * </ul>
 */
public final class Jobs implements AutoCloseable {
    public static final int WORKERS = 2;
    public static final int QUEUE = 20;
    public static final int CACHE = 1000;
    public static final Duration KEEP = Duration.ofHours(1);
    public static final Duration STOP_WAIT = Duration.ofSeconds(200);
    public static final Duration INTAKE_WAIT = Duration.ofSeconds(4);
    public static final Duration ACCEPT_LIMIT = Duration.ofMillis(4500);
    /**
     * 뒤에서 도는 받기 수. 도로명주소 API가 매달리면 받기 하나가 최악 약 97초 돈다(시도 셋 × 30초 + 2·5초). HTTP 스레드는 4초 안에 풀리므로
     * 넉넉히 둔다(상대 검토). 다 차 있으면 새 받기는 기다리지 않고 RETRY_LATER(ADDRESS_CALL)다.
     */
    static final int INTAKE_THREADS = 16;
    static final Set<String> ALERT_OUTCOMES = Set.of("EXCEPTION", "STOP_REASONING_EXTRACTION", "STOP_OTHER_STOP_REASON");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern ID_DAY = Pattern.compile("v([0-9]{4})([0-9]{2})([0-9]{2})-[0-9]{6}");

    /** 한 실행(운영은 OneRun::run). */
    public interface Runner {
        OneRun.Result run(OneRun.Job job, RunLog log);
    }

    /** HTTP가 꼴을 본 요청. listing은 아홉 칸(값은 글 또는 null). months는 T3만. */
    public record Request(Map<String, String> listing, String type, Integer months) {
        @Override
        public String toString() {
            return "Request[유형=" + type + ", 달 수=" + months + "]";
        }
    }

    /** HTTP 상태와 JSON 몸. */
    public record Reply(int status, Map<String, Object> body) {}

    enum State { QUEUED, RUNNING, DONE, FAILED, REFUSED }

    record VersionView(String id, String windowEnd, String madeOn) {}

    record Cached(String answer, int turns, VersionView version) {}

    static final class Job {
        final String id;
        final String key;
        final OneRun.Job work;
        final VersionView version;
        State state = State.QUEUED;
        Kind kind;
        Refusal.Cause cause;
        String answer;
        int turns;
        BigDecimal cost = BigDecimal.ZERO;
        Instant finished;

        Job(String id, String key, OneRun.Job work, VersionView version) {
            this.id = id;
            this.key = key;
            this.work = work;
            this.version = version;
        }

        @Override
        public String toString() {
            return "Job[" + id + ", " + state + "]";
        }
    }

    private final Intake intake;
    private final Questions questions;
    private final Versions versions;
    private final Spend spend;
    private final Runner runner;
    private final Path root;
    private final Clock clock;
    private final Consumer<String> log;
    private final String build;
    private final LinkedBlockingQueue<Job> queue = new LinkedBlockingQueue<>();
    private final Map<String, Job> byId = new HashMap<>();
    private final Map<String, Job> active = new HashMap<>();
    private final LinkedHashMap<String, Cached> cache = new LinkedHashMap<>();
    private final Set<String> alerted = new HashSet<>();
    private final List<Thread> workers = new ArrayList<>();
    private final ThreadPoolExecutor intakePool = new ThreadPoolExecutor(INTAKE_THREADS, INTAKE_THREADS, 0, TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(), r -> {
                Thread t = new Thread(r, "intake");
                t.setDaemon(true);
                return t;
            });
    private Duration intakeWait = INTAKE_WAIT;
    private Duration acceptLimit = ACCEPT_LIMIT;
    private int running;
    private OneRun.PauseInfo paused;
    private boolean stopping;

    public Jobs(Intake intake, Questions questions, Versions versions, Spend spend, Runner runner, Path root, Clock clock,
            Consumer<String> log, String build) {
        this.intake = intake;
        this.questions = questions;
        this.versions = versions;
        this.spend = spend;
        this.runner = runner;
        this.root = root;
        this.clock = clock;
        this.log = log;
        this.build = build;
        for (int i = 0; i < WORKERS; i++) {
            Thread t = new Thread(this::work, "job-" + (i + 1));
            t.setDaemon(true);
            workers.add(t);
            t.start();
        }
    }

    // ---- 받기 ----

    public Reply submit(Request req) {
        long start = System.nanoTime();
        long deadline = start + acceptLimit.toNanos();
        synchronized (this) {
            if (stopping) {
                return busy();
            }
            if (paused != null) {
                return refused(Kind.PAUSED, null);
            }
        }
        Optional<VersionStore.Pinned> pin = versions.pin();
        if (pin.isEmpty()) {
            return refused(Kind.NO_VERSION, null);
        }
        VersionStore.Pinned v = pin.get();
        long wait = Math.min(intakeWait.toNanos(), deadline - System.nanoTime());
        if (wait <= 0) {
            return late(start);
        }
        Future<Intake.Prepared> f;
        try {
            f = intakePool.submit(() -> intake.prepare(req.listing(), area -> !v.data().validity().candidates(area).isEmpty()));
        } catch (RejectedExecutionException e) {
            return refused(Kind.RETRY_LATER, Refusal.Cause.ADDRESS_CALL);
        }
        Intake.Prepared prepared;
        try {
            prepared = f.get(wait, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            log.accept("매물 받기가 " + TimeUnit.NANOSECONDS.toMillis(wait) + "ms를 넘었다: 주소 찾기는 뒤에서 마저 돈다");
            return refused(Kind.RETRY_LATER, Refusal.Cause.ADDRESS_CALL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return busy();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Refusal r) {
                if (r.jusoKey()) {
                    alertOnce("JUSO_KEY", "JUSO_KEY", "도로명주소 키 갈래 실패: 쌓이지 않은 새 주소는 잠시 뒤 다시로 돌려보낸다");
                }
                return refused(r.kind(), r.cause());
            }
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e.getCause());
        }
        Questions.Question q;
        try {
            q = questions.pick(prepared.complexId(), prepared.deal(), req.type(), req.months(), prepared.name());
        } catch (BadRequest b) {
            return bad(b.getMessage());
        }
        String key = key(prepared, q, v.id());
        VersionView view = view(v);
        synchronized (this) {
            purge();
            if (stopping) {
                return busy();
            }
            Cached c = cache.get(key);
            if (c != null) {
                Job j = new Job(UUID.randomUUID().toString(), key, null, c.version());
                j.answer = c.answer();
                j.turns = c.turns();
                finish(j, State.DONE, null, null);
                byId.put(j.id, j);
                return new Reply(200, view(j));
            }
            Job same = active.get(key);
            if (same != null) {
                return accepted(same, false);
            }
            try {
                if (!spend.room(active.size())) {
                    return refused(Kind.LIMIT, null);
                }
            } catch (IOException e) {
                log.accept("하루 돈 파일을 읽지 못했다: " + e.getMessage());
                return refused(Kind.LIMIT, null);
            }
            if (active.size() - running >= QUEUE) {
                return busy();
            }
            if (System.nanoTime() - deadline > 0) {
                return late(start);
            }
            String id = UUID.randomUUID().toString();
            Job j = new Job(id, key, new OneRun.Job(id, prepared.listing(id), prepared.meta(id), q, v.id(), v.data()), view);
            byId.put(id, j);
            active.put(key, j);
            queue.add(j);
            return accepted(j, true);
        }
    }

    public synchronized Reply get(String id) {
        purge();
        Job j = byId.get(id);
        if (j == null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("status", "unknown");
            return new Reply(404, m);
        }
        return new Reply(200, view(j));
    }

    public Reply health() {
        Optional<VersionStore.Pinned> v = versions.pin();
        BigDecimal today;
        try {
            today = spend.today();
        } catch (IOException e) {
            today = null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        synchronized (this) {
            m.put("ready", v.isPresent() && paused == null && !stopping);
            m.put("paused", paused == null ? null : paused.category());
            m.put("version", v.map(p -> versionJson(view(p))).orElse(null));
            m.put("build", build);
            m.put("spentToday", today);
            m.put("running", running);
            m.put("queued", active.size() - running);
        }
        return new Reply(200, m);
    }

    // ---- 돌리기 ----

    private void work() {
        while (true) {
            Job j;
            try {
                j = queue.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.interrupted();
                continue;
            }
            synchronized (this) {
                if (j == null) {
                    if (stopping) {
                        return;
                    }
                    continue;
                }
                if (j.state != State.QUEUED) {
                    continue;
                }
                if (stopping) {
                    finish(j, State.REFUSED, Kind.RETRY_LATER, null);
                    continue;
                }
                if (paused != null) {
                    finish(j, State.REFUSED, Kind.PAUSED, null);
                    continue;
                }
                boolean room;
                try {
                    room = spend.room(running);
                } catch (IOException e) {
                    room = false;
                }
                if (!room) {
                    finish(j, State.REFUSED, Kind.LIMIT, null);
                    continue;
                }
                j.state = State.RUNNING;
                running++;
            }
            OneRun.Result r = runOne(j);
            boolean wasInterrupted = Thread.interrupted();
            try {
                spend.add(j.id, r.costUsd());
            } catch (IOException e) {
                log.accept("하루 돈 파일에 쓰지 못했다: " + e.getMessage());
                alertOnce("SPEND", "SPEND", "하루 돈 파일에 쓰지 못했다");
            }
            // 알림 줄을 먼저 쓴다: 일이 끝난 것으로 보일 때 알림 줄은 이미 있다.
            if (r.kind() == Kind.PAUSED && r.pause() != null) {
                OneRun.PauseInfo p = r.pause();
                alertOnce("PAUSED", "PAUSED", "모델 오류 " + p.category() + " " + p.status() + " " + p.type() + " " + p.code()
                        + ": 새 일을 받지 않는다. 까닭을 고친 뒤 일꾼을 다시 켠다");
            }
            if (r.jusoKey()) {
                alertOnce("JUSO_KEY", "JUSO_KEY", "도로명주소 키 갈래 실패: 쌓이지 않은 새 주소는 잠시 뒤 다시로 돌려보낸다");
            }
            if (ALERT_OUTCOMES.contains(r.outcome())) {
                String what = r.outcome() + (r.errorClass() == null ? "" : " " + r.errorClass());
                alertOnce("NO_ANSWER " + what, "NO_ANSWER", "답을 내지 못한 끝 꼴 " + what + ": 기다려도 풀리지 않을 수 있다");
            }
            List<Job> held = new ArrayList<>();
            synchronized (this) {
                running--;
                j.turns = r.turns();
                j.cost = r.costUsd();
                if (r.done()) {
                    j.answer = r.answer();
                    cache.put(j.key, new Cached(r.answer(), r.turns(), j.version));
                    while (cache.size() > CACHE) {
                        Iterator<String> it = cache.keySet().iterator();
                        it.next();
                        it.remove();
                    }
                    finish(j, State.DONE, null, null);
                } else {
                    finish(j, State.FAILED, r.kind(), r.cause());
                }
                if (r.kind() == Kind.PAUSED && this.paused == null) {
                    this.paused = r.pause();
                    for (Job q : active.values()) {
                        if (q.state == State.QUEUED) {
                            held.add(q);
                        }
                    }
                    for (Job q : held) {
                        finish(q, State.REFUSED, Kind.PAUSED, null);
                    }
                }
            }
            log.accept("일 끝: " + j.id + " " + r);
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private OneRun.Result runOne(Job j) {
        Path f = RunLog.file(root, ZonedDateTime.now(clock.withZone(Spend.KST)).toLocalDate(), j.id);
        RunLog rl;
        try {
            rl = RunLog.create(f, clock);
        } catch (IOException e) {
            log.accept("기록 파일을 열지 못했다: " + e.getMessage());
            alertOnce("RECORD", "RECORD", "실행 기록 파일을 열지 못했다");
            return new OneRun.Result(Kind.NO_ANSWER, null, false, "RECORD", null, 0, BigDecimal.ZERO, 0, null, null);
        }
        OneRun.Result r;
        try {
            r = runner.run(j.work, rl);
        } catch (RuntimeException e) {
            log.accept("실행이 예외로 끝났다: " + e.getClass().getName());
            r = new OneRun.Result(Kind.NO_ANSWER, null, false, "EXCEPTION", null, 0, BigDecimal.ZERO, 0, null, e.getClass().getName());
        }
        try {
            rl.close();
        } catch (IOException e) {
            log.accept("기록 파일을 닫지 못했다: " + e.getMessage());
        }
        return r;
    }

    // ---- 끄기 ----

    @Override
    public void close() {
        synchronized (this) {
            stopping = true;
        }
        intakePool.shutdown();
        long end = System.nanoTime() + STOP_WAIT.toNanos();
        for (Thread t : workers) {
            long left = end - System.nanoTime();
            if (left > 0) {
                try {
                    t.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    // ---- 도움 ----

    /** 시험: 매물 받기를 기다리는 시간. */
    void intakeWait(Duration d) {
        this.intakeWait = d;
    }

    /** 시험: 받기의 지킴 시간. */
    void acceptLimit(Duration d) {
        this.acceptLimit = d;
    }

    /** 받기가 지킴 시간을 넘었다: 일을 만들지 않고 RETRY_LATER(TIME). */
    private Reply late(long start) {
        log.accept("받기가 " + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + "ms 걸려 새 일을 만들지 않는다(지킴 "
                + acceptLimit.toMillis() + "ms)");
        return refused(Kind.RETRY_LATER, Refusal.Cause.TIME);
    }

    /** 다시 쓰기 열쇠: SHA-256(아홉 칸, 근거, 유형, 달 수, 틀 번호, 판 ID의 JSON). */
    static String key(Intake.Prepared p, Questions.Question q, String versionId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fields", p.fields());
        m.put("evidence", p.evidence());
        m.put("type", q.type());
        m.put("months", q.months());
        m.put("template", q.index());
        m.put("version", versionId);
        try {
            return Prints.sha256(JSON.writeValueAsBytes(m));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static VersionView view(VersionStore.Pinned v) {
        var m = ID_DAY.matcher(v.id());
        String made = m.matches() ? m.group(1) + "-" + m.group(2) + "-" + m.group(3) : null;
        return new VersionView(v.id(), v.data().window().last(), made);
    }

    private static Map<String, Object> versionJson(VersionView v) {
        if (v == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", v.id());
        m.put("windowEnd", v.windowEnd());
        m.put("madeOn", v.madeOn());
        return m;
    }

    private Map<String, Object> view(Job j) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("job", j.id);
        m.put("status", j.state.name().toLowerCase(Locale.ROOT));
        m.put("kind", j.kind == null ? null : j.kind.name());
        m.put("cause", j.cause == null ? null : j.cause.name());
        m.put("answer", j.state == State.DONE ? j.answer : null);
        m.put("version", versionJson(j.version));
        m.put("turns", j.turns);
        m.put("costUsd", j.cost);
        return m;
    }

    private void finish(Job j, State s, Kind kind, Refusal.Cause cause) {
        j.state = s;
        j.kind = kind;
        j.cause = cause;
        j.finished = clock.instant();
        if (active.get(j.key) == j) {
            active.remove(j.key);
        }
    }

    private void purge() {
        Instant old = clock.instant().minus(KEEP);
        byId.values().removeIf(j -> j.finished != null && j.finished.isBefore(old));
    }

    private static Reply accepted(Job j, boolean isNew) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("job", j.id);
        m.put("status", j.state.name().toLowerCase(Locale.ROOT));
        m.put("new", isNew);
        return new Reply(202, m);
    }

    private static Reply refused(Kind kind, Refusal.Cause cause) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "refused");
        m.put("kind", kind.name());
        m.put("cause", cause == null ? null : cause.name());
        return new Reply(200, m);
    }

    private static Reply busy() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "busy");
        return new Reply(503, m);
    }

    /** 400(요청 꼴). */
    public static Reply bad(String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "bad_request");
        m.put("reason", reason);
        return new Reply(400, m);
    }

    /** 이 프로세스에서 그 열쇠로 처음일 때만 알림 줄을 쓴다. 일 스레드의 끊김 표지는 잠시 지운다(Alerts는 FileChannel을 쓴다). */
    private void alertOnce(String once, String kind, String text) {
        synchronized (alerted) {
            if (!alerted.add(once)) {
                return;
            }
        }
        log.accept("알림 줄: " + kind + " " + text);
        boolean was = Thread.interrupted();
        try {
            Alerts.append(root, clock, "service", kind, text);
        } catch (IOException e) {
            log.accept("알림 줄을 쓰지 못했다: " + e.getMessage());
        } finally {
            if (was) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
