// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.kit.KitHttp;
import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * A node's client to the Bot API when the service's token changes while calls of the same node are
 * under way (a poll beside a trigger by hand, a handler still sending as the node stops): the
 * client a call took stays open until that call is done, the next call gets the new one, a change
 * seen by two calls at once makes one client, and after the stop none is given out.
 * No call is made: a client is only taken, looked at and given back.
 */
class ClientTest {
  static final String OLD = "123456789:AAFoldTokenNotReal-0123456789_abcdef";
  static final String NEW = "123456789:AAFnewTokenNotReal-0123456789_abcdef";

  final List<BotApi> made = new CopyOnWriteArrayList<>();

  BotApi make(TelegramBot b) {
    BotApi a =
        new BotApi(
            KitHttp.builder(HttpClient.newBuilder(), "http://127.0.0.1:9").build(),
            b,
            b.token());
    made.add(a);
    return a;
  }

  static TelegramBot bot(String token) {
    return new TelegramBot(token, "http://127.0.0.1:9");
  }

  @Test
  void aReplacedClientIsClosedOnlyWhenTheLastMessageUsingItIsDone() throws Exception {
    BotApi.Client k = new BotApi.Client("bot", null, 0);
    BotApi.Use first = k.take(bot(OLD), this::make, null);
    assertThat(first.changed()).isTrue();
    BotApi old = first.api();

    BotApi.Use second = k.take(bot(NEW), this::make, null); // the token changed meanwhile
    assertThat(second.changed()).isTrue();
    assertThat(second.first()).isFalse();
    assertThat(second.api()).isNotSameAs(old);
    assertThat(old.isClosed()).isFalse(); // the first message is still using it

    second.close();
    assertThat(old.isClosed()).isFalse();
    first.close();
    assertThat(old.isClosed()).isTrue();
    assertThat(second.api().isClosed()).isFalse(); // the node's client now

    try (BotApi.Use third = k.take(bot(NEW), this::make, null)) {
      assertThat(third.api()).isSameAs(second.api());
      assertThat(third.changed()).isFalse();
    }
    k.close();
    assertThat(second.api().isClosed()).isTrue();
    assertThat(made).hasSize(2);
  }

  @Test
  void aStopClosesTheClientOnceTheMessageUnderWayIsDone() throws Exception {
    BotApi.Client k = new BotApi.Client("bot", null, 0);
    BotApi.Use use = k.take(bot(OLD), this::make, null);
    k.close();
    assertThat(use.api().isClosed()).isFalse();
    use.close();
    assertThat(use.api().isClosed()).isTrue();
  }

  @Test
  void afterTheStopNoClientIsMadeOrGivenOut() throws Exception {
    BotApi.Client k = new BotApi.Client("bot", null, 0);
    k.take(bot(OLD), this::make, null).close();
    k.close();
    assertThatThrownBy(() -> k.take(bot(NEW), this::make, null))
        .isInstanceOf(com.modcron.node.NodeError.class)
        .hasMessageContaining("has stopped")
        .hasMessageNotContaining("AAF");
    assertThat(made).hasSize(1).allMatch(BotApi::isClosed); // none made after the stop
    BotApi late = make(bot(NEW));
    k.startWith(late); // a start that ends after the stop
    assertThat(late.isClosed()).isTrue();
  }

  @Test
  void manyMessagesAtOnceWhileTheTokenChangesNeverUseAClosedClient() throws Exception {
    BotApi.Client k = new BotApi.Client("bot", null, 0);
    AtomicInteger changes = new AtomicInteger();
    AtomicInteger closedInUse = new AtomicInteger();
    String[] tokens = {OLD, NEW};
    int workers = 8;
    CountDownLatch go = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(workers);
    try {
      List<Future<?>> done = new CopyOnWriteArrayList<>();
      for (int w = 0; w < workers; w++) {
        done.add(
            pool.submit(
                () -> {
                  go.await();
                  for (int i = 0; i < 2000; i++) {
                    // every 50th message sees the other token: one change for all who see it
                    String token = tokens[(i / 50) % 2];
                    try (BotApi.Use use = k.take(bot(token), this::make, null)) {
                      if (use.changed()) {
                        changes.incrementAndGet();
                      }
                      if (ThreadLocalRandom.current().nextInt(4) == 0) {
                        Thread.yield(); // a message that takes a little longer
                      }
                      if (use.api().isClosed()) {
                        closedInUse.incrementAndGet();
                      }
                    }
                  }
                  return null;
                }));
      }
      go.countDown();
      for (Future<?> f : done) {
        f.get(60, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(closedInUse).hasValue(0);
    assertThat(made).hasSize(changes.get()); // each client made was made for a change seen once
    k.close();
    assertThat(made).allMatch(BotApi::isClosed); // none left open after the stop
  }
}
