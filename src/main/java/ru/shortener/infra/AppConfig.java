package ru.shortener.infra;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.Set;
import ru.shortener.core.Policy;
import ru.shortener.core.Problem;

public record AppConfig(Policy policy, Duration cleanupInterval, Path storageFile) {
  private static final Set<String> KEYS =
      Set.of(
          "link.ttl",
          "link.defaultLimit",
          "link.maxLimit",
          "link.maxUrlLength",
          "cleanup.interval",
          "short.baseUrl",
          "storage.file");

  public static AppConfig load(Path file) {
    Properties props = new Properties();
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      props.load(reader);
      if (!props.stringPropertyNames().equals(KEYS))
        throw new Problem(
            "Набор параметров конфигурации не совпадает с образцом config/application.properties.");
      Policy policy =
          new Policy(
              Duration.parse(value(props, "link.ttl")),
              Long.parseLong(value(props, "link.defaultLimit")),
              Long.parseLong(value(props, "link.maxLimit")),
              Integer.parseInt(value(props, "link.maxUrlLength")),
              value(props, "short.baseUrl"));
      Duration interval = Duration.parse(value(props, "cleanup.interval"));
      if (interval.compareTo(Duration.ofMillis(1)) < 0
          || interval.compareTo(Duration.ofHours(1)) > 0)
        throw new Problem("cleanup.interval: от 1 мс до 1 часа.");
      Path storage =
          file.toAbsolutePath()
              .normalize()
              .getParent()
              .resolve(value(props, "storage.file"))
              .normalize();
      return new AppConfig(policy, interval, storage);
    } catch (IOException | IllegalArgumentException | java.time.DateTimeException e) {
      throw new Problem("Ошибка конфигурации: " + e.getMessage(), e);
    }
  }

  private static String value(Properties props, String key) {
    String value = props.getProperty(key).trim();
    if (value.isEmpty()) throw new Problem("Пустой параметр: " + key);
    return value;
  }
}
