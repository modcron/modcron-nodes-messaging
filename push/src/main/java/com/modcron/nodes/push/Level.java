// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import java.util.Locale;

/** The one priority scale of Push, which each service gets in its own numbers. */
enum Level {
  LOWEST(-2, 1, 0),
  LOW(-1, 2, 2),
  NORMAL(0, 3, 5),
  HIGH(1, 4, 8),
  URGENT(2, 5, 10);

  final int pushover;
  final int ntfy;
  final int gotify;

  Level(int pushover, int ntfy, int gotify) {
    this.pushover = pushover;
    this.ntfy = ntfy;
    this.gotify = gotify;
  }

  String word() {
    return name().toLowerCase(Locale.ROOT);
  }

  static final String[] WORDS = {"lowest", "low", "normal", "high", "urgent"};

  /** The level a word names; blank is normal; null for a word that is none. */
  static Level of(String word) {
    if (word == null || word.isBlank()) {
      return NORMAL;
    }
    for (Level l : values()) {
      if (l.word().equals(word.strip().toLowerCase(Locale.ROOT))) {
        return l;
      }
    }
    return null;
  }
}
