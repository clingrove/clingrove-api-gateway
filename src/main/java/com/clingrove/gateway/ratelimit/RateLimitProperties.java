package com.clingrove.gateway.ratelimit;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Rate limits per gateway instance (CLG-104, G2), bound from {@code clingrove.rate-limit}.
 *
 * <p>The values in {@code application.yml} are starting ASSUMPTIONS, not measured limits; tune them once real
 * traffic is known. Counting is in this instance's memory only, so with N instances a client can
 * get up to N times these limits.
 */
@ConfigurationProperties("clingrove.rate-limit")
public record RateLimitProperties(
        Limit user,
        Limit anonymous,
        Limit intake,
        Cache cache) {

    public RateLimitProperties {
        if (user == null || anonymous == null || intake == null || cache == null) {
            throw new IllegalArgumentException(
                    "clingrove.rate-limit needs user, anonymous, intake and cache (see application.yml)");
        }
        user.validate("user");
        anonymous.validate("anonymous");
        intake.validate("intake");
        cache.validate();
    }

    /** Token bucket: up to {@code capacity} requests at once, refilled at a steady rate. */
    public record Limit(long capacity, long refillPerSecond) {

        void validate(String name) {
            if (capacity < 1 || refillPerSecond < 1) {
                throw new IllegalArgumentException("Invalid clingrove.rate-limit." + name
                        + ": capacity and refill-per-second must be at least 1");
            }
        }
    }

    /** Bounded bucket cache: at most {@code maxKeys}, a bucket idle for {@code idleExpiry} is dropped. */
    public record Cache(long maxKeys, Duration idleExpiry) {

        void validate() {
            if (maxKeys < 1 || idleExpiry == null || idleExpiry.isNegative() || idleExpiry.isZero()) {
                throw new IllegalArgumentException("Invalid clingrove.rate-limit.cache: "
                        + "max-keys must be at least 1 and idle-expiry must be positive");
            }
        }
    }
}
