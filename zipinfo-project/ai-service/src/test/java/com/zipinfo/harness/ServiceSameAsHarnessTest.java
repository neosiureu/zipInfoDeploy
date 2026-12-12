package com.zipinfo.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.cards.Cards;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Prints;
import com.zipinfo.service.engine.K05;
import com.zipinfo.service.engine.Locks;
import com.zipinfo.service.engine.Settings;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 일꾼이 하네스에서 옮긴 셈이 하네스와 같은지(7-1 설계 g판 7절). 하네스의 패키지 안 함수를 부르려고 이 시험만 하네스 패키지에 둔다.
 * <ul>
 * <li>B4 단가: 일꾼 Prices의 돈 셈과 단 고르기가 하네스 Prices와 같다(가짜 사용량 여럿, 10만 토큰 넘는 단, 캐시 쓰기 나눔).</li>
 * <li>B5 K05: 일꾼 K05.months가 하네스 DataVersion.cardProvMonths와 같다(카드 v1·v2, 말이 둘인 것, K05 없는 것).</li>
 * <li>설정: 일꾼 Settings가 하네스 RunSettings의 모델 설정·캐시·턴 상한과 같다.</li>
 * <li>지문: 일꾼 Prints.file·folder가 하네스 Fingerprint.file·cards와 같고, Locks의 값이 하네스로 센 값과 같다.</li>
 * </ul>
 */
class ServiceSameAsHarnessTest {
    static final ObjectMapper BIG = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    @Test
    void pricesSameAsHarness() throws Exception {
        Path f = Frozen.EXP.resolve(Locks.SETTINGS_FILE);
        JsonNode prices = BIG.readTree(Prints.lf(Files.readAllBytes(f))).get("prices");
        Prices h = Prices.parse(prices);
        com.zipinfo.service.engine.Prices s = com.zipinfo.service.engine.Prices.parse(prices);
        assertEquals(h.date(), s.date());
        long[][] uses = {{100, 1000, 200, 50}, {0, 0, 0, 0}, {5000, 0, 9000, 800}, {99_000, 1000, 0, 3000}, {99_000, 1000, 1, 3000},
                {120_000, 0, 0, 16000}, {3, 99_997, 0, 1}, {3, 99_998, 0, 1}};
        int n = 0;
        for (String model : List.of("claude-haiku-5-5", "claude-opus-5-5")) {
            for (long[] u : uses) {
                for (String ttl : List.of("5m", "1h")) {
                    for (JsonNode raw : raws(u[2])) {
                        Prices.Use hu = Prices.use(u[0], u[1], u[2], u[3], raw, ttl);
                        com.zipinfo.service.engine.Prices.Use su = com.zipinfo.service.engine.Prices.use(u[0], u[1], u[2], u[3], raw, ttl);
                        assertEquals(hu.write5m(), su.write5m());
                        assertEquals(hu.write1h(), su.write1h());
                        BigDecimal a = h.withCache(model, hu);
                        BigDecimal b = s.withCache(model, su);
                        assertEquals(0, a.compareTo(b), "돈 셈이 하네스와 같다");
                        n++;
                    }
                }
            }
        }
        System.out.println("B4 단가: 하네스 Prices와 같음 " + n + "개");
    }

    /** 캐시 쓰기 나눔: 원문 없음, 5분만, 1시간만, 섞임, 합이 맞지 않음. */
    static List<JsonNode> raws(long write) {
        ObjectMapper m = new ObjectMapper();
        ObjectNode a = m.createObjectNode();
        a.putObject("usage").putObject("cache_creation").put("ephemeral_5m_input_tokens", write).put("ephemeral_1h_input_tokens", 0);
        ObjectNode b = m.createObjectNode();
        b.putObject("usage").putObject("cache_creation").put("ephemeral_5m_input_tokens", 0).put("ephemeral_1h_input_tokens", write);
        ObjectNode c = m.createObjectNode();
        c.putObject("usage").putObject("cache_creation").put("ephemeral_5m_input_tokens", write / 2).put("ephemeral_1h_input_tokens",
                write - write / 2);
        ObjectNode d = m.createObjectNode();
        d.putObject("usage").putObject("cache_creation").put("ephemeral_5m_input_tokens", write + 7).put("ephemeral_1h_input_tokens", 0);
        return java.util.Arrays.asList(null, a, b, c, d, m.createObjectNode());
    }

    @Test
    void k05SameAsHarness(@TempDir Path tmp) throws Exception {
        for (String v : List.of("v1", "v2")) {
            Cards c = Cards.load(Frozen.EXP.resolve("cards").resolve(v));
            assertEquals(DataVersion.cardProvMonths(c), K05.months(c), "카드 " + v);
        }
        assertEquals(3, K05.months(Cards.load(Frozen.EXP.resolve("cards/v2"))));
        // 말이 둘인 K05, K05 없는 카드
        Path two = copy(Frozen.EXP.resolve("cards/v2"), tmp.resolve("two"));
        String k05 = Files.readString(two.resolve("K05.md"), StandardCharsets.UTF_8);
        assertTrue(k05.contains("마지막 세 달"));
        Files.writeString(two.resolve("K05.md"), k05.replace("마지막 세 달", "마지막 세 달 또는 마지막 두 달"), StandardCharsets.UTF_8);
        Cards twoCards = Cards.load(two);
        assertEquals(0, K05.months(twoCards));
        assertEquals(DataVersion.cardProvMonths(twoCards), K05.months(twoCards));
        Path none = copy(Frozen.EXP.resolve("cards/v2"), tmp.resolve("none"));
        Files.delete(none.resolve("K05.md"));
        Cards noneCards = Cards.load(none);
        assertEquals(0, K05.months(noneCards));
        assertEquals(DataVersion.cardProvMonths(noneCards), K05.months(noneCards));
        System.out.println("B5 K05 잠정 길이: 하네스와 같음(카드 v1·v2, 말이 둘, K05 없음)");
    }

