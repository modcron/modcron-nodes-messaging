// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/**
 * Twilio's documented signature, worked out here again with plain javax.crypto from the steps in
 * Twilio's documentation: URL, then each field sorted by name with its value appended, HMAC-SHA1 with
 * the Auth token, base64.
 */
class SignatureTest {

  /** The steps, written out on their own so the test does not lean on the code under test. */
  static String documented(String token, String url, Map<String, List<String>> params) throws Exception {
    StringBuilder data = new StringBuilder(url);
    for (String name : new TreeMap<>(params).keySet()) {
      List<String> values = new ArrayList<>(params.get(name));
      values.sort(null);
      for (String v : values) {
        data.append(name).append(v);
      }
    }
    Mac mac = Mac.getInstance("HmacSHA1");
    mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
    return Base64.getEncoder().encodeToString(mac.doFinal(data.toString().getBytes(StandardCharsets.UTF_8)));
  }

  static Map<String, List<String>> params(String... nv) {
    Map<String, List<String>> m = new LinkedHashMap<>();
    for (int i = 0; i < nv.length; i += 2) {
      m.computeIfAbsent(nv[i], k -> new ArrayList<>()).add(nv[i + 1]);
    }
    return m;
  }

  @Test
  void theDocumentedExampleOfTwilio() throws Exception {
    // the example in Twilio's "Validate webhook requests" page: token 12345
    var p = params("CallSid", "CA1234567890ABCDE", "Caller", "+12349013030", "Digits", "1234", "From", "+12349013030", "To", "+18005551212");
    String url = "https://mycompany.com/myapp.php?foo=1&bar=2";
    assertThat(Signature.sign("12345", url, p)).isEqualTo("0/KCTR6DLpKmkAf8muzZqo1nDgQ=");
    assertThat(documented("12345", url, p)).isEqualTo("0/KCTR6DLpKmkAf8muzZqo1nDgQ=");
  }

  @Test
  void theCodeAgreesWithTheStepsOnManyShapes() throws Exception {
    List<Map<String, List<String>>> shapes = List.of(
        params(),
        params("Body", "héllo wörld 😀", "From", "+14155550100"),
        params("b", "2", "a", "1", "B", "3", "a", "0", "empty", ""),
        params("Z", "last", "z", "lower", "MediaUrl0", "https://example.com/a.png?x=1&y=2"));
    int n = 0;
    for (var shape : shapes) {
      for (String url : List.of("https://example.com/twilio", "http://example.com:8080/a/b?c=d", "https://u:p@example.com/x")) {
        String token = "token-" + n++;
        assertThat(Signature.sign(token, url, shape)).isEqualTo(documented(token, url, shape));
        assertThat(Signature.valid(token, url, shape, documented(token, url, shape))).isTrue();
      }
    }
  }

  @Test
  void aRepeatedNameHasItsValuesSortedAndOrderOfArrivalDoesNotMatter() throws Exception {
    var a = params("To", "+1", "Tag", "b", "Tag", "a");
    var b = params("Tag", "a", "To", "+1", "Tag", "b");
    String url = "https://example.com/t";
    assertThat(Signature.sign("k", url, a)).isEqualTo(Signature.sign("k", url, b)).isEqualTo(documented("k", url, a));
    assertThat(Signature.signedText(url, a)).isEqualTo(url + "Tag" + "a" + "Tag" + "b" + "To" + "+1");
  }

  @Test
  void aWrongTokenUrlFieldOrSignatureIsNotValid() throws Exception {
    var p = params("Body", "hi", "From", "+1");
    String url = "https://example.com/twilio";
    String good = documented("secret", url, p);
    assertThat(Signature.valid("secret", url, p, good)).isTrue();
    assertThat(Signature.valid("secret", url, p, " " + good + " ")).isTrue(); // blanks around the header
    assertThat(Signature.valid("other", url, p, good)).isFalse();
    assertThat(Signature.valid("secret", url + "?a=1", p, good)).isFalse();
    assertThat(Signature.valid("secret", "http://example.com/twilio", p, good)).isFalse();
    assertThat(Signature.valid("secret", url, params("Body", "hi!", "From", "+1"), good)).isFalse();
    assertThat(Signature.valid("secret", url, params("Body", "hi"), good)).isFalse();
    assertThat(Signature.valid("secret", url, params("Body", "hi", "From", "+1", "Extra", "x"), good)).isFalse();
    assertThat(Signature.valid("secret", url, p, good.substring(1))).isFalse();
    assertThat(Signature.valid("secret", url, p, "")).isFalse();
    assertThat(Signature.valid("secret", url, p, null)).isFalse();
    assertThat(Signature.valid("", url, p, good)).isFalse();
    assertThat(Signature.valid(null, url, p, good)).isFalse();
  }

  @Test
  void theStandardPortWrittenOutOrLeftOutIsTriedBothWays() throws Exception {
    var p = params("Body", "hi");
    String bare = "https://example.com/twilio?x=1";
    String ported = "https://example.com:443/twilio?x=1";
    // Twilio signed one form, the server sees the other
    assertThat(Signature.valid("k", ported, p, documented("k", bare, p))).isTrue();
    assertThat(Signature.valid("k", bare, p, documented("k", ported, p))).isTrue();
    assertThat(Signature.valid("k", "http://example.com:80/t", p, documented("k", "http://example.com/t", p))).isTrue();
    assertThat(Signature.valid("k", "http://example.com/t", p, documented("k", "http://example.com:80/t", p))).isTrue();
    // another port is another address
    assertThat(Signature.valid("k", "https://example.com:8443/t", p, documented("k", "https://example.com/t", p))).isFalse();
    assertThat(Signature.valid("k", "https://example.com/t", p, documented("k", "https://example.com:8443/t", p))).isFalse();
    // https on port 80 is not the standard port of https
    assertThat(Signature.valid("k", "https://example.com:80/t", p, documented("k", "https://example.com/t", p))).isFalse();
    assertThat(Signature.candidates("https://u:p@example.com/x")).containsExactly("https://u:p@example.com/x", "https://u:p@example.com:443/x");
  }

  @Test
  void formFieldsAreReadByNameAndValueWithEncodingsUndone() {
    var f = Signature.form("Body=Hello+World%21&From=%2B14155550100&Tag=a&Tag=b&Empty=&NoEquals");
    assertThat(f.get("Body")).containsExactly("Hello World!");
    assertThat(f.get("From")).containsExactly("+14155550100");
    assertThat(f.get("Tag")).containsExactly("a", "b");
    assertThat(f.get("Empty")).containsExactly("");
    assertThat(f.get("NoEquals")).containsExactly("");
    assertThat(Signature.form("")).isEmpty();
  }

  @Test
  void aFormOverTheLimitsIsRefusedInWords() {
    assertThatThrownBy(() -> Signature.form("a=" + "x".repeat(Signature.MOST_CHARS)))
        .hasMessageContaining("at most " + Signature.MOST_CHARS);
    StringBuilder many = new StringBuilder();
    for (int i = 0; i <= Signature.MOST_FIELDS; i++) {
      many.append("f").append(i).append("=1&");
    }
    assertThatThrownBy(() -> Signature.form(many.toString())).hasMessageContaining("more than " + Signature.MOST_FIELDS + " fields");
  }
}
