package com.ticket.bootstrap.venue;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.interceptor.TransactionAttribute;
import org.springframework.transaction.interceptor.TransactionAttributeSource;

import com.ticket.bootstrap.support.BookingE2ETestSupport;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSeatLookupApi;

/**
 * venue 공개 계약의 use case가 선언한 <b>읽기 전용 트랜잭션</b>이 실제 컨텍스트에서 적용되는지 확인한다. 단위 테스트는 클래스를 직접 생성하므로 잡지 못한다 —
 * Spring 자신에게 물어본다.
 */
@SuppressWarnings("NonAsciiCharacters")
class VenuePublicApiWiringTest extends BookingE2ETestSupport {
    @Autowired
    private ApplicationContext context;

    @Test
    void venue_조회는_읽기_전용_트랜잭션_안에서_끝난다() throws Exception {
        assertThat(readOnlyOf(VenueLookupApi.class, "getSummaries", Set.class)).isTrue();
        assertThat(readOnlyOf(VenueSeatLookupApi.class, "findAllSeatLayouts", long.class))
                .isTrue();
    }

    private boolean readOnlyOf(final Class<?> contract, final String methodName, final Class<?>... parameterTypes)
            throws NoSuchMethodException {
        final Class<?> target = AopUtils.getTargetClass(context.getBean(contract));
        final Method method = target.getMethod(methodName, parameterTypes);
        final TransactionAttribute attribute =
                context.getBean(TransactionAttributeSource.class).getTransactionAttribute(method, target);
        assertThat(attribute)
                .as("%s.%s의 트랜잭션 attribute", target.getSimpleName(), methodName)
                .isNotNull();
        return attribute.isReadOnly();
    }
}
