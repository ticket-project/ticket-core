package com.ticket.booking.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.websocket.SeatStatusRelay.SeatStatusBatch;
import com.ticket.booking.websocket.SeatStatusRelay.SeatStatusChange;

import tools.jackson.databind.json.JsonMapper;

/** 두 주소 모두 회차별로 모았다가 flush 때 보내고, 같은 좌석은 마지막 상태만 남기는지 본다. 옛 주소는 좌석마다 한 건, 묶음 주소는 회차마다 한 메시지다. */
@SuppressWarnings("NonAsciiCharacters")
class SeatStatusRelayTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 6, 10, 0);

    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final SeatBatchBroadcaster broadcaster = mock(SeatBatchBroadcaster.class);
    private final SeatStatusRelay relay = new SeatStatusRelay(
            messagingTemplate, broadcaster, JsonMapper.builder().build());

    @Test
    void 받은_알림은_flush_전까지_어느_주소로도_보내지_않는다() {
        receive(event(10L, 1L, SeatStatusAction.SELECTED));

        verifyNoInteractions(messagingTemplate);
        verify(broadcaster, never()).send(anyLong(), any());
    }

    @Test
    void 옛_주소에는_같은_좌석의_마지막_알림만_옛_형식_그대로_보낸다() {
        receive(event(10L, 1L, SeatStatusAction.SELECTED));
        receive(event(10L, 1L, SeatStatusAction.DESELECTED));
        final SeatStatusEvent last = event(10L, 1L, SeatStatusAction.HELD);
        receive(last);

        relay.flush();

        verify(messagingTemplate, times(1)).convertAndSend(eq("/topic/performance/10/seats"), any(Object.class));
        verify(messagingTemplate).convertAndSend("/topic/performance/10/seats", last);
    }

    @Test
    void 옛_주소에는_바뀐_좌석마다_한_건씩_마지막으로_바뀐_순서대로_보낸다() {
        final SeatStatusEvent firstSeat = event(10L, 1L, SeatStatusAction.SELECTED);
        final SeatStatusEvent secondSeat = event(10L, 2L, SeatStatusAction.SELECTED);
        final SeatStatusEvent firstSeatAgain = event(10L, 1L, SeatStatusAction.DESELECTED);
        receive(firstSeat);
        receive(secondSeat);
        receive(firstSeatAgain);
        receive(event(20L, 1L, SeatStatusAction.HELD));

        relay.flush();

        final InOrder inOrder = inOrder(messagingTemplate);
        inOrder.verify(messagingTemplate).convertAndSend("/topic/performance/10/seats", secondSeat);
        inOrder.verify(messagingTemplate).convertAndSend("/topic/performance/10/seats", firstSeatAgain);
        verify(messagingTemplate, times(1)).convertAndSend(eq("/topic/performance/20/seats"), any(Object.class));
        verify(messagingTemplate, times(3)).convertAndSend(any(String.class), any(Object.class));
    }

    @Test
    void 전송에_실패해도_다음_간격의_전송은_계속된다() throws Exception {
        doThrow(new MessageDeliveryException("broker down"))
                .doNothing()
                .when(messagingTemplate)
                .convertAndSend(any(String.class), any(Object.class));
        relay.start();
        try {
            receive(event(10L, 1L, SeatStatusAction.SELECTED));
            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(
                            () -> verify(messagingTemplate).convertAndSend(any(String.class), any(Object.class)));

            final SeatStatusEvent next = event(10L, 2L, SeatStatusAction.HELD);
            receive(next);

            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> verify(messagingTemplate).convertAndSend("/topic/performance/10/seats", next));
            verify(broadcaster, timeout(5000)).send(eq(10L), any());
        } finally {
            relay.stop();
        }
    }

    @Test
    void 같은_회차의_알림은_한_메시지로_보내고_같은_좌석은_마지막_상태만_남긴다() {
        receive(event(10L, 1L, SeatStatusAction.SELECTED));
        receive(event(10L, 2L, SeatStatusAction.SELECTED));
        receive(event(10L, 1L, SeatStatusAction.DESELECTED));

        relay.flush();

        final ArgumentCaptor<SeatStatusBatch> captor = ArgumentCaptor.forClass(SeatStatusBatch.class);
        verify(broadcaster).send(eq(10L), captor.capture());
        // 좌석 순서는 그 간격에서 마지막으로 바뀐 순서다.
        assertThat(captor.getValue())
                .isEqualTo(new SeatStatusBatch(
                        10L,
                        List.of(
                                new SeatStatusChange(1002L, 2L, SeatStatusAction.SELECTED),
                                new SeatStatusChange(1001L, 1L, SeatStatusAction.DESELECTED))));
    }

    @Test
    void 회차마다_따로_보내고_보낸_뒤에는_비운다() {
        receive(event(10L, 1L, SeatStatusAction.HELD));
        receive(event(20L, 1L, SeatStatusAction.RELEASED));

        relay.flush();
        relay.flush();

        verify(broadcaster, times(1)).send(eq(10L), any());
        verify(broadcaster, times(1)).send(eq(20L), any());
    }

    @Test
    void 읽지_못한_메시지는_버리고_계속한다() {
        relay.onMessage(
                new DefaultMessage(
                        SeatStatusRelay.CHANNEL.getBytes(StandardCharsets.UTF_8),
                        "not-json".getBytes(StandardCharsets.UTF_8)),
                null);
        receive(event(10L, 1L, SeatStatusAction.SELECTED));

        relay.flush();

        verify(broadcaster, times(1)).send(eq(10L), any());
    }

    @Test
    void 멈추면_남은_묶음을_보낸다() {
        relay.start();
        receive(event(10L, 1L, SeatStatusAction.SELECTED));

        relay.stop();

        assertThat(relay.isRunning()).isFalse();
        verify(broadcaster).send(eq(10L), any());
    }

    private void receive(final SeatStatusEvent event) {
        relay.onMessage(
                new DefaultMessage(
                        SeatStatusRelay.CHANNEL.getBytes(StandardCharsets.UTF_8),
                        relay.encode(event).getBytes(StandardCharsets.UTF_8)),
                null);
    }

    private SeatStatusEvent event(final long performanceId, final long seatId, final SeatStatusAction action) {
        return new SeatStatusEvent(performanceId, 1000L + seatId, seatId, action, NOW);
    }
}
