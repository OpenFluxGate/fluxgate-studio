package org.fluxgate.studio.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Compares the payload of a tool with a stored expectation, the golden file. Golden files live in
 * the test resources below the folder golden, one JSON file per case. The time of the fetch differs
 * on every run, so it is checked for its form and for being recent and then replaced by a fixed
 * text before the comparison. The system property golden.update names the files that a run may
 * write, as the beginning of their names, for example the name of a tool. Of these a run writes the
 * ones that are missing or differ and leaves all others alone. A test that wrote a file fails, so a
 * build is never green with an expectation that nobody has read. Nothing is written where the
 * variable CI is set.
 */
public final class Golden {

  public static final String FETCHED_AT_PLACEHOLDER = "FETCHED-AT";

  private static final String FOLDER = "golden/";
  private static final DefaultIndenter LINES = new DefaultIndenter("  ", "\n");
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .defaultPrettyPrinter(
              new DefaultPrettyPrinter(
                      Separators.createDefaultInstance()
                          .withObjectNameValueSpacing(Separators.Spacing.AFTER)
                          .withObjectEmptySeparator("")
                          .withArrayEmptySeparator(""))
                  .withObjectIndenter(LINES)
                  .withArrayIndenter(LINES))
          .enable(SerializationFeature.INDENT_OUTPUT)
          .build();

  private Golden() {}

  /** The name is the file name without its ending. Tool name, a dot and the case make a name. */
  public static void assertMatches(String name, JsonNode payload) {
    assertStored(name, normalize(payload));
  }

  /** Like the method above, for a document that is the same on every run. */
  public static void assertStored(String name, JsonNode document) {
    String actual = layout(document);
    String expected = read(name);
    if (!actual.equals(expected) && mayWrite(name)) {
      write(name, actual);
      fail(
          "The golden file %s.json was written. Read the difference, then run the test again"
              + " without the switch",
          name);
    }
    assertThat(expected)
        .as(
            "golden file %s.json. Create it once with the system property golden.update set to"
                + " the beginning of its name and read what was written",
            name)
        .isNotNull();
    assertThat(actual).as("payload against the golden file %s", name).isEqualTo(expected);
  }

  private static boolean mayWrite(String name) {
    String names = System.getProperty("golden.update", "");
    return !names.isEmpty() && name.startsWith(names) && System.getenv("CI") == null;
  }

  /** The text of a file without the line break at its end. */
  static String layout(JsonNode tree) {
    return JSON.writeValueAsString(tree);
  }

  /** Checks the time of the fetch and replaces it, so that two runs give the same tree. */
  public static JsonNode normalize(JsonNode payload) {
    ObjectNode copy = (ObjectNode) payload.deepCopy();
    JsonNode meta = copy.path("meta");
    assertThat(meta.isObject()).as("the payload has the member meta").isTrue();
    String fetchedAt = meta.path("fetchedAt").asString("");
    assertThat(fetchedAt).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z");
    assertThat(Duration.between(Instant.parse(fetchedAt), Instant.now()).abs())
        .as("the time of the fetch is the time of the call")
        .isLessThan(Duration.ofMinutes(2));
    ((ObjectNode) meta).put("fetchedAt", FETCHED_AT_PLACEHOLDER);
    return copy;
  }

  /** The expectation in the layout of a file, or null when there is no file with this name. */
  private static String read(String name) {
    try (InputStream in = Golden.class.getResourceAsStream("/" + FOLDER + name + ".json")) {
      return in == null ? null : layout(JSON.readTree(in.readAllBytes()));
    } catch (IOException e) {
      throw new IllegalStateException("The golden file " + name + " cannot be read", e);
    }
  }

  private static void write(String name, String actual) {
    Path file = Path.of("src", "test", "resources", FOLDER, name + ".json");
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(file, actual + "\n", StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException("The golden file " + name + " cannot be written", e);
    }
  }
}
