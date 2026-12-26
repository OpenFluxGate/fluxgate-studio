package org.fluxgate.studio.mcp.upstream;

import java.util.List;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The call of the Admin API that tells what the caller may see. Of its answer only the roles and
 * the menus are read. The account name and the display name of the person are never read, so they
 * cannot travel on.
 */
@Component
public final class MeClient {

  private final AdminApiHttp http;

  public MeClient(AdminApiHttp http) {
    this.http = http;
  }

  /** What the Admin API reports for the bearer of the token. Both lists are cleaned text. */
  public record Access(List<String> roles, List<String> menus) {

    public Access {
      roles = List.copyOf(roles);
      menus = List.copyOf(menus);
    }
  }

  /** Asks the Admin API with the exchanged token of the caller as the bearer. */
  public Fetched<Access> me(String token) {
    return http.send(AdminApiHttp.call(AdminEndpoint.ME), token).map(MeClient::access);
  }

  // The allow list of this call. Every field that is not read here stays behind.
  private static Access access(JsonNode root) {
    JsonNode answer = UpstreamJson.rootObject(root, "me");
    return new Access(
        TextSanitizer.labels(
            UpstreamJson.texts(answer, "roles"), TextSanitizer.TAG_LIMIT, TextSanitizer.MAX_TAGS),
        TextSanitizer.labels(
            UpstreamJson.texts(answer, "menus"), TextSanitizer.TAG_LIMIT, TextSanitizer.MAX_TAGS));
  }
}
