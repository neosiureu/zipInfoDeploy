package com.zipinfo.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.zipinfo.ai.loop.QuestionLoop;
import com.zipinfo.ai.loop.RunRecord;
import com.zipinfo.ai.model.ModelClient;
import com.zipinfo.ai.model.ModelError;
import com.zipinfo.ai.model.ModelSession;
import com.zipinfo.ai.model.ModelSettings;
import com.zipinfo.ai.model.ModelTurn;
import com.zipinfo.ai.model.UserPart;
import com.zipinfo.ai.reflex.Setup;
import com.zipinfo.ai.reflex.Variant;
import com.zipinfo.ai.tools.RunState;
import com.zipinfo.ai.tools.Tools;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 기록 되살리기 대조(verify, 실제 자료 층 계획 f판 1단계 확인 2·3). 한 단계 기록 폴더의 기록마다 둘을 본다.
 * <ul>
 * <li>칸: 기록 머리의 요청 지문 칸(fingerprint_parts)과 지금 코드로 센 칸이 다른 것을 적는다. Runner.status()를 그대로 쓴다(읽기만 한다).
 *     plan 명령은 쓰지 않는다(단계 폴더의 plan.txt를 새로 쓴다).</li>
 * <li>되살리기: 끝난 기록을 지금 코드로 되살려 기록과 댄다. 이어 돌리기 장치(RunClient의 되살리기, Replayer)를 그대로 쓰되 단계 폴더에는 아무것도 쓰지 않는다.
 *   <ul>
 *   <li>Runner.runOne은 쓰지 않는다(끝난 실행을 건너뛰고, resume·end·pause 줄을 기록에 쓴다).</li>
 *   <li>기록은 RunFile.read(p, false)로 읽는다. 덜 쓰인 끝 줄을 잘라 내지 않는다. 되살리기에는 이어 돌리기처럼 replayEvents·replayResponses를 쓴다.</li>
 *   <li>Replayer가 기록 뒤의 새 사건을 쓰려 하거나 RunClient가 시도(attempt) 줄을 쓰려 하면 어긋남으로 멈춘다.</li>
 *   <li>live 자리는 open·replay만 실제 구현에 맡긴다. replay는 기록의 응답 원문을 읽을 뿐 요청을 보내지 않는다. send·resend는 어긋남으로 멈춘다
 *       (ModelError가 아니다. ModelError면 RunClient가 재시도하며 attempt를 쓴다). 그래서 API 키가 필요 없다.</li>
 *   <li>대는 것: 고리 사건마다(시각 at·시간 millis만 빼고, Replayer), 끝에서 남은 사건과 응답(Runner.runOne과 같은 검사),
 *       끝난 꼴(end 줄의 outcome·turns·answer. end는 고리 사건이 아니어서 따로 댄다).</li>
 *   </ul></li>
 * <li>결과: 기록 폴더 밖의 파일 하나에 기록마다 한 줄(TSV, UTF-8, 줄 끝 LF)을 쓴다. 이미 있으면 쓰지 않는다. 글은 쓰지 않는다(실행 ID, 판, 칸 이름, 까닭, 사건 종류와 차례뿐).
 *     기준 파일과 고친 뒤 파일을 바이트로 댈 수 있게 줄은 파일 이름 차례이고 시각을 넣지 않는다.</li>
 * <li>화면에는 수만 낸다.</li>
 * </ul>
 * 결과 줄의 칸: 실행, 판, 칸(달라진 지문 칸을 ·로 이음, 없으면 "없음", 지문만 다르면 "지문"), 되살리기(맞음·어긋남·예외·끝나지 않은 기록·빈 기록·기록 문제),
 * 까닭(다름: 기록과 다른 사건, 사건 많음: 기록 뒤에 새 사건, 새 요청: 기록에 없는 요청, 시도: attempt를 쓰려 함, 끝에 남음: 끝났는데 기록이 남음,
 * 예외면 예외 클래스 이름, 기록 문제면 읽기·이름·판이나 문항 없음·나눔),
 * 차례(어긋난 고리 사건의 차례, 1부터. 기록 뒤면 기록의 고리 사건 수 + 1), 사건(그 차례의 기록 사건 종류, 기록 뒤면 "기록 뒤" + 새 사건 종류), 끝(같음·다름).
 */
