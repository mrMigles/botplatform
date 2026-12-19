package ru.holyway.botplatform.storage;

import java.util.List;
import java.util.Optional;

/** Public templates and private snapshots never reference the original chat or its secrets. */
public interface CatalogStore {
  record Entry(String id, String revision, long author, boolean personal, String title,
               String description, String engine, String source) {
    /** Capture who installed the copy before a later edit transfers ownership. */
    public String originFor(long installer) {
      return author == installer ? origin() + ":self" : origin();
    }

    public String origin() {
      return "catalog:" + id;
    }
  }

  /** Search metadata only. Fetch the source with find after selection. */
  List<Entry> visible(long user);
  Optional<Entry> find(String id);
  void save(Entry entry);
  void delete(String id);
  boolean seeded();
  void markSeeded();
}
