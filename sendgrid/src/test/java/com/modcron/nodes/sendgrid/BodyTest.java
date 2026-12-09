// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The base64 stream and the request's length, which is sent before the first byte. */
class BodyTest {

  @Test
  void theStreamIsTheSameBase64AsTheLibraryWritesForEverySizeAroundABlock() throws IOException {
    int block = Base64Stream.BLOCK;
    for (int n : new int[] {1, 2, 3, 4, block - 1, block, block + 1, 2 * block, 2 * block + 2, 100_001}) {
      byte[] raw = new byte[n];
      new Random(n).nextBytes(raw);
      byte[] got = new Base64Stream(new ByteArrayInputStream(raw), n, "x").readAllBytes();
      assertThat(new String(got)).as("size " + n).isEqualTo(Base64.getEncoder().encodeToString(raw));
      assertThat(got.length).isEqualTo(Base64Stream.encodedLength(n));
    }
  }

  @Test
  void anAttachmentThatIsNotAsLongAsItSaidIsAFailureNotASilentShortBody() {
    assertThatThrownBy(() -> new Base64Stream(new ByteArrayInputStream(new byte[10]), 12, "a.bin").readAllBytes())
        .isInstanceOf(IOException.class).hasMessageContaining("'a.bin' held 10 bytes, not the 12 it said");
    assertThatThrownBy(() -> new Base64Stream(new ByteArrayInputStream(new byte[Base64Stream.BLOCK + 5]), 7, "a.bin").readAllBytes())
        .isInstanceOf(IOException.class).hasMessageContaining("more than the 7");
  }

  @Test
  void theLengthIsExactAndTheBodyIsOneJsonDocument() throws Exception {
    byte[] a = new byte[10_000];
    byte[] b = "x".getBytes();
    new Random(1).nextBytes(a);
    var att = new Bytes("a b.bin", "application/octet-stream", a);
    var att2 = new Bytes("é.txt", "text/plain", b);
    Mail mail = new Mail(new Addresses.Address("f@example.com", null), List.of(new Addresses.Address("t@example.com", "T")),
        List.of(), List.of(), List.of(), "S", "text", "", "", null, List.of(), null, List.of(), List.of(att, att2));
    Mail.Body body = mail.body();
    byte[] sent = body.open().readAllBytes();
    assertThat((long) sent.length).isEqualTo(body.length());
    var json = Mail.JSON.readTree(sent);
    assertThat(json.path("attachments")).hasSize(2);
    assertThat(Base64.getDecoder().decode(json.path("attachments").get(0).path("content").asString())).isEqualTo(a);
    assertThat(json.path("attachments").get(1).path("filename").asString()).isEqualTo("é.txt");
    assertThat(json.path("subject").asString()).isEqualTo("S");
    // opened again for another try: the same bytes
    assertThat(body.open().readAllBytes()).isEqualTo(sent);
  }
}