final class Verify {
    static final String HEAD = "실행\t판\t칸\t되살리기\t까닭\t차례\t사건\t끝";
    /** 요청을 보내지 않으므로 쓰이지 않는 키(SDK가 빈 값을 받지 않아 넣는 자리표시다). */
    static final String NO_KEY = "verify-sends-no-request";
    /** 요청을 보내지 않으므로 쓰이지 않는 주소. 그래도 보내게 되면 PC 밖으로 나가지 않고 연결 오류가 나게 닫힌 자리(discard 포트)를 준다. */
    static final String NO_URL = "http://127.0.0.1:9";

    private Verify() {}

    /** 실행 하나의 결과 줄. */
    record Row(String run, String variant, String parts, String replay, String why, String at, String event, String end) {
        String line() {
            return String.join("\t", run, variant, parts, replay, why, at, event, end);
        }
    }

    /**
     * 단계 폴더 dir의 기록을 모두 대 보고 out에 쓴다. runsRoot는 기록 폴더들의 뿌리(files.out)이고 out은 그 밖이어야 한다.
     * clients는 모델마다 실제 구현을 만든다(open·replay에만 쓴다). 다 보면 0으로 끝난다(어긋남이 있어도 0이다. 기준과 대는 것은 사람이 한다).
     */
    static int run(Inputs in, RunSettings s, Path dir, Path runsRoot, Path out, Runner.Clients clients, PrintStream screen) throws IOException {
        Path o = out.toAbsolutePath().normalize();
        Path root = runsRoot.toAbsolutePath().normalize();
        if (o.startsWith(root)) {
            throw new IllegalArgumentException("결과 파일은 기록 폴더(" + root + ") 밖에 둔다: " + o);
        }
        if (Files.exists(o)) {
            throw new IllegalArgumentException("결과 파일이 이미 있다(덮어쓰지 않는다): " + o);
        }
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("기록 폴더가 없다: " + dir);
        }
        Runner.Status st = new Runner(in, s, dir, clients, x -> { }, screen).status();
        Map<String, List<String>> stale = new HashMap<>();
        st.stale().forEach(x -> stale.put(x.file(), x.changed()));
        Map<String, Variant> variants = new LinkedHashMap<>();
        in.variants().forEach(v -> variants.put(v.id(), v));
        Map<String, Question> questions = new LinkedHashMap<>();
        in.questions().forEach(q -> questions.put(q.id(), q));
        Map<String, ModelClient> live = new HashMap<>();
        List<Row> rows = new ArrayList<>();
        for (Path f : files(dir)) {
            rows.add(one(f, variants, questions, stale, in, s, clients, live));
        }
        StringBuilder sb = new StringBuilder(HEAD).append('\n');
        rows.forEach(r -> sb.append(r.line()).append('\n'));
        if (o.getParent() != null) {
            Files.createDirectories(o.getParent());
        }
        Files.writeString(o, sb.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        screen.print(summary(s.stage(), rows, o));
        return 0;
    }

    private static List<Path> files(Path dir) throws IOException {
        try (Stream<Path> st = Files.list(dir)) {
            return st.filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted().toList();
        }
    }

