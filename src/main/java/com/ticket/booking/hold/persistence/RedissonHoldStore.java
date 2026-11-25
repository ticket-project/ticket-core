package com.ticket.booking.hold.persistence;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.selection.persistence.SeatSelectionRedisKey;
import com.ticket.booking.websocket.SeatStatusRelay;

import lombok.RequiredArgsConstructor;

/**
 * 선점 표시의 Redis 저장. 좌석 상태를 바꾸는 일은 스크립트 하나에서 변경·발행한다 — Redis가 스크립트를 하나씩 실행하므로 알림 순서가 상태가 바뀐 순서와 같다(ADR 0022). 선점 키와 선택 키,
 * 인덱스는 같은 {@code {perf:N}} hash tag다.
 *
 * <p>회차별 점유 인덱스는 일반 Sorted Set이다(값 seatId, 점수 만료 시각 epoch ms). 선점 표시의 만료 시각은 DB 선점 기한이다. 만료 항목은 표시할 때 지우고 읽을 때 Redis
 * {@code TIME} 기준으로 거른다.
 *
 * <p>ponytail: 해제 스크립트는 메타 키({@code hold:key:...}, hash tag 없음)도 지운다. 2026-11-20 전 버전이 주문 앞에서 쓰던 키라 옛 선점이 모두 끝나면(선점 시간
 * 10분) 지운다(ADR 0024). Redis Cluster로 가기 전에 정리한다.
 */
@Component
@RequiredArgsConstructor
public class RedissonHoldStore implements HoldStore {
    /**
     * KEYS: 1 회차 점유 인덱스, 2 회차 선택 인덱스, 3 회원 선택 인덱스, 4..3+n 선점 키, 4+n..3+2n 같은 좌석의 선택 키. ARGV: 1 만료 시각(epoch ms), 2 hold
     * key, 3 회원 ID, 4 채널, 5 n, 6..5+n seatId, 6+n..5+2n 같은 좌석의 HELD 메시지. 만료 시각이 Redis 시계로 이미 지났으면 아무것도 쓰지 않고 0을 돌려준다. 그
     * 밖에는 인덱스 정리가 첫 쓰기라 인덱스 자료형이 틀리면 아무것도 쓰기 전에 실패한다. 선점 키는 {@code PXAT}로 그 절대 시각에 풀린다.
     */
    private static final String MARK_HELD_SCRIPT = """
            local redisTime = redis.call('TIME')
            local nowMillis = redisTime[1] * 1000 + math.floor(redisTime[2] / 1000)
            local expiresAt = tonumber(ARGV[1])
            if expiresAt <= nowMillis then
                return 0
            end
            redis.call('zremrangebyscore', KEYS[1], '-inf', nowMillis)
            local n = tonumber(ARGV[5])
            for i = 1, n do
                local seatId = ARGV[5 + i]
                redis.call('set', KEYS[3 + i], ARGV[2], 'PXAT', ARGV[1])
                redis.call('zadd', KEYS[1], expiresAt, seatId)
                if redis.call('get', KEYS[3 + n + i]) == ARGV[3] then
                    redis.call('del', KEYS[3 + n + i])
                    redis.call('zrem', KEYS[2], seatId)
                    redis.call('zrem', KEYS[3], seatId)
                end
                redis.call('publish', ARGV[4], ARGV[5 + n + i])
            end
            local latest = redis.call('zrevrange', KEYS[1], 0, 0, 'WITHSCORES')
            redis.call('pexpireat', KEYS[1], latest[2])
            return 1
            """;

    /**
     * KEYS: 1 회차 점유 인덱스, 2 메타 키, 3..2+n 좌석 키, 3+n..2+2n 같은 좌석의 선택 키. ARGV: 1 hold key, 2 채널, 3 n, 4..3+n seatId,
     * 4+n..3+2n 같은 좌석의 RELEASED 메시지. 좌석 키가 이 hold일 때만 지운다(compare-and-delete). 지운 뒤 선택도 선점도 없는 좌석이면 발행한다.
     */
    private static final String RELEASE_SCRIPT = """
            local n = tonumber(ARGV[3])
            for i = 1, n do
                if redis.call('get', KEYS[2 + i]) == ARGV[1] then
                    redis.call('del', KEYS[2 + i])
                    redis.call('zrem', KEYS[1], ARGV[3 + i])
                end
            end
            redis.call('del', KEYS[2])
            for i = 1, n do
                if redis.call('exists', KEYS[2 + i]) == 0 and redis.call('exists', KEYS[2 + n + i]) == 0 then
                    redis.call('publish', ARGV[2], ARGV[3 + n + i])
                end
            end
            return 1
            """;

    private final RedissonClient redissonClient;
    private final SeatStatusRelay seatStatusRelay;

    @Override
    public boolean markHeld(
            final Long performanceId,
            final String holdKey,
            final Long memberId,
            final Instant expiresAt,
            final List<SeatStatusEvent> held) {
        final List<Long> seatIds = held.stream().map(SeatStatusEvent::seatId).toList();
        final String memberKey = memberId.toString();
        final List<Object> keys = new ArrayList<>(List.of(
                HoldRedisKey.holdSeatIndex(performanceId),
                SeatSelectionRedisKey.selectSeatIndex(performanceId),
                SeatSelectionRedisKey.selectMemberIndex(performanceId, memberKey)));
        keys.addAll(seatKeys(performanceId, seatIds));
        final List<Object> args = new ArrayList<>(
                List.of(expiresAt.toEpochMilli(), holdKey, memberKey, SeatStatusRelay.CHANNEL, seatIds.size()));
        seatIds.forEach(seatId -> args.add(seatId.toString()));
        held.forEach(event -> args.add(seatStatusRelay.encode(event)));
        return eval(MARK_HELD_SCRIPT, keys, args) == 1L;
    }

    @Override
    public void release(final Long performanceId, final String holdKey, final List<SeatStatusEvent> released) {
        final List<Long> seatIds =
                released.stream().map(SeatStatusEvent::seatId).toList();
        final List<Object> keys =
                new ArrayList<>(List.of(HoldRedisKey.holdSeatIndex(performanceId), HoldRedisKey.holdMeta(holdKey)));
        keys.addAll(seatKeys(performanceId, seatIds));
        final List<Object> args = new ArrayList<>(List.of(holdKey, SeatStatusRelay.CHANNEL, seatIds.size()));
        seatIds.forEach(seatId -> args.add(seatId.toString()));
        released.forEach(event -> args.add(seatStatusRelay.encode(event)));
        eval(RELEASE_SCRIPT, keys, args);
    }

    @Override
    public Set<Long> getHoldingSeatIds(final Long performanceId) {
        return HoldRedisKey.readActiveSeatIds(redissonClient, HoldRedisKey.holdSeatIndex(performanceId));
    }

    /** 좌석 키 n개 뒤에 같은 순서의 선택 키 n개. 스크립트가 i번째 좌석의 두 키를 같은 간격(n)으로 읽는다. */
    private List<Object> seatKeys(final Long performanceId, final List<Long> seatIds) {
        final List<Object> keys = new ArrayList<>(seatIds.size() * 2);
        seatIds.forEach(seatId -> keys.add(HoldRedisKey.hold(performanceId, seatId)));
        seatIds.forEach(seatId -> keys.add(SeatSelectionRedisKey.select(performanceId, seatId)));
        return keys;
    }

    private long eval(final String script, final List<Object> keys, final List<Object> args) {
        return redissonClient
                .getScript(StringCodec.INSTANCE)
                .<Long>eval(RScript.Mode.READ_WRITE, script, RScript.ReturnType.LONG, keys, args.toArray());
    }
}
