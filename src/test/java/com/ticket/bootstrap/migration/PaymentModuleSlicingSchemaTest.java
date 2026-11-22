package com.ticket.bootstrap.migration;

import static com.ticket.bootstrap.migration.ModulithFlywayTestSupport.inTransaction;
import static com.ticket.bootstrap.migration.ModulithFlywayTestSupport.persistAudited;
import static com.ticket.bootstrap.migration.ModulithFlywayTestSupport.withValidatedModuleSchema;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;

import com.ticket.payment.domain.Payment;
import com.ticket.testsupport.PostgreSqlTestDatabase;

/**
 * {@code payment} module이 {@code __root} + 자신의 migration만으로(booking 등 다른 module의 migration 없이) {@link Payment} 매핑과 실제로
 * 맞는 schema를 만들고, {@code payment_key}/{@code (order_id, attempt_no)}/ {@code provider_payment_key} unique 제약과
 * {@code amount >= 0} CHECK 제약이 실제로 동작하는지 검증한다. 뼈대는 {@link ModulithFlywayTestSupport#withValidatedModuleSchema}다.
 */
class PaymentModuleSlicingSchemaTest {
    @Test
    void root_and_payment_migrations_alone_produce_a_schema_the_payment_mapping_can_use() {
        withValidatedModuleSchema(
                PostgreSqlTestDatabase.newSchemaUrl("payment_slice"),
                "payment",
                session -> {
                    final LocalDateTime now = LocalDateTime.now();
                    // 같은 Order(orderId=1)에 대해 첫 결제 시도가 실패해도, 다른 attemptNo로 다시 결제를
                    // 시도할 수 있다(Order 1 : 0..N Payment, ADR 0005).
                    final Payment firstAttempt =
                            Payment.request(1L, "payment-key-1", 1, "TOSS", "toss-key-1", BigDecimal.TEN, now);
                    persistAudited(session, firstAttempt);
                    firstAttempt.fail("PG_DECLINED", "한도 초과", now.plusMinutes(1));
                    inTransaction(session, () -> session.merge(firstAttempt));

                    final Payment secondAttempt =
                            Payment.request(1L, "payment-key-2", 2, "TOSS", "toss-key-2", BigDecimal.TEN, now);
                    persistAudited(session, secondAttempt);

                    session.clear();
                    final List<Payment> paymentsForOrder = session.createQuery(
                                    "from Payment where orderId = :orderId order by attemptNo", Payment.class)
                            .setParameter("orderId", 1L)
                            .list();
                    assertThat(paymentsForOrder).hasSize(2);
                    assertThat(paymentsForOrder.get(0).getStatus().name()).isEqualTo("FAILED");
                    assertThat(paymentsForOrder.get(1).getStatus().name()).isEqualTo("READY");
                    assertThat(paymentsForOrder.get(1).getMethod())
                            .as("결제 수단은 승인 전에 비어 있다(payment V2)")
                            .isNull();
                    // payment_key 중복은 unique 제약 위반이다.
                    final Payment duplicatePaymentKey =
                            Payment.request(2L, "payment-key-1", 1, "TOSS", "toss-key-3", BigDecimal.ONE, now);
                    assertThatThrownBy(() -> persistAudited(session, duplicatePaymentKey))
                            .isInstanceOf(ConstraintViolationException.class);
                    // 같은 Order의 같은 attemptNo 중복은 unique 제약 위반이다.
                    final Payment duplicateOrderAttempt =
                            Payment.request(1L, "payment-key-3", 1, "TOSS", "toss-key-4", BigDecimal.ONE, now);
                    assertThatThrownBy(() -> persistAudited(session, duplicateOrderAttempt))
                            .isInstanceOf(ConstraintViolationException.class);
                    // 같은 토스 결제 번호의 중복 확정 요청은 unique 제약 위반이다(ADR 0025).
                    final Payment duplicateProviderKey =
                            Payment.request(3L, "payment-key-4", 1, "TOSS", "toss-key-2", BigDecimal.ONE, now);
                    assertThatThrownBy(() -> persistAudited(session, duplicateProviderKey))
                            .isInstanceOf(ConstraintViolationException.class);
                    // 토스 paymentKey는 최대 200자다(payment V2).
                    final Payment longProviderKey =
                            Payment.request(5L, "payment-key-6", 1, "TOSS", "k".repeat(200), BigDecimal.ONE, now);
                    persistAudited(session, longProviderKey);
                    // amount < 0은 CHECK 제약 위반이다.
                    final Payment negativeAmount =
                            Payment.request(4L, "payment-key-5", 1, "TOSS", "toss-key-5", BigDecimal.valueOf(-1), now);
                    assertThatThrownBy(() -> persistAudited(session, negativeAmount))
                            .isInstanceOf(ConstraintViolationException.class);
                },
                Payment.class);
    }
}
