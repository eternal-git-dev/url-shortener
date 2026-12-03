package ru.shortener.infra;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.function.Function;
import ru.shortener.core.Link;
import ru.shortener.core.Notice;
import ru.shortener.core.Problem;
import ru.shortener.core.State;
import ru.shortener.core.Store;
import ru.shortener.core.Validation;

/** Single-process store, protected by an OS lock. Atomic rename is required, never emulated. */
public final class JsonStore implements Store {
  private final ObjectMapper mapper =
      new ObjectMapper()
          .enable(SerializationFeature.INDENT_OUTPUT)
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
  private final Path file;
  private FileChannel lockChannel;
  private FileLock lock;
  private State state;
  private boolean closed;

  public JsonStore(Path file) {
    this.file = file.toAbsolutePath().normalize();
    try {
      Files.createDirectories(this.file.getParent());
      lockChannel =
          FileChannel.open(
              this.file.resolveSibling(this.file.getFileName() + ".lock"),
              StandardOpenOption.CREATE,
              StandardOpenOption.WRITE);
      lock = lockChannel.tryLock();
      if (lock == null) throw new Problem("Хранилище уже открыто другим экземпляром программы.");
      if (Files.exists(this.file)) {
        JsonNode tree = mapper.readTree(Files.readAllBytes(this.file));
        for (String field :
            java.util.List.of("version", "nextCode", "nextNotice", "selected", "users", "links")) {
          if (tree == null || !tree.has(field))
            throw new Problem("Отсутствует поле хранилища: " + field);
        }
        state = mapper.treeToValue(tree, State.class);
      } else state = new State();
      validate(state);
    } catch (IOException | RuntimeException e) {
      release();
      if (e instanceof OverlappingFileLockException)
        throw new Problem("Хранилище уже открыто другим экземпляром программы.", e);
      throw new Problem("Не удалось открыть хранилище. Данные не сброшены: " + e.getMessage(), e);
    }
  }

  @Override
  public synchronized <T> T transact(Function<State, T> operation) {
    if (closed) throw new Problem("Хранилище закрыто.");
    State candidate = state.copy();
    T result = operation.apply(candidate);
    validate(candidate);
    try {
      byte[] content = mapper.writeValueAsBytes(candidate);
      if (!Arrays.equals(content, mapper.writeValueAsBytes(state))) {
        persist(content);
        state = candidate.copy();
      }
      return result;
    } catch (IOException e) {
      throw new Problem("Не удалось сохранить данные. Изменение отменено: " + e.getMessage(), e);
    }
  }

  private void persist(byte[] content) throws IOException {
    Path temporary = Files.createTempFile(file.getParent(), ".shortener-", ".tmp");
    try {
      try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
        ByteBuffer buffer = ByteBuffer.wrap(content);
        while (buffer.hasRemaining()) output.write(buffer);
        output.force(true);
      }
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static void validate(State s) {
    if (s == null
        || s.version != 1
        || s.nextCode < 1
        || s.nextNotice < 1
        || s.users == null
        || s.links == null
        || (s.selected != null && !s.users.containsKey(s.selected)))
      throw new Problem("Повреждён заголовок хранилища.");
    HashSet<Long> noticeIds = new HashSet<>();
    for (var entry : s.users.entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null)
        throw new Problem("Повреждены пользователи.");
      for (Notice n : entry.getValue()) {
        if (n == null
            || n.id() < 1
            || n.id() >= s.nextNotice
            || !noticeIds.add(n.id())
            || n.code() == null
            || !("EXPIRED".equals(n.kind()) || "LIMIT".equals(n.kind()))
            || n.message() == null) throw new Problem("Повреждены уведомления.");
        validateCode(n.code(), s.nextCode);
      }
    }
    for (var entry : s.links.entrySet()) {
      Link l = entry.getValue();
      if (l == null
          || !entry.getKey().equals(l.code())
          || !s.users.containsKey(l.owner())
          || l.limit() < 1
          || l.limit() > 1_000_000_000L
          || l.visits() < 0
          || l.visits() > l.limit()
          || l.expiresAt() <= l.createdAt()) throw new Problem("Повреждена ссылка.");
      validateCode(l.code(), s.nextCode);
      Validation.url(l.url(), 1_000_000);
    }
  }

  private static void validateCode(String code, long next) {
    try {
      long value = Long.parseLong(code, 36);
      if (value < 1 || value >= next || !Long.toString(value, 36).equals(code))
        throw new NumberFormatException();
    } catch (NumberFormatException e) {
      throw new Problem("Повреждён счётчик кодов.", e);
    }
  }

  @Override
  public synchronized void close() {
    if (!closed) {
      closed = true;
      release();
    }
  }

  private void release() {
    try {
      if (lock != null) lock.release();
    } catch (IOException e) {
      System.err.println("Не удалось освободить блокировку: " + e.getMessage());
    } finally {
      try {
        if (lockChannel != null) lockChannel.close();
      } catch (IOException e) {
        System.err.println("Не удалось закрыть блокировку: " + e.getMessage());
      }
    }
  }
}
