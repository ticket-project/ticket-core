package com.ticket.booking.seat.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.ticket.booking.seat.usecase.GetShowSeatMapUseCase;

import tools.jackson.databind.json.JsonMapper;

/**
 * 예매 화면에 들어오는 사용자마다 조합·JSON 변환·압축하던 배치도를 공연별로 한 번만 만들고, 10분이 지나도 요청을 기다리게 하지 않고 뒤에서 새로 만드는지 본다(gatling-test
 * capacity-log 2026-11-19 P-054).
 */
@SuppressWarnings("NonAsciiCharacters")
class ShowSeatMapBodyCacheTest {
    private static final GetShowSeatMapUseCase.Input SHOW_1 = new GetShowSeatMapUseCase.Input(1L);
    private static final GetShowSeatMapUseCase.Input SHOW_2 = new GetShowSeatMapUseCase.Input(2L);

    private final GetShowSeatMapUseCase getShowSeatMapUseCase = mock(GetShowSeatMapUseCase.class);
    private final AtomicLong nanos = new AtomicLong();
    /** 뒤에서 새로 만드는 일을 바로 돌리지 않고 모아 둔다. 요청 스레드가 그 일을 기다리지 않는다는 것을 보이려는 것이다. */
    private final List<Runnable> background = new ArrayList<>();

    private final ShowSeatMapBody showSeatMapBody =
            new ShowSeatMapBody(getShowSeatMapUseCase, JsonMapper.builder().build(), nanos::get, background::add);

    @Test
    void 같은_공연의_본문은_한_번만_만들고_다른_공연은_따로_만든다() {
        when(getShowSeatMapUseCase.execute(SHOW_1)).thenReturn(new GetShowSeatMapUseCase.Output(List.of()));
        when(getShowSeatMapUseCase.execute(SHOW_2)).thenReturn(new GetShowSeatMapUseCase.Output(List.of()));

        final ShowSeatMapBody.Encoded first = showSeatMapBody.read(1L);
        final ShowSeatMapBody.Encoded second = showSeatMapBody.read(1L);
        showSeatMapBody.read(2L);

        assertThat(second).isSameAs(first);
        verify(getShowSeatMapUseCase, times(1)).execute(SHOW_1);
        verify(getShowSeatMapUseCase, times(1)).execute(SHOW_2);
    }

    @Test
    void 십분이_지나면_옛_본문을_바로_주고_새_본문은_뒤에서_만든다() {
        when(getShowSeatMapUseCase.execute(SHOW_1)).thenReturn(new GetShowSeatMapUseCase.Output(List.of()));
        final ShowSeatMapBody.Encoded old = showSeatMapBody.read(1L);

        nanos.addAndGet(
                ShowSeatMapBody.REFRESH_AFTER.plus(Duration.ofSeconds(1)).toNanos());
        final ShowSeatMapBody.Encoded served = showSeatMapBody.read(1L);

        assertThat(served).as("다시 만드는 동안에도 옛 본문을 바로 준다").isSameAs(old);
        verify(getShowSeatMapUseCase, times(1)).execute(SHOW_1);

        new ArrayList<>(background).forEach(Runnable::run);

        assertThat(showSeatMapBody.read(1L)).as("뒤에서 만든 새 본문으로 바뀐다").isNotSameAs(old);
        verify(getShowSeatMapUseCase, times(2)).execute(SHOW_1);
    }
}
