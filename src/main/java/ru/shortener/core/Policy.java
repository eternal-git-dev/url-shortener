package ru.shortener.core;

import java.time.Duration;

public record Policy(
    Duration ttl, long defaultLimit, long maxLimit, int maxUrlLength, String baseUrl) {
  public Policy {
    if (ttl == null
        || ttl.compareTo(Duration.ofMillis(1)) < 0
        || ttl.compareTo(Duration.ofDays(36500)) > 0) {
      throw new Problem("TTL: допустим интервал от 1 мс до 36500 суток.");
    }
    if (defaultLimit < 1 || maxLimit < defaultLimit || maxLimit > 1_000_000_000L) {
      throw new Problem("Лимиты: 1 <= defaultLimit <= maxLimit <= 1000000000.");
    }
    if (maxUrlLength < 32 || maxUrlLength > 1_000_000)
      throw new Problem("maxUrlLength: от 32 до 1000000.");
    Validation.url(baseUrl, maxUrlLength);
    if (!baseUrl.endsWith("/")
        || java.net.URI.create(baseUrl).getRawQuery() != null
        || java.net.URI.create(baseUrl).getRawFragment() != null) {
      throw new Problem("short.baseUrl: HTTP(S) URL с завершающим /, без query и fragment.");
    }
  }
}
