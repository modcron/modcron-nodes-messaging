// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Twilio's request signature, as Twilio documents it: the full URL Twilio called, followed by each
 * form field's name and value (the fields sorted by name, and the values of a name that repeats
 * sorted too), is signed with HMAC-SHA1 using the account's Auth token, and the signature is sent
 * base64 in the {@code X-Twilio-Signature} header. Uses the Java platform's own HMAC, no library.
 */
final class Signature {
  private Signature() {}

  /** The most characters of form text read. */
  static final int MOST_CHARS = 1024 * 1024;

  /** The most form fields read. */
  static final int MOST_FIELDS = 1000;

  /** The form fields of a request body, in the order sent (a name may repeat). */
  static Map<String, List<String>> form(String text) {
    if (text.length() > MOST_CHARS) {
      throw new IllegalArgumentException("the body is " + text.length() + " characters; at most " + MOST_CHARS + " are read");
    }
    Map<String, List<String>> out = new java.util.LinkedHashMap<>();
    int count = 0;
    for (String part : text.split("&")) {
      if (part.isEmpty()) {
        continue;
      }
      if (++count > MOST_FIELDS) {
        throw new IllegalArgumentException("the body has more than " + MOST_FIELDS + " fields");
      }
      int eq = part.indexOf('=');
      String name = URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), StandardCharsets.UTF_8);
      String value = eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
      out.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }
    return out;
  }

  /** The text that is signed: the URL, then name and value of each field in order. */
  static String signedText(String url, Map<String, List<String>> fields) {
    StringBuilder b = new StringBuilder(url);
    for (Map.Entry<String, List<String>> e : new TreeMap<>(fields).entrySet()) {
      List<String> values = new ArrayList<>(e.getValue());
      java.util.Collections.sort(values);
      for (String v : values) {
        b.append(e.getKey()).append(v);
      }
    }
    return b.toString();
  }

  /** The signature Twilio makes for this URL and these fields with this Auth token (base64). */
  static String sign(String authToken, String url, Map<String, List<String>> fields) {
    try {
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(authToken.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
      return Base64.getEncoder().encodeToString(mac.doFinal(signedText(url, fields).getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA1 is missing from this Java", e);
    }
  }

  /**
   * Whether the signature is Twilio's for this URL and these fields. A URL with the port written
   * out (":443" on https, ":80" on http) and the same without it are both tried, as a proxy may add
   * or drop it between Twilio and the server. The comparison takes the same time wherever the two
   * differ.
   */
  static boolean valid(String authToken, String url, Map<String, List<String>> fields, String given) {
    if (authToken == null || authToken.isEmpty() || given == null) {
      return false;
    }
    byte[] g = given.strip().getBytes(StandardCharsets.UTF_8);
    boolean ok = false;
    for (String u : candidates(url)) {
      ok |= MessageDigest.isEqual(sign(authToken, u, fields).getBytes(StandardCharsets.UTF_8), g);
    }
    return ok;
  }

  /** The URL as given, and the same with the standard port written out or left out. */
  static List<String> candidates(String url) {
    Set<String> out = new LinkedHashSet<>();
    out.add(url);
    try {
      URI uri = URI.create(url);
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
      String standard = scheme.equals("https") ? "443" : scheme.equals("http") ? "80" : null;
      String authority = uri.getRawAuthority();
      if (standard != null && authority != null) {
        int at = authority.lastIndexOf('@');
        String user = authority.substring(0, at + 1);
        String hostPort = authority.substring(at + 1);
        int colon = hostPort.lastIndexOf(':');
        boolean hasPort = colon >= 0 && colon > hostPort.lastIndexOf(']') && hostPort.substring(colon + 1).matches("[0-9]+");
        String other;
        if (hasPort) {
          other = hostPort.substring(colon + 1).equals(standard) ? hostPort.substring(0, colon) : null;
        } else {
          other = hostPort + ":" + standard;
        }
        if (other != null) {
          int i = url.indexOf("//" + authority);
          if (i >= 0) {
            out.add(url.substring(0, i + 2) + user + other + url.substring(i + 2 + authority.length()));
          }
        }
      }
    } catch (IllegalArgumentException notAUri) {
      // only the URL as given
    }
    return List.copyOf(out);
  }
}
