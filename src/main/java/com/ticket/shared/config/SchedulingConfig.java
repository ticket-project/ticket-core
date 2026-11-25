package com.ticket.shared.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * background worker(스케줄러)를 활성화한다.
 *
 * <p>{@code worker.enabled=false}면 이 설정이 등록되지 않아 어떤 {@code @Scheduled} 트리거도 실행되지 않는다. API만 제공하는 인스턴스를 같은 실행 모듈로 띄울 때
 * 쓴다.
 *
 * <p><b>왜 스케줄러를 직접 등록하나.</b> WebSocket 브로커 설정이 {@code messageBrokerTaskScheduler}(스레드 수 = CPU 수, SockJS 하트비트도 쓴다)를
 * {@code TaskScheduler} 빈으로 등록해, Boot의 기본 스케줄러가 물러나고 {@code @Scheduled} 작업이 그 스케줄러를 같이 썼다. 주기 작업이 느려지면 하트비트가 밀리고,
 * {@code spring.task.scheduling.*} 설정도 적용되지 않았다. 그래서 {@code TaskScheduler} 빈이 여럿이면 {@code @Scheduled}가 이름으로 고르는
 * {@code taskScheduler} 빈을 Boot의 빌더로 만들어 {@code spring.task.scheduling.*}가 적용되게 한다.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "worker", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
    @Bean
    ThreadPoolTaskScheduler taskScheduler(final ThreadPoolTaskSchedulerBuilder builder) {
        return builder.build();
    }
}
