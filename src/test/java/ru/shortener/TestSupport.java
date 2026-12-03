package ru.shortener;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import ru.shortener.core.Browser;
import ru.shortener.core.Policy;
import ru.shortener.core.Problem;
import ru.shortener.core.State;
import ru.shortener.core.Store;

public final class TestSupport {
  private TestSupport() {}

  public static Policy policy() {
    return new Policy(Duration.ofHours(1), 3, 100, 8192, "https://sho.rt/");
  }

  public static final class MutableClock extends Clock {
    private volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

    public void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return Clock.fixed(now, zone);
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  public static final class FakeBrowser implements Browser {
    public final List<URI> opened = new ArrayList<>();
    public boolean fail;
    public boolean unavailable;

    @Override
    public void checkAvailable() {
      if (unavailable) throw new Problem("Браузер недоступен.");
    }

    @Override
    public void browse(URI uri) throws IOException {
      if (fail) throw new IOException("test failure");
      opened.add(uri);
    }
  }

  public static final class MemoryStore implements Store {
    public State state = new State();
    public boolean fail;

    @Override
    public synchronized <T> T transact(Function<State, T> operation) {
      State candidate = state.copy();
      T result = operation.apply(candidate);
      if (fail) throw new Problem("Storage failure");
      state = candidate;
      return result;
    }

    @Override
    public void close() {}
  }
}
