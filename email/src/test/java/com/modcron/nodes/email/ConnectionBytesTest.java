// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * What Mail In declares for its connection ({@link MailIn#IMAP_BYTES}) covers what one holds,
 * waiting in IDLE or in the middle of a fetch, with TLS or without, measured in a JVM of its own
 * ({@link ConnectionBytesMeasure}).
 */
class ConnectionBytesTest {

  @Test
  void aConnectionHoldsNoMoreThanItIsDeclaredAt() throws Exception {
    try (TestMail t = TestMail.start()) {
      t.deliver(TestMail.ADA, TestMail.big(TestMail.ADA, "to fetch", 1_000_000));
      for (String mode : java.util.List.of("idle", "fetch")) {
        long plain = measure(t.imapPort, "plain", mode);
        long tls = measure(t.imapsPort, "tls", mode);
        System.out.println("IMAP CONNECTION BYTES (" + mode + ") measured " + plain + " plain, " + tls + " with TLS; declared " + MailIn.IMAP_BYTES);
        assertThat(plain).isPositive().isLessThanOrEqualTo(MailIn.IMAP_BYTES);
        assertThat(tls).isPositive().isLessThanOrEqualTo(MailIn.IMAP_BYTES);
      }
    }
  }

  static long measure(int port, String kind, String mode) throws Exception {
    String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
    Process p =
        new ProcessBuilder(java, "-Xmx256m", "-XX:+UseSerialGC", "-cp", System.getProperty("java.class.path"),
                ConnectionBytesMeasure.class.getName(), String.valueOf(port), kind, TestMail.ADA, mode)
            .redirectErrorStream(true)
            .start();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(p.waitFor(120, TimeUnit.SECONDS)).isTrue();
    assertThat(p.exitValue()).as(out).isZero();
    String line = out.lines().filter(l -> l.startsWith("per connection: ")).findFirst().orElseThrow(() -> new AssertionError(out));
    return Long.parseLong(line.substring("per connection: ".length()));
  }

}
