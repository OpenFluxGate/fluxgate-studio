package org.fluxgate.studio.mcp.security;

import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * What every request passes before anybody looks at its token. The filters run in the order in
 * which they stand here, for every path, and in front of the security filters.
 */
@Configuration(proxyBeanMethods = false)
public class RequestEntryConfiguration {

  private static final int ORIGIN_HOST_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 10;
  private static final int REQUEST_SIZE_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 11;
  private static final int NARROW_REQUEST_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 12;
  private static final int WAITING_REQUESTS_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 13;

  /**
   * So many requests with a token are served at the same time. The settings file gives the web
   * server 250 workers, so 50 of them stay free for health, metadata and refusals. Whoever changes
   * one of the two numbers has to look at the other.
   */
  static final int PLACES = 200;

  /** The one list of origins and hosts. The front filter and both MCP transports use it. */
  @Bean
  DefaultServerTransportSecurityValidator mcpHeaderValidator(StudioMcpProperties properties) {
    return DefaultServerTransportSecurityValidator.builder()
        .allowedOrigins(properties.allowedOrigins())
        .allowedHosts(properties.allowedHosts())
        .build();
  }

  @Bean
  FilterRegistrationBean<OriginHostFilter> originHostFilter(
      DefaultServerTransportSecurityValidator mcpHeaderValidator) {
    return entryFilter(new OriginHostFilter(mcpHeaderValidator), ORIGIN_HOST_FILTER_ORDER);
  }

  @Bean
  FilterRegistrationBean<RequestSizeFilter> requestSizeFilter(StudioMcpProperties properties) {
    return entryFilter(
        new RequestSizeFilter(properties.limits().maxRequestBytes()), REQUEST_SIZE_FILTER_ORDER);
  }

  /** Also stands around the error page, which the web server starts with the request as it came. */
  @Bean
  FilterRegistrationBean<NarrowRequestFilter> narrowRequestFilter() {
    FilterRegistrationBean<NarrowRequestFilter> registration =
        entryFilter(new NarrowRequestFilter(), NARROW_REQUEST_FILTER_ORDER);
    registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR);
    return registration;
  }

  @Bean
  FilterRegistrationBean<WaitingRequestsFilter> waitingRequestsFilter() {
    return entryFilter(new WaitingRequestsFilter(PLACES), WAITING_REQUESTS_FILTER_ORDER);
  }

  /** Stands around the whole server, also around the requests that never reach a filter. */
  @Bean
  WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> unreadBodies() {
    return factory -> factory.addEngineValves(new UnreadBodyValve());
  }

  private static <T extends Filter> FilterRegistrationBean<T> entryFilter(T filter, int order) {
    FilterRegistrationBean<T> registration = new FilterRegistrationBean<>(filter);
    registration.setOrder(order);
    registration.setDispatcherTypes(DispatcherType.REQUEST);
    return registration;
  }
}
