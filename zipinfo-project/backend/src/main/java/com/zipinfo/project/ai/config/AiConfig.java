package com.zipinfo.project.ai.config;

import com.zipinfo.project.ai.model.mapper.AiMapper;
import com.zipinfo.project.ai.model.service.AiService;
import com.zipinfo.project.ai.model.service.AiSettings;
import com.zipinfo.project.ai.model.service.DayCounts;
import com.zipinfo.project.ai.model.service.WorkerClient;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * AI 비교의 빈(7-1d 설계 b판 9절). 설정은 application.properties에 넣지 않고 기본값과 환경 변수로 읽는다
 * ({@code AI_ENABLED} → {@code ai.enabled}, {@code AI_WORKER_TOKEN} → {@code ai.worker.token}).
 * <ul>
 * <li>설정은 모두 글로 받아 {@link AiSettings}가 푼다. 스프링이 boolean·int로 바꾸다 실패하면 사이트 전체가 켜지지 않기 때문이다.</li>
 * <li>ObjectMapper는 빈으로 내놓지 않는다(내놓으면 사이트 전체 JSON이 바뀐다).</li>
 * </ul>
 */
@Configuration
public class AiConfig {
    private static final Logger log = LoggerFactory.getLogger(AiService.class);

    @Bean
    public AiService aiService(AiMapper mapper, @Value("${ai.enabled:false}") String enabled,
            @Value("${ai.worker.url:http://127.0.0.1:8701}") String url, @Value("${ai.worker.token:}") String token,
            @Value("${ai.daily-per-member:10}") String perMember) {
        AiSettings s = AiSettings.read(enabled, url, token, perMember);
        s.warnings().forEach(log::warn);
        WorkerClient worker = new WorkerClient(s.url(), s.token(), WorkerClient.CONNECT, WorkerClient.TIMEOUT);
        return new AiService(s.enabled(), s.token(), mapper::selectStockForAi, worker, new DayCounts(Clock.systemUTC(), s.perMember()), log::info);
    }
}
