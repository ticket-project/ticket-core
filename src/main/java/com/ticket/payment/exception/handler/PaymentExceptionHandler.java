package com.ticket.payment.exception.handler;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.ticket.payment.exception.PaymentErrorCode;
import com.ticket.payment.exception.PaymentException;
import com.ticket.shared.web.ApiResponse;

import lombok.extern.slf4j.Slf4j;

/** payment 오류를 응답으로 옮긴다. 자기 module 예외만 잡는다({@code ExceptionHandlerScopeTest}). */
@Slf4j
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PaymentExceptionHandler {
    @ExceptionHandler(PaymentException.class)
    public ResponseEntity<ApiResponse<Object>> handlePaymentException(final PaymentException exception) {
        log.info("payment.rejected: code={}", exception.getErrorCode().getCode());

        return ResponseEntity.status(statusOf(exception.getErrorCode()))
                .body(ApiResponse.error(
                        exception.getErrorCode().getCode(), exception.getMessage(), exception.getData()));
    }

    static HttpStatus statusOf(final PaymentErrorCode errorCode) {
        return switch (errorCode) {
            case E9000 -> HttpStatus.FORBIDDEN;
            case E9002, E9004 -> HttpStatus.BAD_REQUEST;
            case E9001, E9003, E9005 -> HttpStatus.CONFLICT;
            // PG 결과를 모른다. 요청이 잘못된 것도 서버 고장도 아니라 바깥 시스템 응답을 못 받은 것이다.
            case E9006 -> HttpStatus.BAD_GATEWAY;
        };
    }
}
