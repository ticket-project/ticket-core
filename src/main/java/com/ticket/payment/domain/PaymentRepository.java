package com.ticket.payment.domain;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Payment(결제 시도) aggregate의 저장과 복원을 담당하는 도메인 Repository다. 구현은 Spring Data JPA가 만든다.
 *
 * <p>조회 실패는 {@link Optional}로 돌려주고, 그것을 어떤 오류로 볼지는 호출하는 유스케이스가 고른다. 예외를 던지는 {@code getXxx}/{@code requireXxx} 편의 메서드는
 * 두지 않고, {@code JpaRepository}에서 물려받은 {@code getReferenceById}도 쓰지 않는다.
 */
public interface PaymentRepository extends JpaRepository<Payment, Long> {
    Optional<Payment> findByPaymentKey(String paymentKey);

    List<Payment> findAllByOrderIdOrderByAttemptNoAsc(Long orderId);
}
