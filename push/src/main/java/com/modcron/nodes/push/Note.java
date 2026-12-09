// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.node.Attachment;

/** What one Modcron message asks to push, as the node worked it out; the service builds its request from it. */
record Note(
    String title,
    String text,
    Level level,
    String link,
    String linkTitle,
    Attachment attachment,
    long largestAttachment,
    int retry,
    int expire) {}
