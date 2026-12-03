package ru.shortener.infra;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.shortener.TestSupport;
import ru.shortener.TestSupport.FakeBrowser;
import ru.shortener.TestSupport.MemoryStore;
import ru.shortener.TestSupport.MutableClock;
import ru.shortener.core.Problem;
import ru.shortener.core.Shortener;

class ConfigAndWorkerTest {
  @TempDir Path temp;

  String config() throws Exception {
    return Files.readString(Path.of("config/application.properties"));
  }

  @Test
  void readsAllConfigAndResolvesStorageRelativeToConfig() throws Exception {
    Path file = temp.resolve("app.properties");
    Files.writeString(file, config());
    AppConfig config = AppConfig.load(file);
    assertEquals(Duration.ofHours(24), config.policy().ttl());
    assertEquals(10, config.policy().defaultLimit());
    assertEquals(1000000, config.policy().maxLimit());
    assertEquals(8192, config.policy().maxUrlLength());
    assertEquals("https://sho.rt/", config.policy().baseUrl());
    assertEquals(Duration.ofSeconds(1), config.cleanupInterval());
    assertEquals(temp.getParent().resolve("data/state.json"), config.storageFile());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "link.ttl=PT0S",
        "link.ttl=bad",
        "link.defaultLimit=0",
        "link.maxLimit=2",
        "cleanup.interval=PT0S",
        "short.baseUrl=https://sho.rt",
        "storage.file=",
        "link.maxUrlLength=1"
      })
  void rejectsBadConfig(String replacement) throws Exception {
    String key = replacement.substring(0, replacement.indexOf('='));
    String text =
        config().replaceAll("(?m)^" + java.util.regex.Pattern.quote(key) + "=.*$", replacement);
    Path file = temp.resolve("app.properties");
    Files.writeString(file, text);
    assertThrows(Problem.class, () -> AppConfig.load(file));
  }

  @Test
  void rejectsMissingOrUnknownConfigKeysAndMissingFile() throws Exception {
    Path file = temp.resolve("app.properties");
    assertThrows(Problem.class, () -> AppConfig.load(file));
    Files.writeString(file, config() + "\ntypo=1\n");
    assertThrows(Problem.class, () -> AppConfig.load(file));
    Files.writeString(file, config().replace("link.ttl=PT24H", ""));
    assertThrows(Problem.class, () -> AppConfig.load(file));
  }

  @Test
  @SuppressWarnings("try")
  void workerDeletesWithoutUserCommand() throws Exception {
    MutableClock clock = new MutableClock();
    MemoryStore store = new MemoryStore();
    Shortener s = new Shortener(store, TestSupport.policy(), clock, new FakeBrowser());
    s.create("https://example.com", null);
    clock.advance(Duration.ofHours(1));
    CountDownLatch cleaned = new CountDownLatch(1);
    try (CleanupWorker worker =
        new CleanupWorker(
            Duration.ofMillis(10),
            () -> {
              if (s.sweep() == 1) cleaned.countDown();
            },
            e -> fail(e))) {
      assertTrue(cleaned.await(5, TimeUnit.SECONDS));
      assertTrue(store.state.links.isEmpty());
      assertEquals("EXPIRED", s.notifications().get(0).kind());
    }
  }

  @Test
  @SuppressWarnings("try")
  void workerReportsFailureAndRetries() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    AtomicInteger errors = new AtomicInteger();
    CountDownLatch retried = new CountDownLatch(1);
    try (CleanupWorker worker =
        new CleanupWorker(
            Duration.ofMillis(10),
            () -> {
              if (calls.incrementAndGet() == 1) throw new Problem("temporary error");
              retried.countDown();
            },
            e -> errors.incrementAndGet())) {
      assertTrue(retried.await(5, TimeUnit.SECONDS));
      assertEquals(1, errors.get());
    }
  }
}