    private static Row one(Path f, Map<String, Variant> variants, Map<String, Question> questions, Map<String, List<String>> stale, Inputs in,
                           RunSettings s, Runner.Clients clients, Map<String, ModelClient> live) {
        String name = f.getFileName().toString();
        String run = name.substring(0, name.length() - ".jsonl".length());
        RunFile rf;
        try {
            rf = RunFile.read(f, false);
        } catch (IOException e) {
            return new Row(run, "-", "-", "기록 문제", "읽기", "-", "-", "-");
        }
        JsonNode h = rf.header();
        if (h == null) {
            return new Row(run, "-", "-", "빈 기록", "-", "-", "-", "-");
        }
        String vid = h.path("variant").path("id").asText();
        if (Runner.misnamed(name, h) != null) {
            return new Row(run, vid, "-", "기록 문제", "이름", "-", "-", "-");
        }
        Variant v = variants.get(vid);
        Question q = questions.get(h.path("question").path("id").asText());
        if (v == null || q == null) {
            return new Row(run, vid, "-", "기록 문제", "판이나 문항 없음", "-", "-", "-");
        }
        if (!s.split().equals(h.path("split").asText())) {
            return new Row(run, vid, "-", "기록 문제", "나눔", "-", "-", "-");
        }
        String parts = "없음";
        if (stale.containsKey(name)) {
            parts = stale.get(name).isEmpty() ? "지문" : String.join("·", stale.get(name));
        }
        if (!rf.complete()) {
            return new Row(run, vid, parts, "끝나지 않은 기록", "-", "-", "-", "-");
        }
        ModelSettings ms = s.model(v.model());
        ModelClient real = live.computeIfAbsent(ms.model(), m -> clients.of(ms, s.cache(), Duration.ofSeconds(s.timeoutSeconds())));
        return replay(run, vid, parts, rf, v, q, in, s, real);
    }

    private static Row replay(String run, String vid, String parts, RunFile rf, Variant v, Question q, Inputs in, RunSettings s, ModelClient real) {
        Setup setup = Setup.of(v, in.data(), in.cards(), in.lists(), in.memory(), s.maxTurns());
        List<JsonNode> recorded = rf.replayEvents();
        String[] why = {null};
        String[] extra = {null};
        Replayer rp = new Replayer(recorded, e -> {
            why[0] = "사건 많음";
            extra[0] = String.valueOf(e.get("type"));
            throw new Replayer.Mismatch("기록보다 고리 사건이 많다");
        });
        RunClient rc = new RunClient(blocking(real, why), rf.replayResponses(), rp, new Control(BigDecimal.ONE, BigDecimal.ZERO, x -> { }), s.retry(), e -> {
            why[0] = "시도";
            throw new Replayer.Mismatch("시도(attempt) 줄을 쓰려 했다");
        }, s.prices(), v.model(), s.cache().ttl());
        QuestionLoop loop = new QuestionLoop(rc, new Tools(in.data()), in.data(), setup.config());
        loop.record().onEvent(e -> {
            try {
                rp.accept(e);
            } catch (Replayer.Mismatch m) {
                if (why[0] == null) {
                    why[0] = "다름";
                }
                throw m;
            }
        });
        RunState state = new RunState(in.listings().get(q.key()), in.metas().get(q.key()));
        try {
            RunRecord rec = loop.start(setup.system(), setup.specs(), q.text(), state);
            if (!rp.done() || !rc.replayDone()) {
                return new Row(run, vid, parts, "어긋남", "끝에 남음", at(rp), event(rp, recorded, null), "-");
            }
            JsonNode end = rf.end();
            String answer = end.hasNonNull("answer") ? end.get("answer").asText() : null;
            boolean same = end.path("outcome").asText().equals(rec.outcome().name()) && end.path("turns").asInt(-1) == rec.turns()
                    && Objects.equals(answer, rec.answer());
            return new Row(run, vid, parts, "맞음", "-", "-", "-", same ? "같음" : "다름");
        } catch (Replayer.Mismatch m) {
            return new Row(run, vid, parts, "어긋남", why[0] == null ? "새 요청" : why[0], at(rp), event(rp, recorded, extra[0]), "-");
        } catch (ModelError | RuntimeException e) {
            return new Row(run, vid, parts, "예외", e.getClass().getSimpleName(), at(rp), event(rp, recorded, null), "-");
        }
    }

    /** 어긋난 차례(1부터). 기록의 사건을 다 맞춘 뒤면 기록의 고리 사건 수 + 1이다. */
    private static String at(Replayer rp) {
        return Integer.toString(rp.position() + 1);
    }

