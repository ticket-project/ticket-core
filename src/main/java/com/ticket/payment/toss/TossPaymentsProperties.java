package com.ticket.payment.toss;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 토스페이먼츠 인증 설정이다. 키는 결제창용 API 개별 연동 시크릿 키({@code test_sk_}/{@code live_sk_})다.
 *
 * <p>비어 있어도 기동한다. 결제를 쓰지 않는 환경(부하 측정 등)에 키를 강제하지 않기 위해서다. 비어 있으면 토스가 승인을 401로 거절하고 결제는 실패로 끝난다.
 */
@ConfigurationProperties(prefix = "payment.toss")
public record TossPaymentsProperties(String secretKey) {}
