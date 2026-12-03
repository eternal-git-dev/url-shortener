package ru.shortener.ui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ru.shortener.core.Link;
import ru.shortener.core.Notice;
import ru.shortener.core.Problem;
import ru.shortener.core.Shortener;

public final class Cli {
  private final Shortener service;
  private final PrintWriter out;
  private final Map<UUID, Long> shown = new HashMap<>();

  public Cli(Shortener service, PrintWriter out) {
    this.service = service;
    this.out = out;
  }

  public void run(BufferedReader input) throws IOException {
    out.println(
        "Сокращатель ссылок. help - команды, exit - выход. UUID сохраняется автоматически.");
    tick();
    while (true) {
      out.print("short> ");
      out.flush();
      String line = input.readLine();
      if (line == null || !execute(line)) break;
    }
    out.println("До свидания. Данные сохранены.");
    out.flush();
  }

  public synchronized boolean execute(String line) {
    try {
      List<String> args = tokenize(line);
      if (args.isEmpty()) return true;
      service.sweep();
      String command = args.get(0);
      switch (command) {
        case "help" -> {
          count(args, 1);
          out.println(HELP);
        }
        case "exit", "quit" -> {
          count(args, 1);
          return false;
        }
        case "create" -> {
          if (args.size() != 2 && args.size() != 3)
            throw new Problem("Пример: create https://example.com 3");
          Link link = service.create(args.get(1), args.size() == 3 ? number(args.get(2)) : null);
          out.println("UUID владельца: " + link.owner());
          print(link);
        }
        case "open" -> {
          count(args, 2);
          service.open(args.get(1));
          out.println("URL передан браузеру.");
        }
        case "list" -> {
          count(args, 1);
          List<Link> links = service.list();
          if (links.isEmpty())
            out.println(
                "У текущего пользователя нет активных ссылок. Создайте: create https://example.com");
          links.forEach(this::print);
        }
        case "limit" -> {
          count(args, 3);
          service.setLimit(args.get(1), number(args.get(2)));
          out.println("Лимит изменён.");
        }
        case "url" -> {
          count(args, 3);
          service.setUrl(args.get(1), args.get(2));
          out.println("Исходный URL изменён. Счётчик и TTL сохранены.");
        }
        case "delete" -> {
          count(args, 2);
          service.delete(args.get(1));
          out.println("Ссылка удалена.");
        }
        case "whoami" -> {
          count(args, 1);
          out.println(
              service.currentUser() == null
                  ? "UUID появится при первом успешном create."
                  : service.currentUser());
        }
        case "user" -> {
          count(args, 2);
          if (args.get(1).equals("new")) {
            service.newUser();
            out.println("Новый профиль выбран. UUID появится при create.");
          } else {
            String value = args.get(1);
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value))
              throw new Problem("Укажите полный UUID из 36 символов.");
            service.useUser(id);
            out.println("Текущий UUID: " + id);
          }
        }
        case "notifications" -> {
          count(args, 1);
          List<Notice> notices = service.notifications();
          if (notices.isEmpty()) out.println("Уведомлений нет.");
          notices.forEach(this::printNotice);
          markShown(notices);
        }
        default -> {
          if (args.size() == 1
              && (command.contains("://") || command.matches("[1-9a-z][0-9a-z]{0,12}"))) {
            service.open(command);
            out.println("URL передан браузеру.");
          } else throw new Problem("Неизвестная команда. Введите help.");
        }
      }
    } catch (Problem e) {
      out.println("Ошибка: " + e.getMessage());
    } catch (IllegalArgumentException e) {
      out.println("Ошибка: проверьте число или UUID. Примеры: help.");
    }
    announce();
    out.flush();
    return true;
  }

  public synchronized void tick() {
    service.sweep();
    announce();
    out.flush();
  }

  public synchronized void backgroundError(RuntimeException error) {
    out.println("Ошибка автоудаления: " + error.getMessage() + " Повтор при следующем цикле.");
    out.flush();
  }

  private void announce() {
    UUID user = service.currentUser();
    if (user == null) return;
    List<Notice> notices = service.notifications();
    long last = shown.getOrDefault(user, 0L);
    notices.stream().filter(n -> n.id() > last).forEach(this::printNotice);
    markShown(notices);
  }

  private void markShown(List<Notice> notices) {
    UUID user = service.currentUser();
    if (user != null) shown.put(user, notices.stream().mapToLong(Notice::id).max().orElse(0));
  }

  private void printNotice(Notice notice) {
    out.println(
        "Уведомление ["
            + notice.code()
            + "] "
            + Instant.ofEpochMilli(notice.time())
            + ": "
            + notice.message());
  }

  private void print(Link link) {
    out.println(
        service.shortUrl(link)
            + " -> "
            + link.url()
            + " | переходы "
            + link.visits()
            + "/"
            + link.limit()
            + " | истекает "
            + Instant.ofEpochMilli(link.expiresAt())
            + (link.visits() >= link.limit() ? " | ЗАБЛОКИРОВАНА" : ""));
  }

  private static void count(List<String> args, int expected) {
    if (args.size() != expected) throw new Problem("Неверное число аргументов. Введите help.");
  }

  private static long number(String value) {
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      throw new Problem("Ожидается целое число в допустимых границах.", e);
    }
  }

  static List<String> tokenize(String line) {
    List<String> tokens = new ArrayList<>();
    StringBuilder token = new StringBuilder();
    boolean quoted = false;
    for (char c : line.toCharArray()) {
      if (c == '"') quoted = !quoted;
      else if (Character.isWhitespace(c) && !quoted) {
        if (!token.isEmpty()) {
          tokens.add(token.toString());
          token.setLength(0);
        }
      } else token.append(c);
    }
    if (quoted) throw new Problem("Не закрыта двойная кавычка.");
    if (!token.isEmpty()) tokens.add(token.toString());
    return tokens;
  }

  public static final String HELP =
      """
      Команды:
        create <URL> [лимит]    Создать ссылку. UUID создаётся при первом create.
        open <ссылка|код>       Открыть исходный URL в браузере.
        <короткая ссылка>       Можно ввести ссылку без команды open.
        list                    Мои ссылки, счётчики и время истечения (UTC).
        limit <ссылка|код> <N>   Изменить общий лимит, N не меньше использованных переходов.
        url <ссылка|код> <URL>   Изменить исходный URL, сохранив TTL и счётчик.
        delete <ссылка|код>      Удалить свою ссылку без возможности восстановления.
        whoami                  Показать текущий UUID.
        user new                Новый профиль. UUID появится при следующем create.
        user <UUID>             Выбрать существующего пользователя по его UUID.
        notifications           История уведомлений текущего пользователя.
        help                    Эта справка.
        exit                    Сохранить данные и выйти (EOF тоже завершает работу).
      Примеры:
        create https://example.com/path?a=1&b=2 3
        open https://sho.rt/1
        limit 1 5
        url 1 https://example.org
      TTL задаётся приложением через config/application.properties, не командой пользователя.
      Короткие ссылки работают внутри CLI. HTTP-сервер и публичный редирект не предусмотрены.
      UUID - ключ доступа без пароля. Сохраняйте его и не передавайте посторонним.
      """;
}
