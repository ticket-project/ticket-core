/** booking이 다른 module에 여는 공개 계약이다. 지금은 payment가 결제 확정에 쓰는 주문 계약뿐이다(ADR 0025). */
@NullMarked
@org.springframework.modulith.NamedInterface("api")
package com.ticket.booking.api;

import org.jspecify.annotations.NullMarked;
