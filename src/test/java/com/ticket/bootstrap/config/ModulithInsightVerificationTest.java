package com.ticket.bootstrap.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.ticket.booking.OrderTerminated;
import com.ticket.bootstrap.support.BookingE2ETestSupport;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * runtime insight/actuator 가시성을 확인한다.
 *
 * <ul>
 *   <li><b>event publication metric이 등록된다</b>: 실제 도메인 이벤트({@link OrderTerminated})를 발행하면
 *       {@code module.events.published} 계열 counter가 {@link MeterRegistry}에 생긴다. 이름은 구현 세부사항이라 접두어만 검사한다.
 *   <li><b>{@code /actuator/modulith}는 열려 있지 않다</b>: {@code management.endpoints.web.exposure.include}(application.yml:
 *       {@code health,info,prometheus})에 없고 {@code ApiSecurityConfig}의 permitAll 목록에도 없어 인증 없이 호출하면 200이 아니다.
 * </ul>
 */
@SuppressWarnings("NonAsciiCharacters")
class ModulithInsightVerificationTest extends BookingE2ETestSupport {
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void 도메인_이벤트를_발행하면_event_publication_metric이_등록된다() {
        eventPublisher.publishEvent(new OrderTerminated(
                UUID.randomUUID(),
                OrderTerminated.SCHEMA_VERSION,
                999_999L,
                1L,
                "insight-verification-hold",
                Set.of(1L),
                "CANCELED",
                Instant.now()));

        assertThat(meterRegistry.getMeters())
                .as("module.events.published로 시작하는 counter가 최소 하나는 있어야 한다")
                .anyMatch(meter -> meter.getId().getName().startsWith("module.events.published"));
    }

    @Test
    void actuator_modulith는_인증_없이_접근할_수_없다() {
        final ResponseEntity<String> response = restTemplate.getForEntity("/actuator/modulith", String.class);

        assertThat(response.getStatusCode()).isNotEqualTo(HttpStatus.OK);
        assertThat(response.getStatusCode().is2xxSuccessful()).isFalse();
    }
}
