/**
 * Payment BC. Order에 대한 결제 시도의 생명주기와 PG(토스페이먼츠) 연동을 소유한다.
 *
 * <p>결제 승인은 booking 공개 계약({@code booking :: api})으로 주문·좌석 확정에 잇는다(ADR 0025). booking은 payment를 모른다.
 */
@NullMarked
@org.springframework.modulith.ApplicationModule(
        displayName = "Payment",
        allowedDependencies = {
            "booking :: api",
            "member :: api",
            "shared :: exception",
            "shared :: jpa",
            "shared :: web"
        })
package com.ticket.payment;

import org.jspecify.annotations.NullMarked;
