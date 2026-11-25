package com.ticket.shared.config;

import org.springframework.boot.task.ThreadPoolTaskExecutorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * {@code @Async}(이벤트 후처리 {@code @ApplicationModuleListener} 포함)가 쓰는 executor다.
 *
 * <p>Spring Boot는 사용자가 만든 {@code Executor} 빈이 하나라도 있으면 기본 {@code applicationTaskExecutor}를 만들지 않는다(Spring Boot 문서 "Task
 * Execution and Scheduling"). 좌석 알림 relay가 executor 빈 둘을 두므로, 이 빈이 없으면 {@code @Async}가 작업마다 새 스레드를 만드는
 * {@code SimpleAsyncTaskExecutor}로 가서 스레드 수에 상한이 없고 종료 대기({@code spring.task.execution.shutdown})도 적용되지 않는다. 기본
 * executor가 여럿일 때 {@code @Async}는 이름이 {@code taskExecutor}인 빈을 고른다.
 *
 * <p>Boot의 {@link ThreadPoolTaskExecutorBuilder}로 만들어 {@code spring.task.execution.*}(스레드 수·대기열·종료 대기)이 그대로 적용된다.
 */
@Configuration(proxyBeanMethods = false)
class AsyncTaskExecutorConfig {
    @Bean(name = "taskExecutor")
    ThreadPoolTaskExecutor taskExecutor(final ThreadPoolTaskExecutorBuilder builder) {
        return builder.build();
    }
}
