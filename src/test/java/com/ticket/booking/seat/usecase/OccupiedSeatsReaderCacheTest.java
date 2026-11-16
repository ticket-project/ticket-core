package com.ticket.booking.seat.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.SeatOccupancy;
import com.ticket.shared.config.CacheConfig;
import com.ticket.show.api.PerformanceSummaryApi;

/** 점유 좌석 목록을 사용자마다 Redis에서 통째로 읽지 않고 회차별로 한 번만 읽는지 본다. 만료(1초)는 Caffeine 설정이라 CacheConfigTest가 본다. */
@SuppressWarnings("NonAsciiCharacters")
@SpringJUnitConfig({CacheConfig.class, OccupiedSeatsReader.class})
class OccupiedSeatsReaderCacheTest {
    @MockitoBean
    private PerformanceSeatRepository performanceSeatRepository;

    @MockitoBean
    private SeatOccupancy seatOccupancy;

    @MockitoBean
    private PerformanceSummaryApi performanceSummaryApi;

    @Autowired
    private OccupiedSeatsReader reader;

    @Test
    void 같은_회차는_한_번만_읽고_다른_회차는_따로_읽는다() {
        when(performanceSeatRepository.findReservedSeatIds(10L)).thenReturn(List.of(7L));
        when(seatOccupancy.occupiedSeatIds(10L)).thenReturn(Set.of(5L));
        when(performanceSeatRepository.findReservedSeatIds(20L)).thenReturn(List.of());
        when(seatOccupancy.occupiedSeatIds(20L)).thenReturn(Set.of());

        assertThat(reader.read(10L).seatIds()).containsExactly(5L, 7L);
        reader.read(10L);
        reader.read(20L);

        verify(seatOccupancy, times(1)).occupiedSeatIds(10L);
        verify(seatOccupancy, times(1)).occupiedSeatIds(20L);
    }
}
