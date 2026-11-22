package com.ticket.payment.endpoint;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.jspecify.annotations.Nullable;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 토스 결제창이 successUrl로 돌려준 값을 그대로 담는다. 토스의 {@code orderId}가 우리 {@code orderKey}다. Jackson이 바인딩한 뒤 Bean Validation이 검사하므로
 * 컴포넌트는 바인딩 직후 null일 수 있다.
 */
@Schema(description = "결제 승인 요청")
public record ConfirmPaymentRequest(
        @NotBlank(message = "orderKey는 비어 있을 수 없습니다.")
        @Schema(description = "주문 키(토스 orderId)", example = "ORDER-3f24c6bc355148f6bf941f0b2f2a6c2b")
        @Nullable
        String orderKey,

        @NotBlank(message = "paymentKey는 비어 있을 수 없습니다.") @Schema(description = "토스 결제 번호(paymentKey)") @Nullable
        String paymentKey,

        @NotNull(message = "amount는 null일 수 없습니다.")
        @Positive(message = "amount는 양수여야 합니다.")
        @Schema(description = "결제창에 넘긴 금액(원). 서버 주문 금액과 같아야 한다", example = "120000")
        @Nullable
        Long amount) {}
