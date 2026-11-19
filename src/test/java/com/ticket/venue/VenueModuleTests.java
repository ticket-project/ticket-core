package com.ticket.venue;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.interceptor.TransactionAttribute;
import org.springframework.transaction.interceptor.TransactionAttributeSource;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.ticket.testsupport.persistence.MigratedSchema;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSeatLookupApi;

/**
 * {@code verifyAutomatically = false}: 전체 애플리케이션 구조 검증은 {@code com.ticket.ModularityTests}가 전담한다(다른 module 테스트와 같은 이유).
 *
 * <p>STANDALONE bootstrap mode는 {@code com.ticket.venue} package tree만 component-scan한다. {@code shared}는
 * {@code @Modulith(sharedModules = "shared")} 덕에 이 테스트에도 포함되므로 {@code com.ticket.shared.config}의
 * {@code JPAQueryFactory} bean도 함께 등록되지만, wiring smoke test라 실제 DB 접근이 필요 없어 {@code @MockitoBean}으로 대체한다. venue는 업무
 * module을 하나도 참조하지 않는 leaf(payment와 같은 형태)라 다른 module의 공개 계약을 mock할 필요가 없다.
 */
@MigratedSchema
@ApplicationModuleTest(verifyAutomatically = false)
@SuppressWarnings("NonAsciiCharacters")
class VenueModuleTests {
    @MockitoBean
    private RedissonClient redissonClient;

    @MockitoBean
    private JPAQueryFactory jpaQueryFactory;

    @Autowired
    private ApplicationContext context;

    @Test
    void bootstraps() {}

    /** 공개 계약 구현이 선언한 읽기 전용 트랜잭션이 실제 컨텍스트에서 적용되는지 Spring에 물어본다. 단위 테스트는 클래스를 직접 만들어 잡지 못한다. */
    @Test
    void venue_조회는_읽기_전용_트랜잭션_안에서_끝난다() throws NoSuchMethodException {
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