    private static String event(Replayer rp, List<JsonNode> recorded, String extra) {
        int i = rp.position();
        if (i < recorded.size()) {
            return recorded.get(i).path("type").asText();
        }
        return extra == null ? "기록 뒤" : "기록 뒤 " + extra;
    }

    /** open·replay는 실제 구현에 맡기고 send·resend는 어긋남으로 멈추는 클라이언트. 요청을 보내지 않는다. */
    static ModelClient blocking(ModelClient real, String[] why) {
        return (system, tools) -> {
            ModelSession inner = real.open(system, tools);
            return new ModelSession() {
                @Override
                public ModelTurn send(List<UserPart> parts) {
                    why[0] = "새 요청";
                    throw new Replayer.Mismatch("기록에 없는 요청을 보내려 했다");
                }

                @Override
                public ModelTurn resend() {
                    why[0] = "새 요청";
                    throw new Replayer.Mismatch("기록에 없는 요청을 다시 보내려 했다");
                }

                @Override
                public ModelTurn replay(List<UserPart> parts, JsonNode raw, long millis) {
                    return inner.replay(parts, raw, millis);
                }
            };
        };
    }

    /** 화면에 낼 수. */
    static String summary(String stage, List<Row> rows, Path out) {
        Map<String, Long> replay = count(rows.stream().map(Row::replay));
        long partsSame = rows.stream().filter(r -> r.parts().equals("없음")).count();
        long partsDiff = rows.stream().filter(r -> !r.parts().equals("없음") && !r.parts().equals("-")).count();
        Map<String, Long> partsBy = count(rows.stream().map(Row::parts).filter(p -> !p.equals("없음") && !p.equals("-")));
        Map<String, Long> firstBy = count(rows.stream().filter(r -> r.replay().equals("어긋남")).map(r -> r.why() + "·" + r.event()));
        Map<String, Long> problems = count(rows.stream().filter(r -> r.replay().equals("기록 문제") || r.replay().equals("예외"))
                .map(r -> r.replay() + "·" + r.why()));
        Map<String, Long> end = count(rows.stream().map(Row::end).filter(e -> !e.equals("-")));
        StringBuilder sb = new StringBuilder();
        sb.append("되살리기 대조: 단계 ").append(stage).append(", 기록 ").append(rows.size()).append("개 (빈 기록 ").append(replay.getOrDefault("빈 기록", 0L))
                .append(", 기록 문제 ").append(replay.getOrDefault("기록 문제", 0L)).append(")\n");
        sb.append("칸: 같음 ").append(partsSame).append(", 다름 ").append(partsDiff).append(partsBy.isEmpty() ? "" : " (" + list(partsBy) + ")").append('\n');
        sb.append("되살리기: 맞음 ").append(replay.getOrDefault("맞음", 0L)).append(", 어긋남 ").append(replay.getOrDefault("어긋남", 0L))
                .append(", 예외 ").append(replay.getOrDefault("예외", 0L)).append(", 끝나지 않은 기록 ").append(replay.getOrDefault("끝나지 않은 기록", 0L)).append('\n');
        if (!firstBy.isEmpty()) {
            sb.append("첫 어긋남(까닭·사건): ").append(list(firstBy)).append('\n');
        }
        if (!problems.isEmpty()) {
            sb.append("기록 문제·예외: ").append(list(problems)).append('\n');
        }
        sb.append("끝: 같음 ").append(end.getOrDefault("같음", 0L)).append(", 다름 ").append(end.getOrDefault("다름", 0L)).append('\n');
        sb.append("결과 파일: ").append(out).append(" (줄 ").append(rows.size() + 1).append(")\n");
        return sb.toString();
    }

    private static Map<String, Long> count(Stream<String> s) {
        return s.collect(Collectors.groupingBy(x -> x, TreeMap::new, Collectors.counting()));
    }

    private static String list(Map<String, Long> m) {
        return m.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(", "));
    }
}
