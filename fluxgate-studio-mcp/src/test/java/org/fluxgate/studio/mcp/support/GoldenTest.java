package org.fluxgate.studio.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** A file that the switch writes must look like the files that are there. */
class GoldenTest {

  @Test
  void everyFileHasTheLayoutThatTheSwitchWrites() throws IOException {
    List<Path> files;
    try (Stream<Path> found = Files.list(Path.of("src", "test", "resources", "golden"))) {
      files = found.toList();
    }
    assertThat(files).isNotEmpty();
    for (Path file : files) {
      String text = Files.readString(file);
      assertThat(text)
          .as(file.toString())
          .isEqualTo(Golden.layout(McpTestClient.JSON.readTree(text)) + "\n");
    }
  }
}
