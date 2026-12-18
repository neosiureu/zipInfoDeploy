package com.zipinfo.project.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.project.ai.config.AiConfig;
import com.zipinfo.project.ai.controller.AiController;
import com.zipinfo.project.ai.model.dto.AiStockRow;
import com.zipinfo.project.ai.model.mapper.AiMapper;
import com.zipinfo.project.ai.model.service.AiReply;
import com.zipinfo.project.ai.model.service.AiService;
import com.zipinfo.project.ai.model.service.DayCounts;
import com.zipinfo.project.ai.model.service.WorkerClient;
import com.zipinfo.project.member.model.dto.Member;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.reflection.MetaClass;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 시험 D1-12(7-1d 설계 b판 10절): 꺼져 있어도 켤 때 읽히는 껍데기. PC에서만 돈다(스프링·MyBatis가 있어야 한다).
 * 부트 문맥과 DB는 띄우지 않는다.
 */
class AiShellTest {
    static final ObjectMapper M = new ObjectMapper();
    static final String JOB = "0f8fad5b-d9cb-469f-a165-70867728950e";
    static final String BODY = "{\"stockNo\":1,\"type\":\"T1\",\"months\":null}";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    /** 결과 칸 이름(열 이름) → AiStockRow 칸. SELECT의 차례 그대로다. */
    static Map<String, String> columns() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("STOCK_NAME", "stockName");
        m.put("STOCK_ADDRESS", "stockAddress");
        m.put("STOCK_FORM", "stockForm");
        m.put("STOCK_TYPE", "stockType");
        m.put("STOCK_SELL_PRICE", "stockSellPrice");
        m.put("STOCK_FEE_MONTH", "stockFeeMonth");
        m.put("EXCLUSIVE_AREA", "exclusiveArea");
        m.put("CURRENT_FLOOR", "currentFloor");
        m.put("USE_APPROVAL_DATE", "useApprovalDate");
        m.put("SELL_YN", "sellYn");
        return m;
    }

    /** SELECT 목록의 결과 칸 이름: 괄호 밖의 쉼표로 나누고, 각 칸의 마지막 낱말(별칭이나 열 이름)이다. */
    static List<String> selectLabels(String sql) {
        String upper = sql.toUpperCase(Locale.ROOT);
        String list = sql.substring(upper.indexOf("SELECT") + "SELECT".length(), upper.indexOf("FROM"));
        List<String> items = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (char ch : list.toCharArray()) {
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
            }
            if (ch == ',' && depth == 0) {
                items.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        items.add(cur.toString().trim());
        List<String> labels = new ArrayList<>();
        for (String item : items) {
            String[] words = item.split("\\s+");
            labels.add(words[words.length - 1]);
        }
        return labels;
    }

    // ---- D1-12a: 매퍼 XML ----

    @Test
    void d12aMapperXmlLoadsWithTheOthers() throws Exception {
        PathMatchingResourcePatternResolver res = new PathMatchingResourcePatternResolver();
        SqlSessionFactoryBean bean = new SqlSessionFactoryBean();
        bean.setDataSource(new DriverManagerDataSource("jdbc:none:ai-shell-test")); // DB에 붙지 않는다(databaseIdProvider 없음)
        bean.setMapperLocations(res.getResources("classpath:/mappers/**.xml")); // DBConfig와 같은 넷
        bean.setTypeAliasesPackage("com.zipinfo.project.member.model.dto");
        bean.setConfigLocation(res.getResource("classpath:mybatis-config.xml"));
        SqlSessionFactory factory = bean.getObject();
        org.apache.ibatis.session.Configuration c = factory.getConfiguration();
        int mappers = res.getResources("classpath:/mappers/**.xml").length;
        MappedStatement ms = c.getMappedStatement("com.zipinfo.project.ai.model.mapper.AiMapper.selectStockForAi");
        assertEquals(SqlCommandType.SELECT, ms.getSqlCommandType());
        assertEquals(1, ms.getResultMaps().size());
        assertEquals(AiStockRow.class, ms.getResultMaps().get(0).getType());
        assertTrue(c.hasMapper(AiMapper.class), "XML의 namespace가 AiMapper에 묶인다");
        assertTrue(c.isMapUnderscoreToCamelCase());
        Map<String, String> want = columns();
        String sql = ms.getBoundSql(1).getSql();
        assertEquals(new ArrayList<>(want.keySet()), selectLabels(sql), "SELECT의 결과 칸 이름과 차례");
        assertTrue(sql.contains("STOCK_INFO") && sql.contains("STOCK_NO = ?"), "표와 조건");
        // 결과 칸 → 칸: MyBatis 자동 묶기가 쓰는 길(밑줄을 빼고 대소문자 없이 찾기) 그대로
        MetaClass meta = MetaClass.forClass(AiStockRow.class, c.getReflectorFactory());
        for (Map.Entry<String, String> e : want.entrySet()) {
            assertEquals(e.getValue(), meta.findProperty(e.getKey(), true), e.getKey());
            assertTrue(meta.hasSetter(e.getValue()), e.getValue());
            assertEquals(String.class, meta.getSetterType(e.getValue()), e.getValue());
        }
        assertEquals(new HashSet<>(want.values()), new HashSet<>(Arrays.asList(meta.getSetterNames())), "AiStockRow의 칸은 이 열뿐이다");
        System.out.println("D1-12a 매퍼: 매퍼 XML " + mappers + "개를 DBConfig처럼 읽음, selectStockForAi는 SELECT이고 결과 꼴 AiStockRow, "
                + "결과 칸 " + want.size() + "개가 차례대로 칸에 묶임");
    }

    // ---- D1-12b: 주소와 로그인 회원 ----

    static MockMvc mvc(AiService s) {
        return MockMvcBuilders.standaloneSetup(new AiController(s)).setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
    }

    static MockHttpServletResponse call(MockMvc mvc, RequestBuilder r) throws Exception {
        return mvc.perform(r).andReturn().getResponse();
    }

    static JsonNode json(MockHttpServletResponse r) throws Exception {
        return M.readTree(r.getContentAsString(StandardCharsets.UTF_8));
    }

    static void login(Object principal) {
        Authentication a = new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(a);
    }

    @Test
    void d12bControllerPathsAndPrincipal() throws Exception {
        AiService off = new AiService(false, "", n -> null, new WorkerClient("http://127.0.0.1:9", "", WorkerClient.CONNECT, WorkerClient.TIMEOUT),
                new DayCounts(Clock.systemUTC(), 10), s -> {
                });
        MockMvc mvc = mvc(off);
        RequestBuilder postIt = post("/api/ai/price-compare").contentType(MediaType.APPLICATION_JSON).content(BODY);
        RequestBuilder getIt = get("/api/ai/price-compare/{job}", JOB);
        // 로그인 없음, 익명, 관리자 쪽 Member(꼴이 다른 principal): 모두 401
        List<Runnable> nobody = List.of(SecurityContextHolder::clearContext,
                () -> SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                        List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS")))),
                () -> login(new com.zipinfo.project.admin.model.dto.Member()));
        for (Runnable who : nobody) {
            who.run();
            for (RequestBuilder r : List.of(postIt, getIt)) {
                MockHttpServletResponse res = call(mvc, r);
                assertEquals(401, res.getStatus());
                assertEquals("unauthorized", json(res).get("status").textValue());
            }
        }
        // 로그인 없음이면 틀린 몸도 401(몸을 먼저 읽지 않는다)
        SecurityContextHolder.clearContext();
        assertEquals(401, call(mvc, post("/api/ai/price-compare").contentType(MediaType.APPLICATION_JSON).content("{틀린")).getStatus());
        // 회원(member.model.dto.Member): 꺼짐이라 200 refused DISABLED
        Member m = new Member();
        m.setMemberNo(7);
        login(m);
        for (RequestBuilder r : List.of(postIt, getIt)) {
            MockHttpServletResponse res = call(mvc, r);
            assertEquals(200, res.getStatus());
            assertNotNull(res.getContentType());
            assertTrue(res.getContentType().startsWith(MediaType.APPLICATION_JSON_VALUE), res.getContentType());
            JsonNode j = json(res);
            assertEquals("refused", j.get("status").textValue());
            assertEquals("DISABLED", j.get("kind").textValue());
            assertEquals(Set.of("status", "kind", "message"), names(j));
        }
        // 켠 몸통: 몸 글이 그대로 닿는다(몸 없음 400, 꼴 맞는 몸은 가짜 매퍼가 null이라 404. 일꾼은 부르지 않는다)
        String token = "0123456789abcdef";
        AiService on = new AiService(true, token, n -> null, new WorkerClient("http://127.0.0.1:9", token, WorkerClient.CONNECT, WorkerClient.TIMEOUT),
                new DayCounts(Clock.systemUTC(), 10), s -> {
                });
        MockMvc mvcOn = mvc(on);
        assertEquals(400, call(mvcOn, post("/api/ai/price-compare")).getStatus());
        assertEquals(400, call(mvcOn, post("/api/ai/price-compare").contentType(MediaType.APPLICATION_JSON).content("{틀린")).getStatus());
        assertEquals(404, call(mvcOn, postIt).getStatus());
        // 메서드가 틀리면 405
        assertEquals(405, call(mvc, put("/api/ai/price-compare").contentType(MediaType.APPLICATION_JSON).content(BODY)).getStatus());
        assertEquals(405, call(mvc, get("/api/ai/price-compare")).getStatus());
        System.out.println("D1-12b 주소: POST /api/ai/price-compare와 GET /api/ai/price-compare/{job}, 로그인 없음·익명·관리자 쪽 Member는 401, "
                + "회원은 200 DISABLED(application/json), 켜면 몸 글이 닿음(400·400·404), 틀린 메서드 405");
    }

    static Set<String> names(JsonNode n) {
        Set<String> s = new HashSet<>();
        n.fieldNames().forEachRemaining(s::add);
        return s;
    }

    // ---- D1-12c: 빈 ----

    /**
     * 부트처럼 짓되 켜지는 않은 문맥.
     * <ul>
     * <li>PropertySourcesPlaceholderConfigurer를 올린다. 없으면 맨 문맥은 풀리지 않는 {@code ${키}}를 그 글 그대로 넣지만,
     *     부트는 이것을 기본으로 두어 켤 때 실패한다. 기본값을 빠뜨린 @Value를 여기서도 잡으려는 것이다.</li>
     * <li>PC의 환경 변수·시스템 속성을 뺀다(AI_ENABLED 같은 것이 있어도 코드의 기본값만 본다).</li>
     * </ul>
     */
    static AnnotationConfigApplicationContext prepare(Map<String, Object> props) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        MutablePropertySources src = ctx.getEnvironment().getPropertySources();
        src.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        src.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        if (!props.isEmpty()) {
            src.addFirst(new MapPropertySource("ai-shell-test", props));
        }
        ctx.registerBean(PropertySourcesPlaceholderConfigurer.class);
        AiMapper fake = stockNo -> null;
        ctx.registerBean(AiMapper.class, () -> fake);
        ctx.register(AiConfig.class, AiController.class);
        return ctx;
    }

    static AnnotationConfigApplicationContext context(Map<String, Object> props) {
        AnnotationConfigApplicationContext ctx = prepare(props);
        ctx.refresh();
        return ctx;
    }

    /** 대조용: 기본값 없는 자리표시 하나. */
    static class NeedsMissing {
        final String v;

        NeedsMissing(@Value("${ai.shell.test.missing}") String v) {
            this.v = v;
        }
    }

    static String messages(Throwable e) {
        StringBuilder b = new StringBuilder();
        int seen = 0;
        for (Throwable x = e; x != null && seen < 32; x = x.getCause(), seen++) {
            b.append(x.getMessage()).append('\n');
        }
        return b.toString();
    }

    @Test
    void d12cConfigBuildsWithoutObjectMapper() {
        // 대조: 이 문맥은 부트처럼 기본값 없는 자리표시에서 켤 때 실패한다(그래서 아래가 서면 AiConfig의 @Value는 모두 기본값이 있다)
        AnnotationConfigApplicationContext strict = prepare(Map.of());
        strict.registerBean(NeedsMissing.class);
        BeansException fail = assertThrows(BeansException.class, strict::refresh);
        String why = messages(fail);
        assertTrue(why.contains("ai.shell.test.missing") && why.toLowerCase(Locale.ROOT).contains("placeholder"), why);
        strict.close();
        // 기본값: 꺼짐
        try (AnnotationConfigApplicationContext ctx = context(Map.of())) {
            assertEquals(1, ctx.getBeansOfType(AiService.class).size());
            assertNotNull(ctx.getBean(AiController.class));
            assertEquals(0, ctx.getBeanNamesForType(ObjectMapper.class).length, "ObjectMapper 빈을 내놓지 않는다");
            AiReply r = ctx.getBean(AiService.class).submit(7, BODY);
            assertEquals("DISABLED", r.body().get("kind"));
        }
        // 꼴이 틀린 설정: 문맥이 서고(사이트가 켜지고) AI 비교만 꺼진다
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("ai.enabled", "ture");
        bad.put("ai.daily-per-member", "열");
        bad.put("ai.worker.url", "x");
        bad.put("ai.worker.token", "a\nb");
        try (AnnotationConfigApplicationContext ctx = context(bad)) {
            assertEquals("DISABLED", ctx.getBean(AiService.class).submit(7, BODY).body().get("kind"));
        }
        // 켬과 토큰이 이어진다: 가짜 매퍼가 null을 주니 404(일꾼을 부르기 전)
        Map<String, Object> on = new LinkedHashMap<>();
        on.put("ai.enabled", "true");
        on.put("ai.worker.token", "0123456789abcdef");
        try (AnnotationConfigApplicationContext ctx = context(on)) {
            AiReply r = ctx.getBean(AiService.class).submit(7, BODY);
            assertEquals(404, r.status());
            assertEquals(0, ctx.getBeanNamesForType(ObjectMapper.class).length);
        }
        System.out.println("D1-12c 빈: 기본값 없는 자리표시는 켤 때 실패(부트처럼), AiConfig와 AiController가 서고 ObjectMapper 빈 0개, 기본은 DISABLED, "
                + "꼴 틀린 설정 넷에도 문맥이 서고 DISABLED, 켬과 토큰이 이어짐(404)");
    }
}
