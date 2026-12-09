// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import com.modcron.node.Attachment;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;

/** An attachment of a test: bytes with a name and a type. */
record Bytes(String name, String contentType, byte[] bytes) implements Attachment {
  @Override
  public long size() {
    return bytes.length;
  }

  @Override
  public String checksum() {
    return "test";
  }

  @Override
  public InputStream openStream() {
    return new ByteArrayInputStream(bytes);
  }

  @Override
  public ByteBuffer asReadOnlyBuffer() {
    return ByteBuffer.wrap(bytes).asReadOnlyBuffer();
  }

  @Override
  public byte[] copyBytes() {
    return bytes.clone();
  }

  @Override
  public byte[] bytesDoNotModify() {
    return bytes;
  }
}
