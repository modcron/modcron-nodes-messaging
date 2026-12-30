// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import com.modcron.node.NodeError;

/**
 * A failure that lasts until someone changes a setting. Telegram In tells it from a passing fault by
 * this type: a new refusal of that sort must be one too, or the trigger's alarm calls it an outage.
 */
final class MustChange extends NodeError {
  private static final long serialVersionUID = 1L;

  MustChange(String what) {
    super(what);
  }
}
