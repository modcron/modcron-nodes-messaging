// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.modcron.engine.DraftInvalid;
import com.modcron.engine.Engine;
import com.modcron.engine.configuration.DraftProblem;
import com.modcron.engine.configuration.Flow;
import com.modcron.engine.configuration.Node;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The plugin on a server that has its own copy of the mail libraries on its class path (this
 * test's): the server's class loader is asked first, so that copy would be used in place of the
 * plugin's. A flow with Mail In or Send Email is refused at deploy, in words naming the copy;
 * nothing connects to a mail server.
 */
class OtherMailLibrariesIT {

  @Test
  void anotherCopyOfTheMailLibrariesIsNamedInWordsAndTheFlowIsNotDeployed() throws Exception {
    assertThat(ClassLoader.getSystemClassLoader().getResource("jakarta/mail/Session.class")).isNotNull();
    Path plugins = Files.createTempDirectory("plugins");
    Files.copy(PluginJarIT.jar(), plugins.resolve(PluginJarIT.NAME));
    Engine engine = PluginJarIT.engine(plugins);
    engine.start();
    try {
      String settings =
          "{\"imapHost\":\"127.0.0.1\",\"imapSecurity\":\"none\",\"imapPort\":" + PluginJarIT.freePort()
              + ",\"smtpHost\":\"127.0.0.1\",\"smtpSecurity\":\"none\",\"smtpPort\":" + PluginJarIT.freePort()
              + ",\"user\":\"" + PluginJarIT.ADA + "\"}";
      engine.configure().putService("server", "mail", "email-account", PluginJarIT.JSON.readTree(settings), null, true);
      List<Node> nodes =
          List.of(
              PluginJarIT.node("in", "email-in", Map.of("account", "mail")),
              PluginJarIT.node("send", "email-send", Map.of("account", "mail", "to", PluginJarIT.ADA, "text", "hello")));
      String ns = engine.configure().draft().configuration().namespaces().getFirst().id();
      engine.configure().putFlow(new Flow("f", ns, "f", "", nodes, List.of(PluginJarIT.wire("in", "out", "send")), List.of()));
      DraftInvalid refused = catchThrowableOfType(DraftInvalid.class, () -> engine.configure().deploy("it"));
      assertThat(refused).isNotNull();
      assertThat(refused.problems()).extracting(DraftProblem::nodeId).containsExactlyInAnyOrder("in", "send");
      for (DraftProblem p : refused.problems()) {
        assertThat(p.field()).isEqualTo("account");
        assertThat(p.message())
            .startsWith("The Modcron server has its own copy of Jakarta Mail (jakarta.mail-api-2.1.5.jar), Angus Mail (angus-mail-2.0.5.jar), Jakarta Activation (jakarta.activation-api-2.1.4.jar) on its class path")
            .doesNotContain("/")
            .endsWith("nothing was sent or read");
        System.out.println("REFUSED: " + p.message());
      }
    } finally {
      engine.shutdown(Duration.ofSeconds(5));
    }
  }
}
