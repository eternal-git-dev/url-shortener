package ru.shortener.core;

import java.io.IOException;
import java.net.URI;

public interface Browser {
  void checkAvailable();

  void browse(URI uri) throws IOException;
}
