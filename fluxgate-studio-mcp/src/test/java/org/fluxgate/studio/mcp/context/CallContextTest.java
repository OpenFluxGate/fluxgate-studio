package org.fluxgate.studio.mcp.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.common.McpTransportContext;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fluxgate.studio.mcp.context.UpstreamAccess.FailureKind;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.function.ServerRequest;
import tools.jackson.databind.json.JsonMapper;

/** The values of the transport context and the extractor that fills it. */
class CallContextTest {

  private static final String TOKEN_A = "token-a.header.payload-signature-of-the-caller";
  private static final String TOKEN_B = "token-b.header.payload-signature-for-the-admin-api";
  private static final Instant EXPIRY = Instant.parse("2030-01-01T00:00:00Z");

  private static JwtAuthenticationToken authentication(String subject, String authorizedParty) {
    Jwt.Builder jwt =
        Jwt.withTokenValue(TOKEN_A)
            .header("alg", "RS256")
            .subject(subject)
            .issuedAt(EXPIRY.minusSeconds(300))
            .expiresAt(EXPIRY);
    if (authorizedParty != null) {
      jwt.claim("azp", authorizedParty);
    }
    return new JwtAuthenticationToken(
        jwt.build(),
        List.of(
            new SimpleGrantedAuthority("SCOPE_studio.read"),
            new SimpleGrantedAuthority("SCOPE_openid"),
            new SimpleGrantedAuthority("ROLE_other")));
  }

  private static ServerRequest request(MockHttpServletRequest servletRequest) {
    return ServerRequest.create(servletRequest, List.of());
  }

  @Test
  void theCallerIsReadFromTheValidatedTokenWithoutTheToken() {
    Caller caller = Caller.from(authentication("user-1", "ai-app"));
    assertThat(caller.subject()).isEqualTo("user-1");
    assertThat(caller.clientId()).isEqualTo("ai-app");
    assertThat(caller.scopes()).containsExactlyInAnyOrder("studio.read", "openid");
    assertThat(caller.expiresAt()).isEqualTo(EXPIRY);
    assertThat(caller.toString()).doesNotContain(TOKEN_A).contains("user-1");
    assertThat(Caller.from(authentication("user-1", null)).clientId()).isNull();
  }

