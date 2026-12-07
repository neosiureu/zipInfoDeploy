package com.zipinfo.ai.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.ai.data.HistorySource;
import com.zipinfo.ai.data.Trade;
import com.zipinfo.ai.data.TradeSource;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.ai.data.Window;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 실제 자료 층 1-②: 도구는 자리(거래·주소·이력)와 창 값으로만 읽는다. 재생 클래스가 아닌 가짜 구현과 다른 창 값을 넣어 본다.
 * 창 밖 달은 거래 자리에 묻기 전에 SNAPSHOT_MISS이고, 받지 않은 묶음(null)도 SNAPSHOT_MISS다.
 */
class SourcesTest {
    static final ObjectMapper M = new ObjectMapper();

    static ObjectNode stats(String s, String e, String dong) {
        return M.createObjectNode().put("api", "apt_trade").put("region_code", "11680").put("start_month", s).put("end_month", e)
                .put("deal", "매매").put("dong", dong).put("jibun", "");
    }

    @Test
    void toolsReadOnlyThroughTheSourcesAndTheWindow(@TempDir Path dir) throws Exception {
        List<String> asked = new ArrayList<>();
        TradeSource trades = new TradeSource() {
            @Override
            public Integer received(String api, String code, String ym) {
                asked.add(ym);
                return ym.equals("202405") ? null : 0;
            }

            @Override
            public List<Trade> trades(String api, String code, String ym) {
                return List.of();
            }
        };
        HistorySource history = new HistorySource() {
            @Override
            public boolean hasDong(String sgg5, String path) {
                return path.equals("가동");
            }

            @Override
            public boolean hasRiUnder(String sgg5, String path) {
                return false;
            }

            @Override
            public Set<String> names() {
                return Set.of("가동");
            }
        };
        Map<String, String> found = new LinkedHashMap<>();
        for (String f : AddressBook.FIELDS) {
            found.put(f, f + "값");
        }
        // 자리의 약속대로 받은 글을 AddressBook.clean으로 다듬어 찾는다.
        AddressSource addresses = q -> AddressBook.clean(q).equals("서울 가로 1") ? List.of(found) : null;
        Path v = dir.resolve("validity.csv");
        Files.writeString(v, String.join(",", ValidityTable.HEADER) + "\n", StandardCharsets.UTF_8);
        Tools tools = new Tools(new DataSet(trades, ValidityTable.load(v), history, addresses, new Window("202401", "202406", 2)));
        RunState st = Fixture.run("L01", "0", 350_000_000L, 0, "84");

        ToolResult a = tools.call("trade_stats", stats("202401", "202404", ""), st);
        assertFalse(a.isError(), a.text());
        assertEquals(0, M.readTree(a.text()).get("S1.표본수").get("값").asInt());
        assertEquals(List.of("202401", "202402", "202403", "202404", "202401", "202402", "202403", "202404"), asked);

        asked.clear();
        ToolResult b = tools.call("trade_stats", stats("202406", "202407", ""), st);
        assertEquals("SNAPSHOT_MISS", b.errorCode());
        assertTrue(b.text().contains("202407"), b.text());
        assertEquals(List.of("202406"), asked);

        asked.clear();
        ToolResult c = tools.call("trade_stats", stats("202312", "202402", ""), st);
        assertEquals("SNAPSHOT_MISS", c.errorCode());
        assertEquals(List.of(), asked);

        ToolResult d = tools.call("trade_stats", stats("202404", "202405", ""), st);
        assertEquals("SNAPSHOT_MISS", d.errorCode());
        assertTrue(d.text().contains("202405"), d.text());

        assertFalse(tools.call("trade_stats", stats("202401", "202401", "가동"), st).isError());
        assertEquals("UNKNOWN_DONG", tools.call("trade_stats", stats("202401", "202401", "나동"), st).errorCode());

        ToolResult e = tools.call("search_address", M.createObjectNode().put("query", " 서울  가로 1 "), st);
        assertFalse(e.isError(), e.text());
        JsonNode j = M.readTree(e.text());
        assertEquals("서울 가로 1", j.get("검색어").asText());
        assertEquals("roadAddrPart1값", j.get("결과").get(0).get("도로명주소").asText());
        assertEquals("SNAPSHOT_MISS", tools.call("search_address", M.createObjectNode().put("query", "없는 곳"), st).errorCode());
    }
}
