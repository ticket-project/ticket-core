package com.ticket;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.modulith.Modulith;

/**
 * Ticket Core 실행 진입점이다.
 *
 * <p>단일 Spring Boot 애플리케이션으로 API와 background worker를 한 프로세스에서 함께 실행하며, worker는 {@code worker.enabled}로 끌 수 있다.
 *
 * <p>{@code sharedModules}에는 업무 의미가 없는 공통 기술 모듈 {@code shared}만 넣는다. 이 모듈의 공개 계약은
 * {@code shared.api}·{@code shared.web}·{@code shared.exception}·{@code shared.jpa}와 {@code shared.config}의
 * {@code CorsProperties}이고, 그 밖의 실행 설정은 {@code shared.config}에 둔다.
 *
 * <p>{@code sharedModules}는 shared를 모든 {@code @ApplicationModuleTest}에 포함시킨다. 따라서 공통 설정은 모듈별 기동 테스트에서도 동작해야 한다.
 *
 * <p>{@code @ConfigurationProperties} 타입은 {@code @ConfigurationPropertiesScan}이 모두 등록한다. 모듈마다
 * {@code @EnableConfigurationProperties}를 두지 않는다. 슬라이스·모듈 테스트가 그 타입을 따로 등록해야 하는 곳만 예외이고, 이유를 그 클래스에 적는다.
 */
@Modulith(sharedModules = "shared")
@ConfigurationPropertiesScan
public class TicketApplication {
    public static void main(String[] args) {
        SpringApplication.run(TicketApplication.class, args);
    }
}
