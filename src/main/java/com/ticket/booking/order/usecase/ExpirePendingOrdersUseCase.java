package com.ticket.booking.order.usecase;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.ticket.booking.order.usecase.ExpireOrderUseCase.ExpiredOrder;
import com.ticket.booking.order.usecase.ExpireOrderUseCase.OrderExpirationFailedException;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;

/**
 * 만료 시각이 지난 PENDING 주문을 {@code EXPIRED}로 바꾸는 청소다. 주문 만료의 유일한 경로다(Redis 만료 알림은 쓰지 않는다).
 *
 * <p>{@code worker.order-expiration.fixed-delay}(기본 5초)마다 스케줄러가 부른다. {@code worker.enabled=false}면
 * {@code SchedulingConfig}가 스케줄러 전체를 끈다. 반환값은 스케줄러가 버리고 테스트가 쓴다.
 *
 * <p><b>모든 인스턴스가 함께 돈다.</b> 묶음마다 트랜잭션을 열어 다른 인스턴스가 잠그지 않은 만료 주문을 최대 {@value ExpireOrderUseCase#BATCH_SIZE}건 {@code FOR
 * UPDATE SKIP LOCKED}로 잡는다. 같은 주문을 두 번 처리하지 않고, 인스턴스 하나가 죽으면 DB가 롤백하며 잠금을 풀어 남은 인스턴스가 다음 조회에서 잡는다. 묶음이
 * {@value ExpireOrderUseCase#BATCH_SIZE}건보다 적으면 더 잡을 주문이 없으므로 빈 조회 없이 순회를 끝낸다.
 *
 * <p><b>묶음이 실패하면 같은 범위를 한 건씩 다시 처리한다.</b> 묶음은 어느 주문 때문에 실패했는지 모르므로, 같은 커서에서 {@link ExpireOrderUseCase#expireNext}를 최대
 * {@value ExpireOrderUseCase#BATCH_SIZE}번 불러 실패한 주문만 id 커서로 지나간 뒤 묶음으로 돌아간다. 실패한 주문은 PENDING으로 남아 다음 순회에서 다시 시도된다. 한 건
 * 처리에서도 id를 모르는 실패(DB 연결 등)가 나면 이번 순회를 멈춘다.
 *
 * <p>순회당 상한은 두지 않는다. 묶음마다 커밋해 인스턴스마다 메모리에는 주문 최대 {@value ExpireOrderUseCase#BATCH_SIZE}건, DB 연결은 하나만 쓴다.
 *
 * <p>지표: {@code booking.order.expiration.delay}는 만료 시각 뒤 몇 초 만에 순회가 그 주문을 잡았는지다(청소 주기가 충분한지 본다).
 * {@code booking.order.expiration.failures}는 다음 순회로 미룬 건수다. 임계값은 부하 측정 뒤에 정한다(스케일 아웃 결정 D2-2).
 */
@Slf4j
@Service
public class ExpirePendingOrdersUseCase {
    private final ExpireOrderUseCase expireOrderUseCase;
    private final Clock clock;
    private final Timer delay;
    private final Counter failures;

    public ExpirePendingOrdersUseCase(
            final ExpireOrderUseCase expireOrderUseCase, final Clock clock, final MeterRegistry meterRegistry) {
        this.expireOrderUseCase = expireOrderUseCase;
        this.clock = clock;
        this.delay = Timer.builder("booking.order.expiration.delay")
                .description("주문 만료 시각 뒤 청소가 그 주문을 잡기까지 걸린 시간")
                .register(meterRegistry);
        this.failures = Counter.builder("booking.order.expiration.failures")
                .description("주문 만료 청소에서 실패해 다음 순회로 미룬 건수")
                .register(meterRegistry);
    }

    /**
     * @param processedCount 이번 순회에서 만료시킨 건수
     * @param failedCount 이번 순회에서 실패해 다음 순회로 미룬 건수
     */
    public record Output(int processedCount, int failedCount) {}

    @Scheduled(fixedDelayString = "${worker.order-expiration.fixed-delay:5000}")
    public Output execute() {
        final Round round = new Round(LocalDateTime.now(clock));
        boolean more = true;
        while (more) {
            more = round.nextBatch();
        }
        if (round.failed > 0) {
            log.warn(
                    "주문 만료 순회에서 일부가 실패해 다음 순회로 미룹니다. processedCount={}, failedCount={}", round.processed, round.failed);
        }
        return new Output(round.processed, round.failed);
    }

    /** 순회 하나의 커서와 건수다. */
    private final class Round {
        private final LocalDateTime now;
        private long cursor;
        private int processed;
        private int failed;

        private Round(final LocalDateTime now) {
            this.now = now;
        }

        /** 묶음 하나를 처리하고, 이번 순회에 더 잡을 주문이 있을 수 있으면 true다. */
        private boolean nextBatch() {
            final List<ExpiredOrder> batch;
            try {
                batch = expireOrderUseCase.expireBatch(now, cursor);
            } catch (final RuntimeException e) {
                log.warn("주문 만료 묶음이 실패해 한 건씩 다시 처리합니다. cursor={}", cursor, e);
                return oneByOne();
            }
            batch.forEach(this::record);
            return batch.size() == ExpireOrderUseCase.BATCH_SIZE;
        }

        /** 묶음과 같은 범위를 한 건씩 처리한다. 끝까지 처리해 더 없으면 false, 범위를 다 돌았으면 묶음으로 돌아가도록 true다. */
        private boolean oneByOne() {
            for (int i = 0; i < ExpireOrderUseCase.BATCH_SIZE; i++) {
                final Optional<ExpiredOrder> expired;
                try {
                    expired = expireOrderUseCase.expireNext(now, cursor);
                } catch (final OrderExpirationFailedException e) {
                    log.error("주문 만료 처리 실패: orderId={}", e.orderId(), e);
                    cursor = e.orderId();
                    fail();
                    continue;
                } catch (final RuntimeException e) {
                    log.error("주문 만료 순회를 멈춥니다. cursor={}", cursor, e);
                    fail();
                    return false;
                }
                if (expired.isEmpty()) {
                    return false;
                }
                record(expired.get());
            }
            return true;
        }

        private void record(final ExpiredOrder expired) {
            cursor = expired.orderId();
            delay.record(Duration.between(expired.expiresAt(), now));
            processed++;
        }

        private void fail() {
            failed++;
            failures.increment();
        }
    }
}
