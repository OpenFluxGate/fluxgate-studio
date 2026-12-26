package org.fluxgate.studio.mcp.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.exchange.TokenExchangeClient.Answer;
import org.fluxgate.studio.mcp.exchange.UpstreamTokenVerifier.Verdict;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.Mode;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;

/** The client of the token endpoint, the check of the returned token and the log text helper. */
class ExchangePartsTest {

  private static final Duration ONE_MINUTE = Duration.ofSeconds(60);

  private static Answer exchange(ExchangeFixture fixture, String subject, Script script) {
    fixture.issuer.script(subject, script);
    return fixture.client.exchange(fixture.issuer.mint(subject));
  }

  @Test
  void theAnswerOfTheTokenEndpointIsSortedIntoTheFourKinds() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      Answer issued = exchange(fixture, "part-issued", Script.user());
      assertThat(issued).isInstanceOf(Answer.Issued.class);
      String token = ((Answer.Issued) issued).accessToken();
      assertThat(StubIssuer.sha256(token))
          .isEqualTo(fixture.issuer.exchangesOf("part-issued").get(0).issuedTokenSha256());
      assertThat(issued.toString()).isEqualTo("Issued");

      assertThat(exchange(fixture, "part-invalid-token", Script.of(Mode.INVALID_TOKEN)))
          .isEqualTo(new Answer.SubjectRejected());
      assertThat(exchange(fixture, "part-invalid-grant", Script.of(Mode.INVALID_GRANT)))
          .isEqualTo(new Answer.SubjectRejected());

      assertThat(exchange(fixture, "part-token-value", Script.of(Mode.INVALID_TOKEN_VALUE)))
          .isEqualTo(new Answer.SubjectRejected());

      assertThat(exchange(fixture, "part-503", Script.of(Mode.SERVICE_UNAVAILABLE)))
          .isEqualTo(new Answer.Unavailable("the token endpoint answered with status 503"));
      assertThat(exchange(fixture, "part-500", Script.of(Mode.SERVER_ERROR)))
          .isEqualTo(new Answer.Unavailable("the token endpoint answered with status 500"));
      assertThat(exchange(fixture, "part-408", Script.of(Mode.REQUEST_TIMEOUT)))
          .isEqualTo(new Answer.Unavailable("the token endpoint answered with status 408"));
      assertThat(exchange(fixture, "part-425", Script.of(Mode.TOO_EARLY)))
          .isEqualTo(new Answer.Unavailable("the token endpoint answered with status 425"));
      assertThat(exchange(fixture, "part-429", Script.of(Mode.TOO_MANY_REQUESTS)))
          .isEqualTo(new Answer.Unavailable("the token endpoint answered with status 429"));
      assertThat(exchange(fixture, "part-reset", Script.of(Mode.CONNECTION_RESET)))
          .isInstanceOf(Answer.Unavailable.class);
      assertThat(fixture.exchanges("part-reset")).as("sent once more and not again").isEqualTo(2);

