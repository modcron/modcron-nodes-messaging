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

  @Test
  void aSendHoldsNoMoreThanItIsDeclaredAt() throws Exception {
    try (FakeSmtp plainServer = new FakeSmtp(false); FakeSmtp tlsServer = new FakeSmtp(true)) {
      plainServer.stall = true;
      tlsServer.stall = true;
      long plain = run(SmtpBytesMeasure.class, String.valueOf(plainServer.port()), "plain");
      long tls = run(SmtpBytesMeasure.class, String.valueOf(tlsServer.port()), "tls");
      System.out.println("SMTP CONNECTION BYTES measured " + plain + " plain, " + tls + " with TLS; declared " + SendEmail.SMTP_BYTES);
      assertThat(plain).isPositive().isLessThanOrEqualTo(SendEmail.SMTP_BYTES);
      assertThat(tls).isPositive().isLessThanOrEqualTo(SendEmail.SMTP_BYTES);
    }
  }

  static long measure(int port, String kind, String mode) throws Exception {
    return run(ConnectionBytesMeasure.class, String.valueOf(port), kind, TestMail.ADA, mode);
  }

  static long run(Class<?> main, String... args) throws Exception {
    String bin = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
    java.util.List<String> command =
        new java.util.ArrayList<>(java.util.List.of(bin, "-Xmx256m", "-XX:+UseSerialGC", "-cp", System.getProperty("java.class.path"), main.getName()));
    command.addAll(java.util.List.of(args));
    Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(p.waitFor(120, TimeUnit.SECONDS)).isTrue();
    assertThat(p.exitValue()).as(out).isZero();
    String line = out.lines().filter(l -> l.startsWith("per connection: ")).findFirst().orElseThrow(() -> new AssertionError(out));
    return Long.parseLong(line.substring("per connection: ".length()));
  }

}
