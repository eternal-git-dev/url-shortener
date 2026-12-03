package ru.shortener.core;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.shortener.TestSupport;
import ru.shortener.TestSupport.FakeBrowser;
import ru.shortener.TestSupport.MemoryStore;
import ru.shortener.TestSupport.MutableClock;

class ShortenerTest {
  MemoryStore store;
  MutableClock clock;
  FakeBrowser browser;
  Shortener service;

  @BeforeEach
  void setup() {
    store = new MemoryStore();
    clock = new MutableClock();
    browser = new FakeBrowser();
    service = new Shortener(store, TestSupport.policy(), clock, browser);
  }

  @Test
  void uuidAppearsOnlyAfterFirstSuccessfulCreate() {
    assertNull(service.currentUser());
    assertThrows(Problem.class, () -> service.create("bad", null));
    assertNull(service.currentUser());
    Link first = service.create("https://example.com", null);
    assertEquals(4, first.owner().version());
    assertEquals(first.owner(), service.create("https://example.org", null).owner());
  }

  @Test
  void sameUrlDifferentUsersAndRepeatedRequestsHaveDistinctCodes() {
    HashSet<String> codes = new HashSet<>();
    for (int i = 0; i < 1000; i++) {
      if (i % 5 == 0) service.newUser();
      assertTrue(codes.add(service.create("https://example.com", null).code()));
    }
    assertEquals(200, store.state.users.size());
  }

  @Test
  void codesNeverReusedAfterDelete() {
    Link a = service.create("https://example.com", null);
    service.delete(a.code());
    assertNotEquals(a.code(), service.create(a.url(), null).code());
  }

  @Test
  void exhaustionFailsWithoutWrappingOrCreatingUser() {
    store.state.nextCode = Long.MAX_VALUE;
    assertThrows(Problem.class, () -> service.create("https://example.com", null));
    assertNull(service.currentUser());
  }

  @Test
  void exactLimitAndSingleExhaustionNotification() {
    Link a = service.create("https://example.com/path?x=1#part", 2L);
    service.open(a.code());
    service.open(service.shortUrl(a));
    assertThrows(Problem.class, () -> service.open(a.code()));
    assertEquals(2, browser.opened.size());
    assertEquals(a.url(), browser.opened.get(0).toString());
    assertEquals(2, service.list().get(0).visits());
    assertEquals(1, service.notifications().size());
    assertEquals("LIMIT", service.notifications().get(0).kind());
  }

  @Test
  void browserIoFailureRefundsSlotAndNotification() {
    Link a = service.create("https://example.com", 1L);
    browser.fail = true;
    assertThrows(Problem.class, () -> service.open(a.code()));
    assertEquals(0, service.list().get(0).visits());
    assertTrue(service.notifications().isEmpty());
    browser.fail = false;
    service.open(a.code());
    assertEquals(1, service.list().get(0).visits());
  }

  @Test
  void unavailableBrowserDoesNotConsumeVisit() {
    Link a = service.create("https://example.com", 1L);
    browser.unavailable = true;
    assertThrows(Problem.class, () -> service.open(a.code()));
    assertEquals(0, service.list().get(0).visits());
  }

  @Test
  void storageFailureNeverLaunchesBrowser() {
    Link a = service.create("https://example.com", 1L);
    store.fail = true;
    assertThrows(Problem.class, () -> service.open(a.code()));
    assertTrue(browser.opened.isEmpty());
  }

  @Test
  void exactTtlBoundaryDeletesAndNotifiesOnce() {
    Link a = service.create("https://example.com", null);
    clock.advance(Duration.ofHours(1).minusMillis(1));
    service.open(a.code());
    clock.advance(Duration.ofMillis(1));
    Problem error = assertThrows(Problem.class, () -> service.open(a.code()));
    assertTrue(error.getMessage().contains("истёк"));
    assertTrue(store.state.links.isEmpty());
    assertEquals(0, service.sweep());
    assertEquals(1, service.notifications().size());
    assertEquals("EXPIRED", service.notifications().get(0).kind());
  }

  @ParameterizedTest
  @ValueSource(longs = {1, 3600000, 86400000})
  void configurableTtlIntervals(long millis) {
    service =
        new Shortener(
            store,
            new Policy(Duration.ofMillis(millis), 2, 100, 8192, "https://sho.rt/"),
            clock,
            browser);
    Link a = service.create("https://example.com", null);
    assertEquals(millis, a.expiresAt() - a.createdAt());
    clock.advance(Duration.ofMillis(millis));
    assertEquals(1, service.sweep());
  }

