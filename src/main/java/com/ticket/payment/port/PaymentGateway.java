package com.ticket.payment.port;

/**
 * PG 결제 승인·취소 출력 계약이다(ADR 0025). DB 트랜잭션 밖에서 부른다 — PG 응답을 기다리는 동안 connection을 쥐지 않는다.
 *
 * <p>결과를 두 종류의 실패로 나눈다. 확정된 거절은 {@link PaymentRejectedException}, 성공인지 실패인지 모르면
 * {@link PaymentResultUnknownException}이다. 결과를 모르는 결제를 실패로 단정하면 실제로 돈이 빠진 고객이 표를 받지 못한다.
 */
public interface PaymentGateway {
    /**
     * 브라우저 인증을 마친 결제를 승인한다. 이 호출이 성공해야 돈이 빠진다.
     *
     * @param idempotencyKey 같은 시도를 다시 부를 때 PG가 첫 응답을 그대로 돌려주게 하는 키
     */
    PaymentApproval approve(String providerPaymentKey, String orderKey, long amount, String idempotencyKey);

    /** 승인된 결제를 전액 취소한다. 실패하면 {@link PaymentResultUnknownException}을 던진다. */
    void cancel(String providerPaymentKey, String reason, String idempotencyKey);
}
