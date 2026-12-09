// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.URLName;
import java.util.Properties;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPStore;
import org.junit.jupiter.api.Test;

/**
 * How an IDLE that ends in a throw comes out of {@link Mailbox#idle()}: an Error (the engine's
 * WaitCancelled among them) as that same Error, never put into words as a mail failure; anything
 * else as a mail failure in words, as before. A stand-in folder whose IDLE throws at once.
 */
class IdleEndingTest {

  /** An Error of the test's own, standing for WaitCancelled or any other. */
  static final class Ended extends Error {
    Ended() {
      super("ended by the engine");
    }
  }

  static Mailbox idleThrowing(Throwable thrown) {
    IMAPStore store = new IMAPStore(Session.getInstance(new Properties()), new URLName("imap://127.0.0.1"));
    IMAPFolder folder =
        new IMAPFolder("INBOX", '/', store, false) {
          @Override
          public void idle(boolean once) throws MessagingException {
            if (thrown instanceof MessagingException m) throw m;
            if (thrown instanceof RuntimeException r) throw r;
            throw (Error) thrown;
          }
        };
    return Mailbox.of(store, folder, "The IMAP server 127.0.0.1:143 (none)");
  }

  @Test
  void anErrorEndingTheIdleComesOutAsThatSameError() {
    Ended ended = new Ended();
    Throwable out = catchThrowable(() -> idleThrowing(ended).idle());
    assertThat(out).isSameAs(ended);
  }

  @Test
  void aRuntimeExceptionEndingTheIdleIsStillAMailFailureInWords() {
    Throwable out = catchThrowable(() -> idleThrowing(new IllegalStateException("the folder went away")).idle());
    assertThat(out).isInstanceOf(MailFailure.class);
    assertThat(out.getMessage()).startsWith("The IMAP server 127.0.0.1:143 (none)");
  }

  @Test
  void aMessagingExceptionEndingTheIdleIsStillAMailFailureInWords() {
    Throwable out = catchThrowable(() -> idleThrowing(new MessagingException("connection reset")).idle());
    assertThat(out).isInstanceOf(MailFailure.class);
    assertThat(out.getMessage()).startsWith("The IMAP server 127.0.0.1:143 (none)");
  }
}
