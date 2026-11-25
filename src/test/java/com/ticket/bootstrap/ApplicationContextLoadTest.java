package com.ticket.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.usecase.CreateOrderUseCase;
import com.ticket.bootstrap.support.BookingE2ETestSupport;

import tools.jackson.databind.JsonNode;

/**
 * 실행 모듈이 전체 컨텍스트를 실제로 조립하는지 확인한다.
 *
 * <p>단위 테스트는 각 클래스를 직접 생성하므로 빈 연결이 깨져도 통과한다. 모듈 사이로 빈을 옮기는 변경에서 기동 실패를 잡아내려면 컨텍스트를 한 번은 통째로 띄워봐야 한다.
 *
 * <p>기동 설정은 {@link BookingE2ETestSupport}가 상속하는 {@code CoreApplicationTestSupport}가 소유한다. 예매 E2E 테스트와 같은 베이스를 써야 Spring
 * 컨텍스트가 하나로 재사용된다.
 */
@SuppressWarnings("NonAsciiCharacters")
class ApplicationContextLoadTest extends BookingE2ETestSupport {
    @Autowired
    private ApplicationContext context;

    @Test
    void 실행_모듈이_예매_핵심_빈을_한_컨텍스트로_조립한다() {
        assertThat(context.getBean(CreateOrderUseCase.class)).isNotNull();
        assertThat(context.getBean(OrderRepository.class)).isNotNull();
        // 아래 둘은 package-private이라 타입으로 참조할 수 없다. component scan이 붙이는 기본 bean 이름으로 찾는다.
        assertThat(context.containsBean("bookingEventListeners")).isTrue();
        assertThat(context.containsBean("eventPublicationMaintenance")).isTrue();
    }

    @Test
    void API_문서를_OpenAPI_JSON으로_제공한다() {
        final ResponseEntity<JsonNode> response = restTemplate.getForEntity("/api/api-docs", JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("openapi").asString()).startsWith("3.");
        assertThat(response.getBody().path("paths").has("/api/v1/orders")).isTrue();
    }
}
