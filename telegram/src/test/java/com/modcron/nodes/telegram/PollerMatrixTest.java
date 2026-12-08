// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.kit.testing.PollerMatrix;
import com.modcron.testing.NodeHarness;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

/** The kit's poller matrix against Telegram In: outage, refused sign-in, stuck, disabled, upgrade. */
class PollerMatrixTest {

  /** A feed of updates per fresh fake, answering getUpdates as Telegram does. */
  static final class Feed {
    final List<Long> ids = new CopyOnWriteArrayList<>();
    final AtomicLong next = new AtomicLong(5000);
    volatile long confirmed;

    String add() {
      long id = next.getAndIncrement();
      ids.add(id);
      return Long.toString(id);
    }

    Answer answer(Seen s) {
      long offset = s.q("offset") == null ? 0 : Long.parseLong(s.q("offset"));
      confirmed = Math.max(confirmed, offset);
      ArrayNode result = FakeTelegram.F.arrayNode();
      for (long id : ids) {
        if (id >= confirmed) {
          ObjectNode u = result.addObject().put("update_id", id);
          ObjectNode m = u.putObject("message");
          m.put("message_id", id).put("date", 1_765_000_000L).put("text", "update " + id);
          m.putObject("chat").put("id", 111).put("type", "private");
        }
      }
      return FakeTelegram.ok(result);
    }
  }

  @Test
  void telegramInPassesEveryRow() throws Exception {
    Feed[] feed = new Feed[1];
    List<PollerMatrix.Row> rows =
        PollerMatrix.of(TelegramIn.class)
            .harness(
                fake ->
                    NodeHarness.of(FakeTelegram.TestIn.class)
                        .config(Map.of("bot", "bot"))
                        .service("bot", new TelegramBot(FakeTelegram.TOKEN, fake.base())))
            .script(
                fake -> {
                  feed[0] = new Feed();
                  fake.on("GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.ok(FakeTelegram.me()));
                  fake.on("GET", FakeTelegram.BOT + "/getUpdates", feed[0]::answer);
                })
            .pollCall("GET", FakeTelegram.BOT + "/getUpdates")
            .newItem(fake -> feed[0].add())
            .itemId(m -> Long.toString(m.payload().path("updateId").asLong()))
            .interval(TelegramIn.RETRY_STEP) // the step of its retries in trouble
            .longPolls()
            .run();
    Files.createDirectories(Path.of("target"));
    Files.writeString(Path.of("target", "poller-matrix-telegram-in.txt"), PollerMatrix.table(rows));
    assertThat(rows).hasSize(15);
  }
}
