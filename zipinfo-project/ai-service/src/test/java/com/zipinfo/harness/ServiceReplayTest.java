package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.ai.data.ListingMeta;
import com.zipinfo.ai.model.AnthropicModelClient;
import com.zipinfo.ai.model.ModelClient;
import com.zipinfo.ai.reflex.Setup;
import com.zipinfo.ai.reflex.Variant;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.PyJson;
import com.zipinfo.service.Refusal;
import com.zipinfo.service.engine.Engine;
import com.zipinfo.service.engine.Locks;
import com.zipinfo.service.engine.OneRun;
import com.zipinfo.service.engine.RunLog;
import com.zipinfo.service.engine.Settings;
import com.zipinfo.service.input.Intake;
import com.zipinfo.service.input.Questions;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P1·P2·P4(7-1 설계 g판 7절): 5-4 기록을 일꾼 길로 다시 돈다. PC에서만 돈다. 5-4 기록 폴더, prep/out의 v2 판과 매물 입력이
 * 있어야 하고, 없으면 건너뛴다(여기 상자에는 없다). 하네스의 패키지 안 장치(RunClient·Replayer·Verify.blocking·Control)를 쓰려고
 * 하네스 패키지에 둔다.
 * <ul>
 * <li><b>P1 매물:</b> 예시 매물 CSV를 DB 꼴 글로 넣어 일꾼 Intake(얼린 주소 파일)를 거친 매물이, 키를 하네스의 L 키로 넣었을 때
 *     하네스 입력(in.listings)과 75/75 통째로 같다(값과 칸 차례). 메타는 (단지 ID, 거래)만 같다. 층·나눔은 일꾼이 일부러 다르게 둔다.
 *     운영의 범위 검사(v2 판의 validity, Jobs와 같은 셈)도 75/75 지난다.</li>
 * <li><b>P1 되살리기:</b> 기록마다 일꾼 OneRun을 돌린다. 모델 자리에는 하네스 RunClient를 넣는다. RunClient는 기록의 응답을 차례로
 *     되살리고, 새 요청을 보내거나 재시도(attempt)를 하려 하면 어긋남으로 멈춘다(Verify와 같은 짜임, 요청을 보내지 않아 키가 없다).
 *     질문 글은 기록의 글, 자료는 하네스가 읽은 v2 판이다. 고리 사건마다 하네스 Replayer로 기록과 댄다(시각·시간 칸만 뺀다).
 *     그래서 첫 메시지(매물·질문), 도구 결과, ④ 판정, 응답이 사건마다 같아야 한다. 끝난 꼴(outcome·turns·answer)도 기록의 end 줄과 같다.</li>
 * <li><b>P2:</b> 일꾼 Engine이 v2 판으로 만든 Setup과 일꾼 설정으로 센 c11 판 지문이 얼림 글 값(1CF7229E…)이고,
 *     기록마다 머리의 지문 칸(fingerprint_parts)과 실행 지문(fingerprint)이 같다.</li>
 * <li><b>P4:</b> 기록마다 일꾼이 센 돈(되살린 응답의 사용량을 일꾼 단가 셈에 넣은 값)이 하네스 셈(기록의 response 사건)과 같고,
 *     합이 $0.4248이다. 되살리기가 맞은 기록만 댄다.</li>
 * </ul>
 * 화면과 실패 글에는 수, 사건 종류, 칸 이름만 낸다(문항·답·매물 글을 찍지 않는다).
 */
class ServiceReplayTest {
    static final String C11 = "1CF7229E51CFD9178028D5E51FA2D23735F06E3A5359588C6EF73FAC9AF3C58E";
    static final int RECORDS = 150;

