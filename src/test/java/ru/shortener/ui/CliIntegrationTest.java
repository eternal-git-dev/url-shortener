package ru.shortener.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.shortener.TestSupport;
import ru.shortener.TestSupport.FakeBrowser;
import ru.shortener.TestSupport.MutableClock;
import ru.shortener.core.Shortener;
import ru.shortener.infra.JsonStore;

class CliIntegrationTest {
  @TempDir Path temp;

  @Test
  void completeCliScenarioWithPersistentStoreAndBrowserPort() throws Exception {
    StringWriter output = new StringWriter();
    FakeBrowser browser = new FakeBrowser();
    try (JsonStore store = new JsonStore(temp.resolve("state.json"))) {
      var service = new Shortener(store, TestSupport.policy(), new MutableClock(), browser);
      Cli cli = new Cli(service, new PrintWriter(output));
      cli.run(
          new BufferedReader(
              new StringReader(
                  "help\nwhoami\ncreate https://example.com 1\nhttps://sho.rt/1\nopen 1\nlimit 1 2\nurl 1 https://example.org\nopen 1\nlist\nnotifications\nexit\n")));
      assertEquals(2, browser.opened.size());
      assertEquals("https://example.org", browser.opened.get(1).toString());
      assertTrue(output.toString().contains("UUID владельца:"));
      assertTrue(output.toString().contains("Лимит переходов исчерпан"));
      assertTrue(output.toString().contains("переходы 2/2"));
    }
    try (JsonStore store = new JsonStore(temp.resolve("state.json"))) {
      var s = new Shortener(store, TestSupport.policy(), new MutableClock(), browser);
      assertEquals(2, s.list().get(0).visits());
    }
  }

  @Test
  void invalidInputDoesNotCrashAndHelpStillWorks() throws Exception {
    StringWriter output = new StringWriter();
    try (JsonStore store = new JsonStore(temp.resolve("state.json"))) {
      var s = new Shortener(store, TestSupport.policy(), new MutableClock(), new FakeBrowser());
      Cli cli = new Cli(s, new PrintWriter(output));
      cli.run(
          new BufferedReader(
              new StringReader(
                  "\ncreate\ncreate ftp://bad 1\ncreate https://example.com 999999999999999999999\nlimit 1 x\nuser not-uuid\nuser 1-1-1-1-1\ncreate \"unclosed\nunknown command\nhelp\n")));
      assertNull(s.currentUser());
      assertTrue(output.toString().contains("Команды:"));
      assertTrue(output.toString().contains("Ошибка:"));
    }
  }

  @Test
  void userSwitchIsolatedAndForeignDeletionFails() {
    StringWriter output = new StringWriter();
    try (JsonStore store = new JsonStore(temp.resolve("state.json"))) {
      var s = new Shortener(store, TestSupport.policy(), new MutableClock(), new FakeBrowser());
      Cli cli = new Cli(s, new PrintWriter(output));
      cli.execute("create https://example.com");
      var owner = s.currentUser();
      cli.execute("user new");
      assertNull(s.currentUser());
      cli.execute("create https://example.org");
      cli.execute("delete 1");
      assertTrue(output.toString().contains("Доступ запрещён"));
      cli.execute("user " + owner);
      cli.execute("delete 1");
      assertTrue(s.list().isEmpty());
    }
  }

  @Test
  void tickDisplaysExpiryWithoutCommandAndDoesNotRepeat() {
    StringWriter output = new StringWriter();
    MutableClock clock = new MutableClock();
    try (JsonStore store = new JsonStore(temp.resolve("state.json"))) {
      var s = new Shortener(store, TestSupport.policy(), clock, new FakeBrowser());
      Cli cli = new Cli(s, new PrintWriter(output));
      cli.execute("create https://example.com");
      clock.advance(Duration.ofHours(1));
      cli.tick();
      String first = output.toString();
      cli.tick();
      assertEquals(first, output.toString());
      assertTrue(first.contains("Срок действия истёк"));
    }
  }

  @Test
  void tokenizerSupportsQuotedUrlAndPreservesQuery() {
    assertEquals(
        java.util.List.of("create", "https://example.com?a=1&b=2", "3"),
        Cli.tokenize("  create \"https://example.com?a=1&b=2\" 3  "));
  }
}
