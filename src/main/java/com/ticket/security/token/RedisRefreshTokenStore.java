package com.ticket.security.token;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/** 값은 createRefreshToken이 String.valueOf(Long)으로만 쓴다. 숫자가 아니면 손상이라 읽을 때 예외로 드러낸다. */
@Component
@RequiredArgsConstructor
public class RedisRefreshTokenStore {
    private static final String KEY_PREFIX = "refresh_token:";
    private final RedissonClient redissonClient;

    public String createRefreshToken(final Long memberId, final long expirationSeconds) {
        final String tokenValue = UUID.randomUUID().toString();
        final RBucket<String> bucket = redissonClient.getBucket(KEY_PREFIX + tokenValue, StringCodec.INSTANCE);
        bucket.set(String.valueOf(memberId), Duration.ofSeconds(expirationSeconds));
        return tokenValue;
    }

    public Optional<Long> consume(final AuthRefreshToken refreshToken) {
        return Optional.ofNullable(bucketOf(refreshToken).getAndDelete()).map(Long::valueOf);
    }

    public Optional<Long> validateWithoutConsume(final AuthRefreshToken refreshToken) {
        return Optional.ofNullable(bucketOf(refreshToken).get()).map(Long::valueOf);
    }

    public boolean revokeIfOwned(final AuthRefreshToken refreshToken, final Long memberId) {
        return bucketOf(refreshToken).compareAndSet(String.valueOf(memberId), null);
    }

    private RBucket<String> bucketOf(final AuthRefreshToken refreshToken) {
        return redissonClient.getBucket(KEY_PREFIX + refreshToken.value(), StringCodec.INSTANCE);
    }
}
