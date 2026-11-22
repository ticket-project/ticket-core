package com.ticket.payment.toss;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/** 토스페이먼츠 HTTP 클라이언트({@link TossPaymentsApi})를 등록한다. base-url·timeout은 {@code spring.http.serviceclient.toss}가 정한다. */
@Configuration
@ImportHttpServices(group = "toss", types = TossPaymentsApi.class)
class TossPaymentsConfig {}
