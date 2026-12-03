package ru.shortener.infra;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.shortener.TestSupport;
import ru.shortener.TestSupport.FakeBrowser;
import ru.shortener.TestSupport.MutableClock;
import ru.shortener.core.Link;
import ru.shortener.core.Problem;
import ru.shortener.core.Shortener;

class PersistenceIntegrationTest {
  @TempDir Path temp;
  final MutableClock clock = new MutableClock();
  final FakeBrowser browser = new FakeBrowser();

  Shortener service(JsonStore store) {
    return new Shortener(store, TestSupport.policy(), clock, browser);
  }

  @Test
  void restartPreservesUuidLimitsUrlsVisitsAndNotifications() {
    Path file = temp.resolve("state.json");
    Link link;
    try (JsonStore store = new JsonStore(file)) {
      var service = service(store);
      link = service.create("https://example.com", 1L);
      service.setUrl(link.code(), "https://example.org");
      service.open(link.code());
    }
    try (JsonStore store = new JsonStore(file)) {
      var service = service(store);
      assertEquals(link.owner(), service.currentUser());
      assertEquals(1, service.list().get(0).visits());
      assertEquals("https://example.org", service.list().get(0).url());
      assertEquals(1, service.notifications().size());
      assertThrows(Problem.class, () -> service.open(link.code()));
    }
  }

  @Test
  void deletedAndExpiredCodesNeverReappearAfterRestart() {
    Path file = temp.resolve("state.json");
    try (JsonStore store = new JsonStore(file)) {
      var s = service(store);
      s.delete(s.create("https://example.com", null).code());
      s.create("https://example.org", null);
    }
    clock.advance(Duration.ofHours(1));
    try (JsonStore store = new JsonStore(file)) {
      var s = service(store);
      assertEquals(1, s.sweep());
      assertEquals("3", s.create("https://example.net", null).code());
      assertEquals("EXPIRED", s.notifications().get(0).kind());
    }
  }

  @Test
  void expiryWhileStoppedIsCleanedOnRestart() {
    Path file = temp.resolve("state.json");
    try (JsonStore store = new JsonStore(file)) {
      service(store).create("https://example.com", null);
    }
    clock.advance(Duration.ofDays(1));
    try (JsonStore store = new JsonStore(file)) {
      var s = service(store);
      assertEquals(1, s.sweep());
      assertTrue(s.list().isEmpty());
    }
    try (JsonStore store = new JsonStore(file)) {
      var s = service(store);
      assertEquals(0, s.sweep());
      assertEquals(1, s.notifications().size());
    }
  }

  @Test
  void preventsSecondInstanceAndReleasesLockOnClose() {
    Path file = temp.resolve("state.json");
    try (JsonStore first = new JsonStore(file)) {
      assertThrows(Problem.class, () -> new JsonStore(file));
      service(first).create("https://example.com", null);
    }
    try (JsonStore reopened = new JsonStore(file)) {
      assertEquals(1, service(reopened).list().size());
    }
  }

  @Test
  void corruptionDoesNotResetOrOverwriteFile() throws Exception {
    Path file = temp.resolve("state.json");
    for (String invalid : new String[] {"{", "{}", "null", "{\"version\":1,\"version\":1}"}) {
      Files.writeString(file, invalid);
      assertThrows(Problem.class, () -> new JsonStore(file));
      assertEquals(invalid, Files.readString(file));
    }
  }

  @Test
  void rejectsCounterRollbackAndUnknownSchema() throws Exception {
    Path file = temp.resolve("state.json");
    try (JsonStore store = new JsonStore(file)) {
      service(store).create("https://example.com", null);
    }
    String content = Files.readString(file);
    Files.writeString(file, content.replace("\"nextCode\" : 2", "\"nextCode\" : 1"));
    assertThrows(Problem.class, () -> new JsonStore(file));
    Files.writeString(file, content.replace("\"version\" : 1", "\"version\" : 99"));
    assertThrows(Problem.class, () -> new JsonStore(file));
  }

  @Test
  void failedTransactionDoesNotCommitPartialMutations() {
    Path file = temp.resolve("state.json");
    try (JsonStore store = new JsonStore(file)) {
      Link a = service(store).create("https://example.com", null);
      assertThrows(
          Problem.class,
          () ->
              store.transact(
                  s -> {
                    s.links.clear();
                    throw new Problem("rollback");
                  }));
      assertEquals(a, service(store).list().get(0));
    }
    try (JsonStore store = new JsonStore(file)) {
      assertEquals(1, service(store).list().size());
    }
  }

  @Test
  void failedAtomicReplaceDoesNotChangeMemory() throws Exception {
    Path file = temp.resolve("state.json");
    try (JsonStore store = new JsonStore(file)) {
      var s = service(store);
      Link a = s.create("https://example.com", null);
      Files.delete(file);
      Files.createDirectory(file);
      assertThrows(Problem.class, () -> s.setLimit(a.code(), 9));
      assertEquals(3, s.list().get(0).limit());
      try (var files = Files.list(temp)) {
        assertFalse(files.anyMatch(p -> p.toString().endsWith(".tmp")));
      }
    }
  }

  @Test
  void closedStoreCannotBeUsed() {
    JsonStore store = new JsonStore(temp.resolve("state.json"));
    store.close();
    store.close();
    assertThrows(Problem.class, () -> service(store).create("https://example.com", null));
  }

  @Test
  void newUserSelectionAndMultipleOwnersSurviveRestart() {
    Path file = temp.resolve("state.json");
    Link first;
    try (JsonStore store = new JsonStore(file)) {
      var s = service(store);
      first = s.create("https://example.com", null);
      s.newUser();
      s.create("https://example.org", null);
      s.newUser();
    }
    try (JsonStore store = new JsonStore(file)) {
      var s = service(store);
      assertNull(s.currentUser());
      s.useUser(first.owner());
      assertEquals(first, s.list().get(0));
    }
  }
}