    @Test
    void replayFiveFourThroughService(@TempDir Path tmp) throws Exception {
        Path exp = Frozen.EXP.toAbsolutePath().normalize();
        RunSettings rs = RunSettings.load(exp.resolve(Locks.SETTINGS_FILE));
        Path dir = exp.resolve(rs.files().out()).resolve(rs.stage());
        boolean pc = Files.isDirectory(dir) && Files.isDirectory(DataVersion.dir(exp, rs.files().data()))
                && Files.isRegularFile(exp.resolve("prep/out/listings_input_v1.json"));
        assumeTrue(pc, "PC 자료(5-4 기록, prep/out의 v2 판과 매물 입력)가 없어 건너뛴다");
        Inputs in = Inputs.load(exp, rs);

        // P1 매물
        List<Map<String, String>> rows = Frozen.listings();
        Intake intake = new Intake(Frozen.book());
        Map<String, Listing> listings = new HashMap<>();
        Map<String, ListingMeta> metas = new HashMap<>();
        int listingSame = 0;
        int metaSame = 0;
        int inScope = 0;
        for (int i = 0; i < rows.size(); i++) {
            String key = String.format("L%02d", i + 1);
            Map<String, String> db = dbForm(rows.get(i), i);
            Intake.Prepared p = intake.prepare(db, a -> true);
            try {
                intake.prepare(db, a -> !in.data().validity().candidates(a).isEmpty());
                inScope++;
            } catch (Refusal r) {
                // 범위 밖으로 막힌 수만 센다
            }
            Listing l = p.listing(key);
            ListingMeta m = p.meta(key);
            listings.put(key, l);
            metas.put(key, m);
            Listing hl = in.listings().get(key);
            if (hl != null && hl.equals(l) && PyJson.dumps(view(hl)).equals(PyJson.dumps(view(l)))) {
                listingSame++;
            }
            ListingMeta hm = in.metas().get(key);
            if (hm != null && hm.complexId().equals(m.complexId()) && hm.deal().equals(m.deal())) {
                metaSame++;
            }
        }

        // P2 판 지문
        Engine engine = Engine.load(exp);
        Settings st = engine.settings();
        Variant v = engine.variant();
        Setup setup = engine.setup(in.data());
        Map<String, Object> parts = Fingerprint.parts(v, setup, st.model(), st.cache(), st.maxTurns(), in.digests());
        String print = Fingerprint.of(parts);
        JsonNode partsNow = Json.M.readTree(Json.write(parts));
        Map<String, Question> questions = new HashMap<>();
        in.questions().forEach(q -> questions.put(q.id(), q));

        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted().toList();
        }
        ModelClient real = new AnthropicModelClient(Verify.NO_KEY, Verify.NO_URL, st.model(), OneRun.REQUEST_TIMEOUT, st.cache());
        ExecutorService pool = Executors.newFixedThreadPool(4);
        OneRun.Sleeper noWait = ms -> {
            throw new AssertionError("되살리기는 기다리지 않는다");
        };
        int printSame = 0;
        int partsSame = 0;
        Map<String, Integer> partsBy = new TreeMap<>();
        Map<String, Integer> replay = new TreeMap<>();
        Map<String, Integer> firstBy = new TreeMap<>();
        int endSame = 0;
        int costSame = 0;
        BigDecimal serviceTotal = BigDecimal.ZERO;
        BigDecimal harnessTotal = BigDecimal.ZERO;
        try {
            for (Path f : files) {
                String name = f.getFileName().toString();
                RunFile rf = RunFile.read(f, false);
                JsonNode h = rf.header();
                if (h == null || Runner.misnamed(name, h) != null || !rf.complete() || !rs.split().equals(h.path("split").asText())) {
                    count(replay, "기록 문제");
                    continue;
                }
                JsonNode hq = h.path("question");
                String key = hq.path("key").asText();
                Question q = questions.get(hq.path("id").asText());
                if (q == null || !listings.containsKey(key) || !v.id().equals(h.path("variant").path("id").asText())) {
                    count(replay, "기록 문제");
                    continue;
                }

                // P2: 실행 지문과 지문 칸
                if (q.key().equals(key) && q.text().equals(hq.path("text").asText()) && Fingerprint.run(print, q).equals(h.path("fingerprint").asText())) {
                    printSame++;
                }
                List<String> changed = changed(h.path("fingerprint_parts"), partsNow);
                if (changed.isEmpty()) {
                    partsSame++;
                } else {
                    changed.forEach(k -> count(partsBy, k));
                }

                // P1: 되살리기
                List<JsonNode> recorded = rf.replayEvents();
                String[] why = {null};
                Replayer rp = new Replayer(recorded, e -> {
                    why[0] = "사건 많음";
                    throw new Replayer.Mismatch("기록보다 고리 사건이 많다");
                });
                String model = h.path("variant").path("model").asText();
                String ttl = h.path("cache").path("ttl").asText("5m");
                RunClient rc = new RunClient(Verify.blocking(real, why), rf.replayResponses(), rp, new Control(BigDecimal.ONE, BigDecimal.ZERO, x -> { }),
                        rs.retry(), e -> {
                            why[0] = "시도";
                            throw new Replayer.Mismatch("시도(attempt) 줄을 쓰려 했다");
                        }, rs.prices(), model, ttl);
                OneRun one = new OneRun(engine, rc, pool, System::nanoTime, noWait, OneRun.RUN_LIMIT, "p1");
                String run = name.substring(0, name.length() - ".jsonl".length());
                OneRun.Job job = new OneRun.Job(run, listings.get(key), metas.get(key), new Questions.Question("p1", 0, 0, hq.path("text").asText()),
                        rs.files().data(), in.data());
                OneRun.Result r;
                try (RunLog log = RunLog.create(tmp.resolve(name), Clock.systemUTC())) {
                    r = one.run(job, log, e -> {
                        try {
                            rp.accept(e);
                        } catch (Replayer.Mismatch m) {
                            if (why[0] == null) {
                                why[0] = "다름";
                            }
                            throw m;
                        }
                    });
                }
                String event = rp.position() < recorded.size() ? recorded.get(rp.position()).path("type").asText() : "기록 뒤";
                boolean matched = false;
                if (why[0] != null) {
                    count(replay, "어긋남");
                    count(firstBy, why[0] + "·" + event + "·" + (rp.position() + 1) + "번째");
                } else if (r.errorClass() != null) {
                    count(replay, "예외");
                    count(firstBy, "예외·" + r.errorClass().substring(r.errorClass().lastIndexOf('.') + 1) + "·" + event);
                } else if (!rp.done() || !rc.replayDone()) {
                    count(replay, "어긋남");
                    count(firstBy, "끝에 남음·" + event);
                } else {
                    matched = true;
                    count(replay, "맞음");
                    JsonNode end = rf.end();
                    String answer = end.hasNonNull("answer") ? end.get("answer").asText() : null;
                    if (end.path("outcome").asText().equals(r.outcome()) && end.path("turns").asInt(-1) == r.turns() && Objects.equals(answer, r.answer())
                            && r.done() == "SUBMITTED".equals(r.outcome()) && r.cutCalls() == 0) {
                        endSame++;
                    }
                }

                // P4: 돈(되살리기가 맞은 기록만 댄다. 어긋난 기록은 일꾼이 중간에 멈춰 셈이 짧다)
                if (!matched) {
                    continue;
                }
                BigDecimal harness = BigDecimal.ZERO;
                for (JsonNode e : rf.loopEvents()) {
                    if ("response".equals(e.path("type").asText())) {
                        harness = harness.add(rs.prices().withCache(model, Prices.use(e, ttl)));
                    }
                }
                if (harness.compareTo(r.costUsd()) == 0) {
                    costSame++;
                }
                serviceTotal = serviceTotal.add(r.costUsd());
                harnessTotal = harnessTotal.add(harness);
            }
        } finally {
            pool.shutdownNow();
        }