  @Test
  void aCallerNeedsASubjectAndItsScopesCannotBeChanged() {
    assertThatThrownBy(() -> new Caller(null, "c", Set.of(), EXPIRY))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Caller("  ", "c", Set.of(), EXPIRY))
        .isInstanceOf(IllegalArgumentException.class);
    Set<String> scopes = new HashSet<>(Set.of("a"));
    Caller caller = new Caller("user-1", null, scopes, null);
    scopes.add("b");
    assertThat(caller.scopes()).containsExactly("a");
    assertThatThrownBy(() -> caller.scopes().add("c"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(new Caller("user-1", null, null, null).scopes()).isEmpty();
  }

  @Test
  void noStringFormOfTheUpstreamAccessHoldsTheToken() {
    UpstreamAccess granted = UpstreamAccess.granted(TOKEN_B);
    assertThat(granted).isInstanceOf(UpstreamAccess.Granted.class);
    assertThat(((UpstreamAccess.Granted) granted).token()).isEqualTo(TOKEN_B);
    assertThat(granted.toString()).isEqualTo("UpstreamAccess[granted]");
    assertThat(String.valueOf(CallContext.of(null, granted))).doesNotContain(TOKEN_B);
    assertThat(Map.of("access", granted).toString()).doesNotContain(TOKEN_B);

    UpstreamAccess failed = UpstreamAccess.failed(FailureKind.UNAVAILABLE);
    assertThat(failed).isEqualTo(new UpstreamAccess.Failed(FailureKind.UNAVAILABLE));
    assertThat(failed.toString()).isEqualTo("UpstreamAccess[failed UNAVAILABLE]");
    assertThat(UpstreamAccess.failed(FailureKind.MISCONFIGURED).toString())
        .isEqualTo("UpstreamAccess[failed MISCONFIGURED]");
  }

  @Test
  void aJsonMapperCannotShowTheToken() {
    UpstreamAccess granted = UpstreamAccess.granted(TOKEN_B);
    String json;
    try {
      json = JsonMapper.builder().build().writeValueAsString(granted);
    } catch (RuntimeException refused) {
      json = "";
    }
    assertThat(json).doesNotContain(TOKEN_B);
  }

  @Test
  void anAccessNeedsItsValue() {
    assertThatThrownBy(() -> UpstreamAccess.granted(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> UpstreamAccess.granted(" "))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> UpstreamAccess.failed(null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theContextGivesBackWhatWasPutIn() {
    Caller caller = new Caller("user-1", "ai-app", Set.of("studio.read"), EXPIRY);
    UpstreamAccess access = UpstreamAccess.granted(TOKEN_B);
    McpTransportContext context = CallContext.of(caller, access);
    assertThat(CallContext.caller(context)).containsSame(caller);
    assertThat(CallContext.upstreamAccess(context)).containsSame(access);

    McpTransportContext callerOnly = CallContext.of(caller, null);
    assertThat(CallContext.caller(callerOnly)).containsSame(caller);
    assertThat(CallContext.upstreamAccess(callerOnly)).isEmpty();
  }

  @Test
  void anEmptyOrForeignContextGivesNothing() {
    assertThat(CallContext.of(null, null)).isSameAs(McpTransportContext.EMPTY);
    assertThat(CallContext.caller(McpTransportContext.EMPTY)).isEmpty();
    assertThat(CallContext.upstreamAccess(McpTransportContext.EMPTY)).isEmpty();
    assertThat(CallContext.caller(null)).isEmpty();
    assertThat(CallContext.upstreamAccess(null)).isEmpty();
    McpTransportContext foreign =
        McpTransportContext.create(
            Map.of(CallContext.CALLER_KEY, "a text", CallContext.UPSTREAM_ACCESS_KEY, 42));
    assertThat(CallContext.caller(foreign)).isEmpty();
    assertThat(CallContext.upstreamAccess(foreign)).isEmpty();
  }

  @Test
  void theExtractorReadsTheCallerFromThePrincipalAndTheAccessBoundToTheRequest() {
    CallContextExtractor extractor = new CallContextExtractor();
    MockHttpServletRequest servletRequest = new MockHttpServletRequest("POST", "/mcp");
    servletRequest.setUserPrincipal(authentication("user-7", "ai-app"));
    UpstreamAccess access = UpstreamAccess.granted(TOKEN_B);
    CallContextExtractor.bind(servletRequest, access);

    McpTransportContext context = extractor.extract(request(servletRequest));
    assertThat(CallContext.caller(context).map(Caller::subject)).contains("user-7");
    assertThat(CallContext.upstreamAccess(context)).containsSame(access);
    assertThat(String.valueOf(context)).doesNotContain(TOKEN_A).doesNotContain(TOKEN_B);
  }

  @Test
  void theExtractorGivesAnEmptyContextWithoutAnAuthenticatedJwt() {
    CallContextExtractor extractor = new CallContextExtractor();
    MockHttpServletRequest anonymous = new MockHttpServletRequest("POST", "/mcp");
    assertThat(extractor.extract(request(anonymous))).isSameAs(McpTransportContext.EMPTY);

    MockHttpServletRequest otherPrincipal = new MockHttpServletRequest("POST", "/mcp");
    otherPrincipal.setUserPrincipal(new TestingAuthenticationToken("someone", "secret", "ROLE_x"));
    assertThat(CallContext.caller(extractor.extract(request(otherPrincipal)))).isEmpty();

    MockHttpServletRequest notAuthenticated = new MockHttpServletRequest("POST", "/mcp");
    JwtAuthenticationToken token = authentication("user-8", "ai-app");
    token.setAuthenticated(false);
    notAuthenticated.setUserPrincipal(token);
    assertThat(CallContext.caller(extractor.extract(request(notAuthenticated)))).isEmpty();
  }
}
