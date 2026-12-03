package ru.shortener.core;

import java.net.URI;
import java.net.URISyntaxException;

public final class Validation {
  private Validation() {}

  public static URI url(String value, int maxLength) {
    if (value == null
        || value.isBlank()
        || value.length() > maxLength
        || value.chars().anyMatch(Character::isWhitespace)) {
      throw new Problem("URL пустой, слишком длинный или содержит пробелы.");
    }
    try {
      URI uri = new URI(value);
      if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
          || uri.getHost() == null
          || uri.getUserInfo() != null
          || uri.getPort() < -1
          || uri.getPort() == 0
          || uri.getPort() > 65535) {
        throw new Problem(
            "Укажите абсолютный HTTP(S) URL с хостом, без логина и пароля. Для IDN используйте punycode.");
      }
      return uri;
    } catch (URISyntaxException e) {
      throw new Problem("Некорректный URL: " + e.getReason(), e);
    }
  }

  public static long limit(long value, long maximum) {
    if (value < 1 || value > maximum)
      throw new Problem("Лимит: целое число от 1 до " + maximum + ".");
    return value;
  }
}
