package org.fluxgate.studio.mcp.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertificateExpiredException;
import java.util.stream.Stream;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.web.client.ResourceAccessException;

/** The failures are built the way the HTTP client of the JDK nests them. */
class CauseNameTest {

  static Stream<Arguments> lostConnections() {
    IOException slow = new HttpConnectTimeoutException("slow");
    return Stream.of(
        arguments(
            because(new ConnectException(), new ClosedChannelException()), "ConnectException"),
        arguments(
            because(new ConnectException(), new UnresolvedAddressException()),
            "UnresolvedAddressException"),
        arguments(because(slow, new ConnectException()), "HttpConnectTimeoutException"),
        arguments(
            because(new SSLHandshakeException("no trust"), new CertPathBuilderException()),
            "CertPathBuilderException"),
        arguments(
            because(new SSLHandshakeException("too old"), new CertificateExpiredException()),
            "CertificateExpiredException"),
        arguments(because(new IOException(), new EOFException()), "EOFException"));
  }

  private static IOException because(IOException failure, Exception cause) {
    failure.initCause(cause);
    return failure;
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("lostConnections")
  void theCauseThatTellsAnOperatorMostIsNamed(IOException failure, String name) {
    assertThat(CauseName.of(failure)).isEqualTo(name);
    assertThat(CauseName.of(new ResourceAccessException("no answer", failure))).isEqualTo(name);
  }

  @Test
  void aFailureWithoutACauseIsNamedItself() {
    assertThat(CauseName.of(new HttpTimeoutException("slow"))).isEqualTo("HttpTimeoutException");
    assertThat(CauseName.of(new ConnectException())).isEqualTo("ConnectException");
  }
}
