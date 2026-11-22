package com.ticket.payment.exception;

import com.ticket.shared.exception.ErrorCode;

/**
 * payment module이 소유하는 오류 코드다(E9xxx). 코드 값은 외부 계약이라 재번호하지 않는다.
 *
 * <p>FE는 코드로 화면을 고른다. E9004는 카드사 거절처럼 사용자가 다른 수단으로 다시 결제할 수 있는 실패, E9005는 돈을 돌려준 실패, E9006은 결과를 아직 모르는 상태다.
 */
public enum PaymentErrorCode implements ErrorCode {
    // 주문이 없는 것과 남의 주문을 구분하지 않는다 — 남의 주문 존재를 응답에 흘리지 않는다.
    E9000("본인 주문만 결제할 수 있습니다."),
    E9001("결제 대기 중인 주문이 아닙니다. 결제 기한이 지났거나 이미 처리된 주문입니다."),
    E9002("결제 금액이 주문 금액과 다릅니다."),
    E9003("이미 처리 중인 결제가 있습니다. 잠시 후 주문 상태를 확인해 주세요."),
    E9004("결제가 승인되지 않았습니다."),
    E9005("결제 기한이 지나 결제를 취소했습니다. 결제한 금액은 환불됩니다."),
    E9006("결제 결과를 확인하고 있습니다. 잠시 후 주문 상태를 확인해 주세요.");

    private final String message;

    PaymentErrorCode(final String message) {
        this.message = message;
    }

    /** 응답 {@code error.message}로 나가는 공개 문구다. */
    public String getMessage() {
        return message;
    }
}