        int n = files.size();
        StringBuilder sb = new StringBuilder();
        sb.append("P1 매물: 하네스 입력과 통째로 같음 ").append(listingSame).append("/75, 메타(단지 ID·거래) 같음 ").append(metaSame)
                .append("/75, 운영 범위 검사 지남 ").append(inScope).append("/75\n");
        sb.append("P2 판 지문: 일꾼 ").append(print, 0, 8).append("… (").append(C11.equals(print) ? "얼림 글과 같음" : "얼림 글과 다름")
                .append("), 기록 ").append(n).append("개 가운데 실행 지문 같음 ").append(printSame).append(", 지문 칸 같음 ").append(partsSame)
                .append(partsBy.isEmpty() ? "" : " (다른 칸: " + list(partsBy) + ")").append('\n');
        sb.append("P1 되살리기: 기록 ").append(n).append("개, 맞음 ").append(replay.getOrDefault("맞음", 0)).append(", 어긋남 ")
                .append(replay.getOrDefault("어긋남", 0)).append(", 예외 ").append(replay.getOrDefault("예외", 0)).append(", 기록 문제 ")
                .append(replay.getOrDefault("기록 문제", 0)).append(", 끝 꼴 같음 ").append(endSame).append('\n');
        if (!firstBy.isEmpty()) {
            sb.append("P1 첫 어긋남(까닭·사건·차례): ").append(list(firstBy)).append('\n');
        }
        sb.append("P4 돈: 일꾼 $").append(usd(serviceTotal)).append(", 하네스 셈 $").append(usd(harnessTotal)).append(" (")
                .append(serviceTotal.compareTo(harnessTotal) == 0 ? "같음" : "다름").append("), 실행마다 같음 ").append(costSame).append('\n');
        System.out.print(sb);

