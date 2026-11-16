package com.ticket.security.oauth;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class RedisOAuth2AuthCodeStore {
    private static final String KEY_PREFIX = "oauth2_auth_code:";
    private static final Duration CODE_TTL = Duration.ofSeconds(30);
    private final RedissonClient redissonClient;

    public String createCode(final Long memberId) {
        final String code = UUID.randomUUID().toString();
        final RBucket<String> bucket = redissonClient.getBucket(KEY_PREFIX + code, StringCodec.INSTANCE);
        bucket.set(String.valueOf(memberId), CODE_TTL);
        return code;
    }

    public Optional<Long> consumeCode(final String code) {
        final RBucket<String> bucket = redissonClient.getBucket(KEY_PREFIX + code, StringCodec.INSTANCE);
        // 값은 createCode가 String.valueOf(Long)으로만 쓴다. 숫자가 아니면 손상이라 예외로 드러낸다.
        return Optional.ofNullable(bucket.getAndDelete()).map(Long::valueOf);
    }
}
