package ru.shortener.core;

import java.util.function.Function;

/** Atomic copy-on-write transaction. Failure leaves the previous committed state intact. */
public interface Store extends AutoCloseable {
  <T> T transact(Function<State, T> operation);

  @Override
  void close();
}
