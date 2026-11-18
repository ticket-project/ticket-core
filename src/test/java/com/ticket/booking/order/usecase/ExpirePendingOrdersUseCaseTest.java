package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.booking.order.usecase.ExpireOrderUseCase.ExpiredOrder;
import com.ticket.booking.order.usecase.ExpireOrderUseCase.OrderExpirationFailedException;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class ExpirePendingOrdersUseCaseTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 15, 10, 0);

    @Mock
    private ExpireOrderUseCase expireOrderUseCase;

    private ExpirePendingOrdersUseCase useCase;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        final Clock clock = Clock.fixed(Instant.parse("2026-03-15T01:00:00Z"), ZoneId.of("Asia/Seoul"));
        meterRegistry = new SimpleMeterRegistry();
        useCase = new ExpirePendingOrdersUseCase(expireOrderUseCase, clock, meterRegistry);
    }

    @Test
    void 만료_대상이_없으면_바로_끝난다() {
        when(expireOrderUseCase.expireBatch(NOW, 0L)).thenReturn(List.of());

        assertThat(useCase.execute()).isEqualTo(new ExpirePendingOrdersUseCase.Output(0, 0));
    }

    /** 묶음이 상한보다 적으면 더 잡을 주문이 없으므로, 빈 결과를 확인하는 조회를 한 번 더 하지 않는다. */
    @Test
    void 묶음이_상한보다_적으면_빈_조회_없이_끝난다() {
        when(expireOrderUseCase.expireBatch(NOW, 0L)).thenReturn(List.of(expired(3L), expired(7L)));

        assertThat(useCase.execute()).isEqualTo(new ExpirePendingOrdersUseCase.Output(2, 0));
        assertThat(meterRegistry.get("booking.order.expiration.delay").timer().count())
                .isEqualTo(2);
        verify(expireOrderUseCase).expireBatch(NOW, 0L);
        verifyNoMoreInteractions(expireOrderUseCase);
    }

    @Test
    void 묶음이_가득_차면_마지막_id를_커서로_다음_묶음을_잡는다() {
        when(expireOrderUseCase.expireBatch(NOW, 0L)).thenReturn(expiredRange(1L, ExpireOrderUseCase.BATCH_SIZE));
        when(expireOrderUseCase.expireBatch(NOW, ExpireOrderUseCase.BATCH_SIZE)).thenReturn(List.of(expired(150L)));

        assertThat(useCase.execute())
                .isEqualTo(new ExpirePendingOrdersUseCase.Output(ExpireOrderUseCase.BATCH_SIZE + 1, 0));
    }

    /** 묶음은 어느 주문 때문에 실패했는지 모른다. 같은 범위를 한 건씩 다시 처리해 실패한 주문만 커서로 지나간다. */
    @Test
    void 묶음이_실패하면_한_건씩_다시_처리하며_실패한_주문만_건너뛴다() {
        when(expireOrderUseCase.expireBatch(NOW, 0L)).thenThrow(new IllegalStateException("commit failed"));
        when(expireOrderUseCase.expireNext(NOW, 0L))
                .thenThrow(new OrderExpirationFailedException(3L, new IllegalStateException("boom")));
        when(expireOrderUseCase.expireNext(NOW, 3L)).thenReturn(Optional.of(expired(7L)));
        when(expireOrderUseCase.expireNext(NOW, 7L)).thenReturn(Optional.empty());

        assertThat(useCase.execute()).isEqualTo(new ExpirePendingOrdersUseCase.Output(1, 1));
        assertThat(meterRegistry
                        .get("booking.order.expiration.failures")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void 한_건씩_묶음_크기만큼_처리하면_다시_묶음으로_돌아간다() {
        when(expireOrderUseCase.expireBatch(NOW, 0L)).thenThrow(new IllegalStateException("commit failed"));
        when(expireOrderUseCase.expireNext(eq(NOW), anyLong()))
                .thenAnswer(invocation -> Optional.of(expired(invocation.<Long>getArgument(1) + 1)));
        when(expireOrderUseCase.expireBatch(NOW, ExpireOrderUseCase.BATCH_SIZE)).thenReturn(List.of());

        assertThat(useCase.execute())
                .isEqualTo(new ExpirePendingOrdersUseCase.Output(ExpireOrderUseCase.BATCH_SIZE, 0));
        verify(expireOrderUseCase).expireBatch(NOW, ExpireOrderUseCase.BATCH_SIZE);
    }

    @Test
    void 어느_주문인지_모르는_실패는_이번_순회를_멈춘다() {
        when(expireOrderUseCase.expireBatch(NOW, 0L)).thenThrow(new IllegalStateException("db down"));
        when(expireOrderUseCase.expireNext(NOW, 0L)).thenThrow(new IllegalStateException("db down"));

        assertThat(useCase.execute()).isEqualTo(new ExpirePendingOrdersUseCase.Output(0, 1));
        verify(expireOrderUseCase).expireBatch(NOW, 0L);
        verify(expireOrderUseCase).expireNext(NOW, 0L);
        verifyNoMoreInteractions(expireOrderUseCase);
    }

    private static List<ExpiredOrder> expiredRange(final long firstId, final int count) {
        return LongStream.range(firstId, firstId + count)
                .mapToObj(ExpirePendingOrdersUseCaseTest::expired)
                .toList();
    }

    private static ExpiredOrder expired(final long orderId) {
        return new ExpiredOrder(orderId, NOW.minusSeconds(3));
    }
}