        int listingSameF = listingSame;
        int metaSameF = metaSame;
        int inScopeF = inScope;
        int printSameF = printSame;
        int partsSameF = partsSame;
        int endSameF = endSame;
        int costSameF = costSame;
        BigDecimal serviceF = serviceTotal;
        BigDecimal harnessF = harnessTotal;
        assertAll(
                () -> assertEquals(75, in.listings().size(), "하네스 매물 입력 수"),
                () -> assertEquals(75, listingSameF, "P1 매물: 하네스 입력과 통째로 같은 수"),
                () -> assertEquals(75, metaSameF, "P1 메타: 단지 ID·거래가 같은 수"),
                () -> assertEquals(75, inScopeF, "운영 범위 검사를 지난 예시 매물 수"),
                () -> assertEquals(C11, print, "P2: 일꾼 c11 판 지문(얼림 글)"),
                () -> assertEquals(RECORDS, n, "5-4 기록 수"),
                () -> assertEquals(n, printSameF, "P2: 실행 지문이 같은 기록 수"),
                () -> assertEquals(n, partsSameF, "P2: 지문 칸이 같은 기록 수"),
                () -> assertEquals(n, replay.getOrDefault("맞음", 0), "P1: 되살리기가 맞은 기록 수"),
                () -> assertEquals(n, endSameF, "P1: 끝 꼴이 같은 기록 수"),
                () -> assertEquals(n, costSameF, "P4: 돈이 같은 기록 수"),
                () -> assertEquals(0, serviceF.compareTo(harnessF), "P4: 일꾼 돈 합과 하네스 셈 합"),
                () -> assertEquals("0.4248", usd(serviceF), "P4: 5-4 돈 합"));
    }

    /** DB 꼴(시험 A1과 같은 바꿈): 홀수 줄은 주소에 상세주소를 붙이고, 매매·전세의 월세 칸은 null·빈 글·0을 돌려 넣는다. */
    static Map<String, String> dbForm(Map<String, String> csv, int i) {
        Map<String, String> m = new HashMap<>();
        for (String k : Listing.NINE) {
            m.put(k, csv.get(k));
        }
        if (i % 2 == 1) {
            m.put("stockAddress", csv.get("stockAddress") + "101동 1001호");
        }
        if (!csv.get("deal").equals("월세")) {
            m.put("stockFeeMonth", i % 3 == 0 ? null : i % 3 == 1 ? "" : "0");
        }
        return m;
    }

    /** 매물을 prep model_input 꼴(key, fields, evidence)로. 칸 차례까지 대려고 쓴다. */
    static Map<String, Object> view(Listing l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", l.key());
        m.put("fields", l.fields());
        m.put("evidence", l.evidence());
        return m;
    }

    /** 하네스 Runner.changed와 같은 셈: 기록의 지문 칸과 지금 칸이 다른 칸 이름. */
    static List<String> changed(JsonNode was, JsonNode now) {
        Set<String> keys = new TreeSet<>();
        was.fieldNames().forEachRemaining(keys::add);
        now.fieldNames().forEachRemaining(keys::add);
        List<String> out = new ArrayList<>();
        for (String k : keys) {
            if (!Objects.equals(was.get(k), now.get(k))) {
                out.add(k);
            }
        }
        return out;
    }

    static String usd(BigDecimal x) {
        return x.setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private static void count(Map<String, Integer> m, String k) {
        m.merge(k, 1, Integer::sum);
    }

    private static String list(Map<String, Integer> m) {
        return m.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(", "));
    }
}
