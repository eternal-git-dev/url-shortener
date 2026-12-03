package ru.shortener.infra;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Errors are reported and do not silently cancel future scheduled cleanups. */
public final class CleanupWorker implements AutoCloseable {
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            Thread thread = new Thread(r, "ttl-cleanup");
            thread.setDaemon(true);
            return thread;
          });

  public CleanupWorker(Duration interval, Runnable cleanup, Consumer<RuntimeException> errors) {
    executor.scheduleWithFixedDelay(
        () -> {
          try {
            cleanup.run();
          } catch (RuntimeException e) {
            errors.accept(e);
          }
        },
        0,
        interval.toMillis(),
        TimeUnit.MILLISECONDS);
  }

  @Override
  public void close() {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(5, TimeUnit.SECONDS)) executor.shutdownNow();
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }
}
