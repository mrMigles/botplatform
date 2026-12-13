package ru.holyway.botplatform.scripting;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;

/** Ready-made scripts shown in the web editor and in the inline query (@bot …) catalog. */
public class ExamplesCatalog {

  public record Example(String id, String title, String description, String engine,
                        String category, String source) {

    /** Text that creates the script when sent to a chat. */
    public String chatText() {
      return "js".equals(engine) ? "/js " + source : source;
    }
  }

  private final List<Example> examples;

  public ExamplesCatalog() {
    try (InputStream in = getClass().getResourceAsStream("/scripting/examples.json")) {
      examples = List.copyOf(new ObjectMapper().readValue(in, new TypeReference<List<Example>>() { }));
    } catch (IOException | IllegalArgumentException e) {
      throw new IllegalStateException("Could not load examples", e);
    }
  }

  public List<Example> all() {
    return examples;
  }

  public List<Example> search(String query) {
    if (query == null || query.isBlank()) {
      return examples;
    }
    String q = query.toLowerCase(Locale.ROOT).strip();
    return examples.stream().filter(e -> (e.title() + " " + e.description() + " " + e.category())
        .toLowerCase(Locale.ROOT).contains(q)).toList();
  }
}
