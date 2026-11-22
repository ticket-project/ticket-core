package com.ticket.payment.endpoint;

import java.util.Objects;

import jakarta.validation.Valid;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.payment.usecase.ConfirmPaymentUseCase;
import com.ticket.shared.web.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
@Tag(name = "결제", description = "토스페이먼츠 결제 승인과 주문 확정 API")
public class PaymentController {
    private final ConfirmPaymentUseCase confirmPaymentUseCase;

    @Operation(summary = "결제 승인·주문 확정", description = """
            토스 결제창 인증이 끝나 successUrl로 돌아온 값(paymentKey, orderId, amount)으로 부릅니다.
            서버가 주문 금액·결제 기한을 확인한 뒤 토스 승인 API를 부르고, 승인되면 주문을 CONFIRMED로, 좌석을 판매 확정으로 바꿉니다.
            결제 기한을 넘겨 승인되면 결제를 취소하고 E9005를 돌려줍니다.
            """)
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "결제 승인·주문 확정 성공"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "400",
                description = "금액 불일치(E9002), 토스 결제 거절(E9004, error.data에 토스 코드·문구)"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "본인 주문이 아님(E9000)"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "409",
                description = "결제 대기 주문 아님(E9001), 처리 중인 결제 있음(E9003), 기한 초과로 결제 취소(E9005)"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "502",
                description = "토스 결과를 모름(E9006). 주문 상태 조회로 다시 확인한다")
    })
    @PostMapping("/confirm")
    public ApiResponse<ConfirmPaymentUseCase.Output> confirm(
            @RequestBody @Valid final ConfirmPaymentRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal final AuthenticatedMember member) {
        // @Valid가 null을 이미 400으로 거른 뒤에야 여기에 닿는다.
        final ConfirmPaymentUseCase.Input input = new ConfirmPaymentUseCase.Input(
                Objects.requireNonNull(request.orderKey(), "orderKey"),
                Objects.requireNonNull(request.paymentKey(), "paymentKey"),
                Objects.requireNonNull(request.amount(), "amount"),
                member.memberId());
        return ApiResponse.success(confirmPaymentUseCase.execute(input));
    }
}
