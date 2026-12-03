package ru.shortener.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Mutable transaction workspace. Never shared with callers outside the store transaction. */
public final class State {
  public int version = 1;
  public long nextCode = 1;
  public long nextNotice = 1;
  public UUID selected;
  public Map<UUID, List<Notice>> users = new LinkedHashMap<>();
  public Map<String, Link> links = new LinkedHashMap<>();

  public State copy() {
    State copy = new State();
    copy.version = version;
    copy.nextCode = nextCode;
    copy.nextNotice = nextNotice;
    copy.selected = selected;
    users.forEach((id, notices) -> copy.users.put(id, new ArrayList<>(notices)));
    copy.links.putAll(links);
    return copy;
  }
}
