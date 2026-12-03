package ru.shortener.core;

import java.util.UUID;

/** All timestamps are UTC epoch milliseconds. Limits count accepted browser launches. */
public record Link(
    String code, UUID owner, String url, long limit, long visits, long createdAt, long expiresAt) {
  public Link withVisits(long value) {
    return new Link(code, owner, url, limit, value, createdAt, expiresAt);
  }

  public Link withLimit(long value) {
    return new Link(code, owner, url, value, visits, createdAt, expiresAt);
  }

  public Link withUrl(String value) {
    return new Link(code, owner, value, limit, visits, createdAt, expiresAt);
  }
}