    static Path copy(Path from, Path to) throws Exception {
        Files.createDirectories(to);
        try (Stream<Path> s = Files.list(from)) {
            for (Path p : s.toList()) {
                Files.copy(p, to.resolve(p.getFileName()));
            }
        }
        return to;
    }

    /**
     * P2의 앞 절반(상대 검토, 7-1 중간 판): 일꾼 Engine.setup으로 짠 c11의 판 지문이 5-4 얼림 글의 값(109줄)과 같다.
     * 지문 칸은 하네스 셈(Fingerprint.parts·Inputs.digests) 그대로이고, 자료는 v2 창만 맞춘 빈 자료다(Setup은 자료에서 창만 읽는다).
     * 하네스 길(목록을 읽고 기억은 비운 Setup.of)과도 같다.
     */
    @Test
    void variantFingerprintSameAsFrozen(@TempDir Path tmp) throws Exception {
        Path f = Frozen.EXP.resolve(Locks.SETTINGS_FILE);
        RunSettings rs = RunSettings.load(f);
        com.zipinfo.service.engine.Engine e = com.zipinfo.service.engine.Engine.load(Frozen.EXP);
        com.zipinfo.ai.tools.DataSet data = emptyData(tmp, new com.zipinfo.ai.data.Window("202312", "202611", 3));
        Inputs.Digests d = Inputs.digests(Frozen.EXP, rs);
        com.zipinfo.ai.reflex.Variant v = e.variant();
        String service = Fingerprint.of(Fingerprint.parts(v, e.setup(data), rs.model(v.model()), rs.cache(), rs.maxTurns(), d));
        assertEquals("1CF7229E51CFD9178028D5E51FA2D23735F06E3A5359588C6EF73FAC9AF3C58E", service, "c11 판 지문(얼림 글)");
        com.zipinfo.ai.reflex.Setup harness = com.zipinfo.ai.reflex.Setup.of(v, data, e.cards(),
                com.zipinfo.ai.reflex.IntentLists.load(Frozen.EXP.resolve(rs.files().lists())), com.zipinfo.ai.reflex.Memory.EMPTY, rs.maxTurns());
        assertEquals(service, Fingerprint.of(Fingerprint.parts(v, harness, rs.model(v.model()), rs.cache(), rs.maxTurns(), d)));
        System.out.println("P2 앞 절반: 일꾼 Setup의 c11 판 지문이 얼림 글 값과 같음(1CF7229E…)");
    }

    /** 창만 맞춘 빈 판 자료. */
    static com.zipinfo.ai.tools.DataSet emptyData(Path dir, com.zipinfo.ai.data.Window w) throws Exception {
        Files.writeString(dir.resolve("trades.csv"), String.join(",", com.zipinfo.ai.data.TradeStore.TRADE_HEADER) + "\n");
        Files.writeString(dir.resolve("bundles.csv"), String.join(",", com.zipinfo.ai.data.TradeStore.BUNDLE_HEADER) + "\n");
        Files.writeString(dir.resolve("validity.csv"), String.join(",", com.zipinfo.ai.data.ValidityTable.HEADER) + "\n");
        Files.writeString(dir.resolve("history.csv"), String.join(",", com.zipinfo.ai.data.History.HEADER) + "\n");
        return new com.zipinfo.ai.tools.DataSet(com.zipinfo.ai.data.TradeStore.load(dir.resolve("trades.csv"), dir.resolve("bundles.csv")),
                com.zipinfo.ai.data.ValidityTable.load(dir.resolve("validity.csv")),
                com.zipinfo.ai.data.History.load(dir.resolve("history.csv"), w), q -> null, w);
    }

    @Test
    void settingsAndPrintsSameAsHarness() throws Exception {
        Path f = Frozen.EXP.resolve(Locks.SETTINGS_FILE);
        RunSettings rs = RunSettings.load(f);
        Settings s = Settings.parse(Prints.lf(Files.readAllBytes(f)), "claude-haiku-5-5");
        assertEquals(rs.model("claude-haiku-5-5"), s.model());
        assertEquals(rs.cache(), s.cache());
        assertEquals(rs.maxTurns(), s.maxTurns());
        assertEquals(rs.version(), s.version());
        assertEquals(Fingerprint.file(f), Prints.file(f));
        assertEquals(Locks.SETTINGS, Fingerprint.file(f));
        assertEquals(Locks.VARIANTS, Fingerprint.file(Frozen.EXP.resolve(Locks.VARIANTS_FILE)));
        assertEquals(Locks.CARDS, Fingerprint.cards(Frozen.EXP.resolve(Locks.CARDS_DIR)));
        assertEquals(Fingerprint.cards(Frozen.EXP.resolve("cards/v1")), Prints.folder(Frozen.EXP.resolve("cards/v1")));
        System.out.println("설정·지문: 하네스와 같음(모델 설정, 캐시, 턴 상한, 설정·판 정의·카드 지문)");
    }
}
