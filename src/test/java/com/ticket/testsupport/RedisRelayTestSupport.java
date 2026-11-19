package com.ticket.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.redisson.Redisson;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.testcontainers.containers.GenericContainer;

import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.websocket.SeatStatusRelay;

import tools.jackson.databind.json.JsonMapper;

/**
 * booking Redis 저장소·relay 통합 테스트가 함께 쓰는 준비다. 테스트 클래스마다 Redis 컨테이너 하나와 Redisson client 하나를 띄우고, 테스트마다 키를 비운다.
 *
 * <p>relay 채널({@link SeatStatusRelay#CHANNEL})로 나간 알림은 {@link #RELAYED}에 모인다. 저장소 스크립트가 무엇을 발행했는지(또는 안 했는지)를 여기서 본다.
 */
@SuppressWarnings("resource")
public abstract class RedisRelayTestSupport {
    protected static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    protected static final List<SeatStatusEvent> RELAYED = new CopyOnWriteArrayList<>();
    private static final int REDIS_PORT = 6379;

    private static GenericContainer<?> redis;
    protected static RedissonClient redissonClient;
    private static RTopic relayTopic;

    @BeforeAll
    static void startRedis() {
        redis = new GenericContainer<>(TestContainerImages.REDIS)
                .withExposedPorts(REDIS_PORT);
        redis.start();
        final Config config = new Config();
        config.setCodec(StringCodec.INSTANCE);
        config.useSingleServer().setAddress("redis://" + redis.getHost() + ":" + redis.getMappedPort(REDIS_PORT));
        redissonClient = Redisson.create(config);
        relayTopic = redissonClient.getTopic(SeatStatusRelay.CHANNEL, StringCodec.INSTANCE);
        relayTopic.addListener(
                String.class, (channel, message) -> RELAYED.add(JSON_MAPPER.readValue(message, SeatStatusEvent.class)));
    }

    @AfterAll
    static void stopRedis() {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
        if (redis != null) {
            redis.stop();
        }
    }

    @BeforeEach
    void flushRedis() {
        redissonClient.getKeys().flushall();
        RELAYED.clear();
    }

    /** relay로 나간 알림의 종류가 이 순서와 같아질 때까지 기다린다. */
    protected static void awaitRelayed(final SeatStatusAction... actions) {
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() ->
                        assertThat(RELAYED).extracting(SeatStatusEvent::action).containsExactly(actions));
    }

    /** 같은 채널이라 표지 알림이 도착하면 앞서 발행됐을 알림도 이미 도착했다. 표지만 왔으면 앞의 호출은 아무것도 발행하지 않은 것이다. */
    protected static void assertNothingRelayedAfterMarker() {
        relayTopic.publish(JSON_MAPPER.writeValueAsString(
                new SeatStatusEvent(0L, null, 0L, SeatStatusAction.RELEASED, LocalDateTime.of(2026, 3, 15, 10, 0))));
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(RELAYED)
                        .extracting(SeatStatusEvent::performanceId)
                        .containsExactly(0L));
    }
}