      assertThat(exchange(fixture, "part-unauthorized", Script.of(Mode.UNAUTHORIZED_CLIENT)))
          .isEqualTo(
              new Answer.Misconfigured(
                  "the token endpoint answered with status 400, error unauthorized_client,"
                      + " description Client not allowed to exchange"));
      assertThat(exchange(fixture, "part-audience", Script.of(Mode.CLIENT_NOT_IN_AUDIENCE)))
          .isEqualTo(
              new Answer.Misconfigured(
                  "the token endpoint answered with status 403, error access_denied,"
                      + " description Client is not within the token audience"));
      assertThat(exchange(fixture, "part-other-request", Script.of(Mode.OTHER_INVALID_REQUEST)))
          .isEqualTo(
              new Answer.Misconfigured(
                  "the token endpoint answered with status 400, error invalid_request,"
                      + " description Requested audience not available"));
      assertThat(exchange(fixture, "part-garbage", Script.of(Mode.GARBAGE)))
          .isEqualTo(new Answer.Misconfigured("the token endpoint answer holds no access token"));
      assertThat(exchange(fixture, "part-no-token", Script.of(Mode.NO_TOKEN)))
          .isEqualTo(new Answer.Misconfigured("the token endpoint answer holds no access token"));
      assertThat(exchange(fixture, "part-oversized", Script.of(Mode.OVERSIZED)))
          .isEqualTo(
              new Answer.Misconfigured("the token endpoint sent an answer that is too large"));
      assertThat(fixture.exchanges("part-oversized")).isEqualTo(1);
      assertThat(exchange(fixture, "part-redirect", Script.of(Mode.REDIRECT)))
          .isEqualTo(
              new Answer.Misconfigured(
                  "the token endpoint answered with status 302, error omitted,"
                      + " description omitted"));
    }
  }

  @Test
  void aSubjectTokenThatIsNoTokenIsRejectedByTheIssuer() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      assertThat(fixture.client.exchange("this-is-not-a-token"))
          .isEqualTo(new Answer.SubjectRejected());
      String expired = fixture.issuer.mint(fixture.issuer.token("part-expired").expiresIn(-30));
      assertThat(fixture.client.exchange(expired)).isEqualTo(new Answer.SubjectRejected());
    }
  }

  @Test
  void wrongClientCredentialsPointToAMistakeInTheSetup() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      StubIssuer issuer = fixture.issuer;
      var exchange = fixture.properties.exchange();
      var wrong =
          new StudioMcpProperties.Exchange(
              exchange.tokenEndpoint(),
              exchange.clientId(),
              "a-wrong-secret",
              exchange.audience(),
              exchange.allowedRoles(),
              exchange.connectTimeout(),
              exchange.readTimeout(),
              exchange.cacheMax());
      TokenExchangeClient client = new TokenExchangeClient(wrong, fixture.http);
      Answer answer = client.exchange(issuer.mint("part-wrong-secret"));
      assertThat(answer).isInstanceOf(Answer.Misconfigured.class);
      assertThat(((Answer.Misconfigured) answer).reason())
          .startsWith("the token endpoint answered with status 401, error invalid_client")
          .doesNotContain("a-wrong-secret");
      assertThat(issuer.exchangesOf("part-wrong-secret").get(0).clientAuthentication())
          .isEqualTo("basic with wrong credentials");
    }
  }

  @Test
  void anotherClientIdIsSentAsConfigured() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      var exchange = fixture.properties.exchange();
      var other =
          new StudioMcpProperties.Exchange(
              exchange.tokenEndpoint(),
              "another client:with + and %",
              exchange.clientSecret(),
              exchange.audience(),
              exchange.allowedRoles(),
              exchange.connectTimeout(),
              exchange.readTimeout(),
              exchange.cacheMax());
      assertThat(
              new TokenExchangeClient(other, fixture.http)
                  .exchange(fixture.issuer.mint("part-other-client")))
          .as("the stub knows one client only")
          .isInstanceOf(Answer.Misconfigured.class);
      assertThat(fixture.issuer.exchangesOf("part-other-client").get(0).clientAuthentication())
          .isEqualTo("basic with another client and the right secret");
    }
  }

  @Test
  void anAnswerThatDoesNotEndIsUnavailableWithinTheTwoTimeoutsAndItsConnectionIsClosed()
      throws Exception {
    AuthorizationServerHttp http =
        new AuthorizationServerHttp(Duration.ofMillis(300), Duration.ofMillis(500));
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "part-stalled";
      fixture.issuer.script(subject, Script.of(Mode.STALLED_BODY));
      String token = fixture.issuer.mint(subject);
      int abandoned = fixture.issuer.abandonedAnswers();
      long started = System.nanoTime();
      Answer answer = new TokenExchangeClient(fixture.properties.exchange(), http).exchange(token);
      assertThat(answer)
          .isEqualTo(
              new Answer.Unavailable("the token endpoint gave no answer, HttpTimeoutException"));
      assertThat(fixture.exchanges(subject)).as("not sent again after a time limit").isEqualTo(1);

      UpstreamTokenVerifier verifier =
          new UpstreamTokenVerifier(
              new SigningKeys(fixture.issuer.jwkSetUri(), http), fixture.properties, fixture.clock);
      String upstream = fixture.issuer.mint(upstream(fixture, subject));
      fixture.issuer.keySetStalling(true);
      try {
        assertThat(verifier.verify(upstream, subject)).isEqualTo(new Verdict.KeysUnavailable());
      } finally {
        fixture.issuer.keySetStalling(false);
      }
      assertThat(Duration.ofNanos(System.nanoTime() - started))
          .as("the stub goes on for %s", StubIssuer.STALL)
          .isLessThan(Duration.ofSeconds(10));
      for (int i = 0; i < 100 && fixture.issuer.abandonedAnswers() < abandoned + 2; i++) {
        Thread.sleep(50);
      }
      assertThat(fixture.issuer.abandonedAnswers())
          .as("both connections were closed when the time was over")
          .isEqualTo(abandoned + 2);
    } finally {
      http.close();
    }
  }

  @Test
  void anAnswerThatIsTooLargeIsNotReadToItsEnd() throws Exception {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      int abandoned = fixture.issuer.abandonedAnswers();
      assertThat(exchange(fixture, "part-endless", Script.of(Mode.ENDLESS_BODY)))
          .isEqualTo(
              new Answer.Misconfigured("the token endpoint sent an answer that is too large"));
      for (int i = 0; i < 100 && fixture.issuer.abandonedAnswers() == abandoned; i++) {
        Thread.sleep(50);
      }
      assertThat(fixture.issuer.abandonedAnswers())
          .as("the connection was closed although the stub goes on for %s", StubIssuer.STALL)
          .isEqualTo(abandoned + 1);
    }
  }

  @Test
  void anInterruptedExchangeGivesUpAtOnceAndIsNotSentAgain() throws Exception {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "part-interrupted";
      fixture.issuer.script(subject, Script.user().withDelay(Duration.ofSeconds(2)));
      String token = fixture.issuer.mint(subject);
      AtomicReference<Answer> answer = new AtomicReference<>();
      AtomicBoolean stillInterrupted = new AtomicBoolean();
      Thread caller =
          Thread.ofPlatform()
              .start(
                  () -> {
                    answer.set(fixture.client.exchange(token));
                    stillInterrupted.set(Thread.currentThread().isInterrupted());
                  });
      for (int i = 0; i < 1000 && fixture.exchanges(subject) == 0; i++) {
        Thread.sleep(10);
      }
      caller.interrupt();
      caller.join(Duration.ofSeconds(10));
      assertThat(answer.get())
          .isEqualTo(
              new Answer.Unavailable("the token endpoint gave no answer, InterruptedIOException"));
      assertThat(stillInterrupted).isTrue();
      assertThat(fixture.exchanges(subject)).isEqualTo(1);
    }
  }

  @Test
  void anEndpointThatIsNotThereIsUnavailable() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      var exchange = fixture.properties.exchange();
      int unusedPort;
      try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
        unusedPort = socket.getLocalPort();
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
      var elsewhere =
          new StudioMcpProperties.Exchange(
              "http://127.0.0.1:" + unusedPort + "/token",
              exchange.clientId(),
              exchange.clientSecret(),
              exchange.audience(),
              exchange.allowedRoles(),
              exchange.connectTimeout(),
              exchange.readTimeout(),
              exchange.cacheMax());
      Answer answer =
          new TokenExchangeClient(elsewhere, fixture.http)
              .exchange(fixture.issuer.mint("part-nowhere"));
      assertThat(answer).isInstanceOf(Answer.Unavailable.class);
      assertThat(((Answer.Unavailable) answer).reason())
          .isEqualTo("the token endpoint gave no answer, ConnectException");
    }
  }

  private static Verdict verify(
      ExchangeFixture fixture, StubIssuer.TokenSpec spec, String subject) {
    return fixture.verifier.verify(fixture.issuer.mint(spec), subject);
  }

  private static StubIssuer.TokenSpec upstream(ExchangeFixture fixture, String subject) {
    return fixture
        .issuer
        .token(subject)
        .audience(StubIssuer.UPSTREAM_AUDIENCE)
        .scope(null)
        .realmRoles("user");
  }

  @Test
  void theReturnedTokenIsCheckedBeforeUse() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE, 10, List.of("user", "Viewer"))) {
      String subject = "part-verify";
      assertThat(verify(fixture, upstream(fixture, subject), subject))
          .isInstanceOf(Verdict.Accepted.class);
      assertThat(verify(fixture, upstream(fixture, subject).realmRoles("USER", "viewer"), subject))
          .isInstanceOf(Verdict.Accepted.class);
      assertThat(verify(fixture, upstream(fixture, subject).realmRoles(), subject))
          .isInstanceOf(Verdict.Accepted.class);
      assertThat(
              verify(fixture, upstream(fixture, subject).claim("realm_access", Map.of()), subject))
          .isInstanceOf(Verdict.Accepted.class);

      assertThat(verify(fixture, upstream(fixture, subject).expiresIn(-6), subject))
          .as("inside the configured skew of 10 seconds")
          .isInstanceOf(Verdict.Accepted.class);

      assertThat(verify(fixture, upstream(fixture, subject).realmRoles("user", "admin"), subject))
          .isEqualTo(
              new Verdict.Refused(
                  "the exchanged token carries 1 realm roles that are not allowed, [admin]"));
      assertThat(verify(fixture, upstream(fixture, subject), "another-subject"))
          .isEqualTo(
              new Verdict.Refused("the exchanged token names another subject than the caller"));

      for (StubIssuer.TokenSpec refused :
          List.of(
              upstream(fixture, subject).audience(TestEnvironment.PUBLIC_URL),
              upstream(fixture, subject).withoutAudience(),
              upstream(fixture, subject).withoutExpiry(),
              upstream(fixture, subject).expiresIn(-20),
              upstream(fixture, subject).notBeforeIn(14),
              upstream(fixture, subject).issuer("https://evil.example"),
              upstream(fixture, subject).key("rogue"),
              upstream(fixture, subject).algorithm("HS256"),
              upstream(fixture, subject).algorithm("RS512"),
              upstream(fixture, subject).algorithm("none"))) {
        Verdict verdict = verify(fixture, refused, subject);
        assertThat(verdict).isInstanceOf(Verdict.Refused.class);
        assertThat(((Verdict.Refused) verdict).reason())
            .startsWith("the exchanged token failed verification, ");
      }
      assertThat(fixture.verifier.verify("this-is-not-a-token", subject))
          .isInstanceOf(Verdict.Refused.class);
    }
  }

  @Test
  void realmRolesThatCannotBeReadRefuseTheToken() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "part-roles";
      Verdict.Refused unreadable =
          new Verdict.Refused("the realm roles of the exchanged token cannot be read");
      assertThat(
              verify(fixture, upstream(fixture, subject).claim("realm_access", "a text"), subject))
          .isEqualTo(unreadable);
      assertThat(
              verify(
                  fixture,
                  upstream(fixture, subject).claim("realm_access", Map.of("roles", "user")),
                  subject))
          .isEqualTo(unreadable);
      assertThat(
              verify(
                  fixture,
                  upstream(fixture, subject)
                      .claim("realm_access", Map.of("roles", List.of("user", 7))),
                  subject))
          .isEqualTo(unreadable);
    }
  }

  @Test
  void theReasonListsAtMostTenRolesAndNoRoleThatLooksLikeAToken() {
    try (ExchangeFixture fixture = new ExchangeFixture(ONE_MINUTE)) {
      String subject = "part-many-roles";
      String[] many = new String[13];
      for (int i = 0; i < many.length; i++) {
        many[i] = "role-" + i;
      }
      Verdict verdict = verify(fixture, upstream(fixture, subject).realmRoles(many), subject);
      assertThat(((Verdict.Refused) verdict).reason())
          .startsWith("the exchanged token carries 13 realm roles that are not allowed, [role-0,")
          .contains("role-9")
          .doesNotContain("role-10");

      String long1 = "x".repeat(60);
      Verdict odd =
          verify(fixture, upstream(fixture, subject).realmRoles(long1, "line\nbreak"), subject);
      assertThat(((Verdict.Refused) odd).reason())
          .doesNotContain(long1)
          .doesNotContain("\n")
          .contains("[omitted, line break]");
    }
  }

  @Test
  void textOfAnotherPartyIsMadeSafeForALogLine() {
    assertThat(LogText.safe(null)).isEqualTo("omitted");
    assertThat(LogText.safe("   ")).isEqualTo("omitted");
    assertThat(LogText.safe("Client not allowed to exchange"))
        .isEqualTo("Client not allowed to exchange");
    assertThat(LogText.safe("line one\r\nline two\ttab")).isEqualTo("line one  line two tab");
    assertThat(LogText.safe("a".repeat(41))).isEqualTo("omitted");
    assertThat(LogText.safe("a".repeat(40))).isEqualTo("a".repeat(40));
    assertThat(LogText.safe("the token eyJhbGciOiJSUzI1NiJ9." + "b".repeat(80) + " was bad"))
        .isEqualTo("omitted");
    for (int words = 0; words <= 100; words += 5) {
      assertThat(LogText.safe("w ".repeat(words) + "b".repeat(41)))
          .as("a long word behind %d short ones", words)
          .isEqualTo("omitted");
    }
    assertThat(LogText.safe("word ".repeat(100))).hasSizeLessThanOrEqualTo(120);
    assertThat(LogText.safe("caf\u00e9 \u0007bell")).isEqualTo("caf   bell");
    assertThat(LogText.safe("\uad8c\ud55c\uc774 \uc5c6\uc74c"))
        .as("nothing is left")
        .isEqualTo("omitted");
  }

  @Test
  void theTextFormOfAnAnswerDoesNotHoldItsBody() {
    AuthorizationServerHttp.Answer answer =
        new AuthorizationServerHttp.Answer(200, "a body with a token");
    assertThat(answer.toString()).isEqualTo("Answer[status=200]");
  }
}
