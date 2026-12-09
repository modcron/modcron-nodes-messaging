// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import tools.jackson.databind.node.ObjectNode;

/** One push service: how to reach it, how to ask it, and how to read what it says. */
interface Backend {
  /** The service's name as it is said in words. */
  String name();

  /** A client for the service, with its secrets hidden in every text. */
  KitHttp client(NodeHost<?> host, int tries) throws NodeError;

  /** The request for a note, checked against what this service takes; nothing is sent. */
  Outgoing prepare(Note note) throws NodeError;

  /** The 2xx answer put into the result (the service's id for the push, and the like). */
  ObjectNode result(KitAnswer answer) throws NodeError;

  /** Whether a refusal is the service refusing our sign-in (token, key or password), not the push. */
  boolean signInRefused(CallFailed f);
}
