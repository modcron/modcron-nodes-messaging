// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.kit.KitRequest;
import tools.jackson.databind.node.ObjectNode;

/** A push ready to go: the request, and the same request as simulate shows it (secrets hidden). */
record Outgoing(KitRequest request, ObjectNode shown, long size) {}
