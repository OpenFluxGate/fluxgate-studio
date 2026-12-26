package org.fluxgate.studio.mcp.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.fluxgate.studio.mcp.StudioMcpApplication;
import org.fluxgate.studio.mcp.upstream.UpstreamTestTools;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;

/**
 * Starts the whole application with its real web server on a free port, wired to the stub issuer
 * and the stub Admin API, with the tools that exist only in tests registered next to the product
 * tools. Every test class that carries only this annotation shares the one running application. A
 * class that adds test properties gets an application of its own, which also keeps running until
 * the end of the test run.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
    classes = {
      StudioMcpApplication.class,
      ProbeToolConfiguration.class,
      TestToolsConfiguration.class,
      UpstreamTestTools.class
    },
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TestEnvironment.Initializer.class)
public @interface StudioMcpHttpTest {}
