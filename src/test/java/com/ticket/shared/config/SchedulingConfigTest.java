package com.ticket.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@SuppressWarnings("NonAsciiCharacters")
class SchedulingConfigTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(SchedulingConfig.class);

    @Test
    void worker_설정이_없으면_스케줄러를_활성화한다() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(SchedulingConfig.class));
    }

    @Test
    void worker_enabled가_true면_스케줄러를_활성화한다() {
        contextRunner
                .withPropertyValues("worker.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(SchedulingConfig.class));
    }

    @Test
    void worker_enabled가_false면_어떤_scheduled_트리거도_등록되지_않는다() {
        contextRunner.withPropertyValues("worker.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(SchedulingConfig.class);
            assertThat(context)
                    .doesNotHaveBean("org.springframework.context.annotation.internalScheduledAnnotationProcessor");
            assertThat(context).doesNotHaveBean("taskScheduler");
        });
    }

    @Test
    void 주기_작업은_WebSocket_브로커_스케줄러가_있어도_전용_스케줄러에서_돈다() {
        contextRunner
                .withUserConfiguration(BrokerSchedulerConfig.class, ScheduledJobConfig.class)
                .withPropertyValues("spring.task.scheduling.pool.size=3")
                .run(context -> {
                    final ThreadPoolTaskScheduler scheduler =
                            context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                    assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize())
                            .isEqualTo(3);
                    assertThat(scheduler.getThreadNamePrefix()).isEqualTo("scheduling-");

                    final String thread =
                            context.getBean(ScheduledJob.class).ranOn.get(5, TimeUnit.SECONDS);
                    assertThat(thread).startsWith("scheduling-");
                });
    }

    /** {@code @EnableWebSocketMessageBroker}가 등록하는 브로커 스케줄러를 대신한다. */
    @Configuration(proxyBeanMethods = false)
    static class BrokerSchedulerConfig {
        @Bean
        ThreadPoolTaskScheduler messageBrokerTaskScheduler() {
            final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
            scheduler.setThreadNamePrefix("MessageBroker-");
            return scheduler;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ScheduledJobConfig {
        @Bean
        ScheduledJob scheduledJob() {
            return new ScheduledJob();
        }
    }

    static class ScheduledJob {
        final CompletableFuture<String> ranOn = new CompletableFuture<>();

        @Scheduled(fixedDelay = 10)
        void run() {
            ranOn.complete(Thread.currentThread().getName());
        }
    }
}
