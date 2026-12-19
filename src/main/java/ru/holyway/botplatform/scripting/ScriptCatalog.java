package ru.holyway.botplatform.scripting;

import org.springframework.stereotype.Service;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.storage.CatalogStore;
import ru.holyway.botplatform.storage.CatalogStore.Entry;
import ru.holyway.botplatform.storage.Ids;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class ScriptCatalog {
  public record Item(String id, String revision, boolean personal, String title,
                     String description, String engine, int chats) { }

  private final CatalogStore store;
  private final ScriptRuntime runtime;

  public ScriptCatalog(CatalogStore store, ScriptRuntime runtime, ExamplesCatalog examples) {
    this.store = store;
    this.runtime = runtime;
    // Only bootstrap once. Deleting a built-in template must survive a restart.
    if (!store.seeded()) {
      for (var e : examples.all()) {
        store.save(new Entry(e.id(), e.id(), 0, false, e.title(), e.description(),
            e.engine(), e.source()));
      }
      store.markSeeded();
    }
  }

  public Optional<Entry> find(long user, String id) {
    return store.find(id).filter(e -> !e.personal() || e.author() == user);
  }

  public Entry save(Entry previous, long author, boolean personal, String title,
                    String description, String engine, String source) {
    Entry entry = new Entry(previous == null ? Ids.newId() : previous.id(), Ids.newId(),
        previous == null ? author : previous.author(), personal, title, description, engine, source);
    store.save(entry);
    return entry;
  }

  public void delete(Entry entry) {
    store.delete(entry.id());
  }

  /** Count distinct current chats, so reinstalling a copy cannot inflate its rank. */
  public List<Item> search(long user, String query) {
    String[] terms = normalize(query).strip().split("\\s+");
    Map<String, Set<String>> installs = new HashMap<>();
    List<Entry> entries = store.visible(user);
    for (var script : runtime.all()) {
      ScriptRecord r = script.record();
      if (r.origin() != null && r.origin().startsWith("catalog:")) {
        installs.computeIfAbsent(r.origin(), k -> new HashSet<>()).add(r.chatId());
      }
    }
    return entries.stream().filter(e -> {
      String text = normalize(e.title() + " " + e.description() + " " + e.engine());
      return Arrays.stream(terms).allMatch(text::contains);
    }).map(e -> new Item(e.id(), e.revision(), e.personal(), e.title(), e.description(),
        e.engine(), installs.getOrDefault(e.origin(), Set.of()).size()))
        .sorted(Comparator.comparingInt(Item::chats).reversed()
            .thenComparing(Item::title, String.CASE_INSENSITIVE_ORDER).thenComparing(Item::id))
        .toList();
  }

  private static String normalize(String text) {
    return text == null ? "" : text.toLowerCase(Locale.ROOT).replace('ё', 'е');
  }
}
