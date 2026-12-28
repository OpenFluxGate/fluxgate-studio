package org.fluxgate.studio.mcp.support;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads captured answers of the Admin API 0.6.1 from the test resources. A fixture is the body
 * file, byte for byte as it was captured, plus what its meta file says about the request and the
 * answer. The name is the file name without its ending, for example me.user.
 */
public final class Fixtures {

  public static final String FOLDER = "/fixtures/admin-api-0.6.1/";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Map<String, Fixture> LOADED = new ConcurrentHashMap<>();

  private Fixtures() {}

  /**
   * One captured answer. The path has no query. The query is the raw text after the question mark
   * or null. Headers that matter for a client are the content type and the challenge.
   */
  public record Fixture(
      String name,
      String method,
      String path,
      String query,
      int status,
      String contentType,
      String challenge,
      byte[] body) {

    public JsonNode json() {
      return JSON.readTree(body);
    }
  }

  public static Fixture load(String name) {
    return LOADED.computeIfAbsent(name, Fixtures::read);
  }

  private static Fixture read(String name) {
    JsonNode meta = JSON.readTree(bytes("_meta/" + name + ".meta.json"));
    String target = meta.path("path").asString();
    int mark = target.indexOf('?');
    JsonNode headers = meta.path("headers");
    return new Fixture(
        name,
        meta.path("method").asString(),
        mark < 0 ? target : target.substring(0, mark),
        mark < 0 ? null : target.substring(mark + 1),
        meta.path("status").asInt(),
        headers.path("content-type").isString() ? headers.path("content-type").asString() : null,
        headers.path("www-authenticate").isString()
            ? headers.path("www-authenticate").asString()
            : null,
        bytes(meta.path("file").asString()));
  }

  private static byte[] bytes(String file) {
    try (InputStream in = Fixtures.class.getResourceAsStream(FOLDER + file)) {
      if (in == null) {
        throw new IllegalStateException(
            "Fixture file "
                + file
                + " is missing. Record the answer of the Admin API and add it with a meta file in"
                + " src/test/resources"
                + FOLDER);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new IllegalStateException("Fixture file " + file + " cannot be read", e);
    }
  }
}
