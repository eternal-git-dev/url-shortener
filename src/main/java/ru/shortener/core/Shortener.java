package ru.shortener.core;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Use cases. All collaborators are injected; no filesystem or UI dependencies. */
public final class Shortener {
  private final Store store;
  private final Policy policy;
  private final Clock clock;
  private final Browser browser;

  public Shortener(Store store, Policy policy, Clock clock, Browser browser) {
    this.store = store;
    this.policy = policy;
    this.clock = clock;
    this.browser = browser;
  }

  public synchronized UUID currentUser() {
    return store.transact(s -> s.selected);
  }

  public synchronized void newUser() {
    store.transact(
        s -> {
          s.selected = null;
          return null;
        });
  }

  public synchronized void useUser(UUID id) {
    store.transact(
        s -> {
          if (!s.users.containsKey(id))
            throw new Problem("UUID не найден. Новый пользователь появляется при create.");
          s.selected = id;
          return null;
        });
  }

  public synchronized Link create(String url, Long requestedLimit) {
    Validation.url(url, policy.maxUrlLength());
    long limit =
        Validation.limit(
            requestedLimit == null ? policy.defaultLimit() : requestedLimit, policy.maxLimit());
    sweep();
    return store.transact(
        s -> {
          if (s.nextCode == Long.MAX_VALUE)
            throw new Problem("Пространство кодов исчерпано. Новые ссылки не создаются.");
          if (s.selected == null) {
            UUID id;
            do {
              id = UUID.randomUUID();
            } while (s.users.containsKey(id));
            s.selected = id;
            s.users.put(id, new ArrayList<>());
          }
          String code = Long.toString(s.nextCode++, 36);
          long now = clock.millis();
          Link link =
              new Link(
                  code,
                  s.selected,
                  url,
                  limit,
                  0,
                  now,
                  Math.addExact(now, policy.ttl().toMillis()));
          s.links.put(code, link);
          return link;
        });
  }

  public synchronized List<Link> list() {
    sweep();
    return store.transact(
        s -> s.links.values().stream().filter(l -> l.owner().equals(s.selected)).toList());
  }

  public synchronized List<Notice> notifications() {
    return store.transact(
        s -> s.selected == null ? List.of() : List.copyOf(s.users.get(s.selected)));
  }

  public synchronized void setLimit(String input, long limit) {
    Validation.limit(limit, policy.maxLimit());
    sweep();
    store.transact(
        s -> {
          Link link = owned(s, code(input));
          if (limit < link.visits())
            throw new Problem(
                "Новый лимит меньше уже использованных переходов: " + link.visits() + ".");
          s.links.put(link.code(), link.withLimit(limit));
          if (limit == link.visits() && link.limit() > link.visits())
            notice(s, link, "LIMIT", "Лимит переходов исчерпан. Ссылка заблокирована.");
          return null;
        });
  }

  public synchronized void setUrl(String input, String url) {
    Validation.url(url, policy.maxUrlLength());
    sweep();
    store.transact(
        s -> {
          Link link = owned(s, code(input));
          s.links.put(link.code(), link.withUrl(url));
          return null;
        });
  }

  public synchronized void delete(String input) {
    sweep();
    store.transact(
        s -> {
          s.links.remove(owned(s, code(input)).code());
          return null;
        });
  }

  /** Reserves durably before invoking the browser. A reported launch failure refunds the slot. */
  public synchronized void open(String input) {
    sweep();
    String code = code(input);
    store.transact(
        s -> {
          available(s, code);
          return null;
        });
    browser.checkAvailable();
    Reservation reservation =
        store.transact(
            s -> {
              Link link = available(s, code);
              Link updated = link.withVisits(link.visits() + 1);
              s.links.put(code, updated);
              long noticeId =
                  updated.visits() == updated.limit()
                      ? notice(
                          s,
                          updated,
                          "LIMIT",
                          "Лимит переходов исчерпан. Следующий переход заблокирован.")
                      : 0;
              return new Reservation(link, noticeId);
            });
    try {
      browser.browse(URI.create(reservation.before().url()));
    } catch (IOException | RuntimeException e) {
      try {
        store.transact(
            s -> {
              s.links.put(code, reservation.before());
              s.users
                  .get(reservation.before().owner())
                  .removeIf(n -> n.id() == reservation.noticeId());
              return null;
            });
      } catch (RuntimeException refundFailure) {
        throw new Problem(
            "Браузер не открылся, восстановить счётчик не удалось. Переход зарезервирован. Проверьте хранилище.",
            refundFailure);
      }
      throw new Problem("Не удалось открыть браузер. Переход не списан: " + e.getMessage(), e);
    }
  }

  public synchronized int sweep() {
    long now = clock.millis();
    return store.transact(
        s -> {
          List<Link> expired = s.links.values().stream().filter(l -> now >= l.expiresAt()).toList();
          for (Link link : expired) {
            notice(s, link, "EXPIRED", "Срок действия истёк. Ссылка автоматически удалена.");
            s.links.remove(link.code());
          }
          return expired.size();
        });
  }

  public String shortUrl(Link link) {
    return policy.baseUrl() + link.code();
  }

  private String code(String input) {
    if (input == null) throw new Problem("Укажите короткую ссылку или код.");
    String value =
        input.startsWith(policy.baseUrl()) ? input.substring(policy.baseUrl().length()) : input;
    if (!value.matches("[1-9a-z][0-9a-z]{0,12}"))
      throw new Problem("Некорректная короткая ссылка. Используйте её целиком или код из list.");
    return value;
  }

  private Link existing(State state, String code) {
    Link link = state.links.get(code);
    if (link != null) return link;
    boolean expired =
        state.users.values().stream()
            .flatMap(List::stream)
            .anyMatch(n -> n.code().equals(code) && n.kind().equals("EXPIRED"));
    throw new Problem(
        expired
            ? "Срок действия истёк. Ссылка удалена."
            : "Ссылка не найдена или удалена владельцем.");
  }

  private Link available(State state, String code) {
    Link link = existing(state, code);
    if (clock.millis() >= link.expiresAt())
      throw new Problem("Срок действия истёк. Ссылка недоступна.");
    if (link.visits() >= link.limit())
      throw new Problem("Лимит переходов исчерпан. Ссылка заблокирована.");
    return link;
  }

  private Link owned(State state, String code) {
    Link link = existing(state, code);
    if (!link.owner().equals(state.selected))
      throw new Problem("Доступ запрещён: изменить или удалить ссылку может только владелец.");
    return link;
  }

  private long notice(State state, Link link, String kind, String message) {
    if (state.nextNotice == Long.MAX_VALUE)
      throw new Problem("Пространство уведомлений исчерпано.");
    long id = state.nextNotice++;
    state.users.get(link.owner()).add(new Notice(id, link.code(), kind, clock.millis(), message));
    return id;
  }

  private record Reservation(Link before, long noticeId) {}
}
