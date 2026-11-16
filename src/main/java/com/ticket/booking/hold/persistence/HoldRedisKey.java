package com.ticket.booking.hold.persistence;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * hold 관련 Redis key 규칙을 한 곳에서 관리한다.
 *
 * <p>원래는 {@code SeatSelectionRedisKey}(selection 소유)에 selection·hold 키가 함께 있었다. hold를 자기 패키지로 모으며 key 형식은 그대로 두고 파싱 책임만
 * 여기로 옮겼다 — 운영 중인 Redis key 문자열 형식은 바뀌지 않는다.
 *
 * <p>선점·선택 저장소가 같이 쓰는 좌석 인덱스 읽기({@link #readActiveSeatIds})도 여기 둔다. 두 인덱스는 점수가 만료 시각인 같은 형식이다.
 */
public final class HoldRedisKey {
    private static final String HOLD_KEY = "seat:hold:{perf:%d}:%d";
    private static final String HOLD_SEAT_INDEX_KEY = "seat:hold:index:{perf:%d}";
    private static final String HOLD_META_KEY = "hold:key:%s";

    /** 점수(만료 시각, Redis 시각 기준 ms)가 지금보다 큰 좌석만 읽는다. */
    private static final String READ_ACTIVE_SEAT_IDS_SCRIPT = """
            local redisTime = redis.call('TIME')
            local nowMillis = redisTime[1] * 1000 + math.floor(redisTime[2] / 1000)
            return redis.call('zrangebyscore', KEYS[1], '(' .. nowMillis, '+inf')
            """;

    private HoldRedisKey() {}

    /** 점수가 만료 시각인 좌석 인덱스에서 아직 만료되지 않은 좌석 번호를 읽는다. */
    public static Set<Long> readActiveSeatIds(final RedissonClient redissonClient, final String indexKey) {
        final List<String> seatIds = redissonClient
                .getScript(StringCodec.INSTANCE)
                .eval(
                        RScript.Mode.READ_ONLY,
                        READ_ACTIVE_SEAT_IDS_SCRIPT,
                        RScript.ReturnType.LIST,
                        List.<Object>of(indexKey));
        return toSeatIds(seatIds);
    }

    public static Set<Long> toSeatIds(final List<String> seatIds) {
        final Set<Long> result = HashSet.newHashSet(seatIds.size());
        seatIds.forEach(seatId -> result.add(Long.valueOf(seatId)));
        return result;
    }

    public static String hold(final Long perfId, final Long seatId) {
        return String.format(HOLD_KEY, perfId, seatId);
    }

    public static String holdMeta(final String holdKey) {
        return String.format(HOLD_META_KEY, holdKey);
    }

    public static String holdSeatIndex(final Long perfId) {
        return String.format(HOLD_SEAT_INDEX_KEY, perfId);
    }
}
