// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Base64;

/**
 * A stream's bytes as base64 text, made as they are read: a few KiB held at a time, never the
 * whole file. It checks that the stream held exactly as many bytes as were said, because the
 * request's length was sent before the first of them.
 */
final class Base64Stream extends InputStream {
  /** Raw bytes read at a time: a multiple of 3, so only the last block has padding. */
  static final int BLOCK = 3 * 4096;

  private final InputStream in;
  private final long expected;
  private final String name;
  private final byte[] raw = new byte[BLOCK];
  private byte[] text = new byte[0];
  private int pos;
  private long read;
  private boolean done;

  Base64Stream(InputStream in, long expected, String name) {
    this.in = in;
    this.expected = expected;
    this.name = name;
  }

  /** The length of {@code n} bytes as base64 text. */
  static long encodedLength(long n) {
    return 4 * ((n + 2) / 3);
  }

  private boolean fill() throws IOException {
    while (pos >= text.length) {
      if (done) {
        return false;
      }
      int n = in.readNBytes(raw, 0, BLOCK);
      read += n;
      if (n < BLOCK) {
        done = true;
        if (read != expected) {
          throw new IOException(
              "The attachment '" + name + "' held " + read + " bytes, not the " + expected + " it said");
        }
      } else if (read > expected) {
        throw new IOException("The attachment '" + name + "' held more than the " + expected + " bytes it said");
      }
      if (n > 0) {
        text = Base64.getEncoder().encode(n == BLOCK ? raw : Arrays.copyOf(raw, n));
        pos = 0;
      }
    }
    return true;
  }

  @Override
  public int read() throws IOException {
    return fill() ? text[pos++] & 0xff : -1;
  }

  @Override
  public int read(byte[] b, int off, int len) throws IOException {
    if (len == 0) {
      return 0;
    }
    if (!fill()) {
      return -1;
    }
    int n = Math.min(len, text.length - pos);
    System.arraycopy(text, pos, b, off, n);
    pos += n;
    return n;
  }

  @Override
  public void close() throws IOException {
    in.close();
  }
}
