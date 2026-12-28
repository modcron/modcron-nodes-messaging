// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.nio.charset.StandardCharsets;

/**
 * An attachment's name as a mail part may carry it. The name is text from outside, and a line break
 * in it would write header lines of its own into the part.
 */
final class PartName {
  private PartName() {}

  /** The most bytes of a name in UTF-8. */
  static final int MOST_BYTES = 255;

  /**
   * The name with each control character and line or paragraph separator replaced by {@code _},
   * then cut to {@link #MOST_BYTES} bytes of UTF-8 between two characters.
   */
  static String clean(String name) {
    StringBuilder b = new StringBuilder();
    int bytes = 0;
    for (int i = 0; i < name.length(); ) {
      int c = name.codePointAt(i);
      i += Character.charCount(c);
      int type = Character.getType(c);
      if (Character.isISOControl(c) || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
        c = '_';
      }
      bytes += Character.toString(c).getBytes(StandardCharsets.UTF_8).length;
      if (bytes > MOST_BYTES) {
        break;
      }
      b.appendCodePoint(c);
    }
    return b.toString();
  }
}