  @Test
  void othersCannotChangeLimitUrlOrDelete() {
    Link a = service.create("https://example.com", null);
    service.newUser();
    assertThrows(Problem.class, () -> service.delete(a.code()));
    Link b = service.create("https://example.org", null);
    assertNotEquals(a.owner(), b.owner());
    assertThrows(Problem.class, () -> service.setLimit(a.code(), 5));
    assertThrows(Problem.class, () -> service.setUrl(a.code(), "https://other.example"));
    assertThrows(Problem.class, () -> service.delete(a.code()));
    assertEquals(1, service.list().size());
    service.useUser(a.owner());
    service.setLimit(a.code(), 5);
    service.setUrl(a.code(), "https://other.example");
    service.delete(a.code());
    assertTrue(service.list().isEmpty());
  }

  @Test
  void publicOpenNotifiesOnlyOwner() {
    Link a = service.create("https://example.com", 1L);
    service.newUser();
    service.create("https://example.org", null);
    service.open(a.code());
    assertTrue(service.notifications().isEmpty());
    service.useUser(a.owner());
    assertEquals(1, service.notifications().size());
  }

  @Test
  void raiseLimitUnblocksWithoutResettingVisitsOrTtl() {
    Link a = service.create("https://example.com", 1L);
    service.open(a.code());
    service.setLimit(a.code(), 2);
    service.open(a.code());
    assertEquals(2, service.list().get(0).visits());
    assertEquals(a.expiresAt(), service.list().get(0).expiresAt());
    assertEquals(2, service.notifications().size());
    assertThrows(Problem.class, () -> service.setLimit(a.code(), 1));
  }

  @Test
  void lowerLimitToUsedCountBlocksAndNotifies() {
    Link a = service.create("https://example.com", 3L);
    service.open(a.code());
    service.setLimit(a.code(), 1);
    assertThrows(Problem.class, () -> service.open(a.code()));
    assertEquals(1, service.notifications().size());
  }

  @Test
  void editUrlPreservesCounterAndExpiry() {
    Link a = service.create("https://example.com", null);
    service.open(a.code());
    service.setUrl(a.code(), "https://example.org");
    Link edited = service.list().get(0);
    assertEquals(a.expiresAt(), edited.expiresAt());
    assertEquals(1, edited.visits());
    service.open(a.code());
    assertEquals("https://example.org", browser.opened.get(1).toString());
  }

  @Test
  void cannotEditExpiredLink() {
    Link a = service.create("https://example.com", null);
    clock.advance(Duration.ofHours(1));
    assertThrows(Problem.class, () -> service.setLimit(a.code(), 5));
    assertThrows(Problem.class, () -> service.setUrl(a.code(), "https://example.org"));
    assertThrows(Problem.class, () -> service.delete(a.code()));
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1, 101, Long.MAX_VALUE})
  void rejectsInvalidLimits(long value) {
    assertThrows(Problem.class, () -> service.create("https://example.com", value));
    Link a = service.create("https://example.com", null);
    assertThrows(Problem.class, () -> service.setLimit(a.code(), value));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "hello",
        "ftp://example.com",
        "javascript:alert(1)",
        "https:///path",
        "https://user:pass@example.com",
        "https://example.com:0",
        "https://example.com:65536",
        "https://example.com/a b",
        "https://example.com/%zz"
      })
  void rejectsInvalidUrls(String url) {
    assertThrows(Problem.class, () -> service.create(url, null));
    assertNull(service.currentUser());
  }

  @Test
  void urlLengthBoundary() {
    String url = "https://example.com/";
    String maximum = url + "a".repeat(8192 - url.length());
    service.create(maximum, null);
    assertThrows(Problem.class, () -> service.create(maximum + "a", null));
  }

  @Test
  void supportsIpv6AndQuery() {
    assertDoesNotThrow(() -> service.create("http://[::1]:8080/a?x=1&b=2#c", null));
  }

  @Test
  void unknownUuidAndShortLinkAreRejected() {
    assertThrows(Problem.class, () -> service.useUser(UUID.randomUUID()));
    assertThrows(Problem.class, () -> service.open("https://evil.example/1"));
    assertThrows(Problem.class, () -> service.open("1"));
  }

  @Test
  void concurrentOpensCannotExceedLimit() throws Exception {
    Link a = service.create("https://example.com", 10L);
    var executor = Executors.newFixedThreadPool(8);
    try {
      var jobs =
          IntStream.range(0, 80)
              .<Callable<Boolean>>mapToObj(
                  i ->
                      () -> {
                        try {
                          service.open(a.code());
                          return true;
                        } catch (Problem e) {
                          return false;
                        }
                      })
              .toList();
      long accepted = 0;
      for (var result : executor.invokeAll(jobs)) if (result.get()) accepted++;
      assertEquals(10, accepted);
      assertEquals(10, browser.opened.size());
      assertEquals(10, service.list().get(0).visits());
    } finally {
      executor.shutdownNow();
      assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
    }
  }
}
