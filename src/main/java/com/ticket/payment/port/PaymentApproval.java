package com.ticket.payment.port;

import java.time.LocalDateTime;

import org.jspecify.annotations.Nullable;

/**
 * PG가 승인한 결과다.
 *
 * @param method PG가 알려 준 결제 수단("카드", "간편결제" 등)
 * @param approvedAt PG 승인 시각을 애플리케이션 시간대로 옮긴 값
 */
public record PaymentApproval(@Nullable String method, LocalDateTime approvedAt) {}
