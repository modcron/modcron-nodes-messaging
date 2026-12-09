// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.modcron.engine.Engine;
import com.modcron.engine.configuration.Connection;
import com.modcron.engine.configuration.Flow;
import com.modcron.engine.configuration.Node;
import com.modcron.engine.spi.ServiceCredentials;
import com.modcron.node.Context;
import com.modcron.node.Field;
import com.modcron.node.Message;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The built plugin jar, as a server gets it: the mail libraries and the kit relocated with their
 * service files, the text files naming their unrelocated classes left out, its licences in it; and
 * loaded from a plugin folder into an engine, where Send Email sends a mail with text, HTML and an
 * attachment that Mail In then reads, with the test's own unrelocated copy of the libraries on the
 * class path beside it. Then replaced, as an upgrade: the old version's class loader is collected.
 *
 * <p>The plugin's classes are only in the jar the engine loads, never on this test's class path.
 */
class ShadedJarIT {
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String SHADED = "com/modcron/nodes/email/shaded/";
  static final String NAME = "modcron-nodes-email.jar";
  static final String ADA = "ada@example.com";
  static final String PASSWORD = "Secret-Pw-4711";

  static final Map<String, TriggerHost<Start.Config>> HOSTS = new ConcurrentHashMap<>();
  static final Map<String, LinkedBlockingQueue<Message>> GOT = new ConcurrentHashMap<>();

  GreenMail gm;
  int smtp = freePort();
  int imap = freePort();

  @BeforeEach
  void server() {
    gm =
        new GreenMail(
            new ServerSetup[] {
              new ServerSetup(smtp, "127.0.0.1", ServerSetup.PROTOCOL_SMTP),
              new ServerSetup(imap, "127.0.0.1", ServerSetup.PROTOCOL_IMAP)
            });
    gm.start();
    gm.setUser(ADA, ADA, PASSWORD);
  }

  @AfterEach
  void close() {
    gm.stop();
  }

  static int freePort() {
    try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return s.getLocalPort();
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  static Path jar() {
    Path jar = Path.of(System.getProperty("plugin.jar"));
    assertThat(jar).exists();
    return jar;
  }

  @Test
  void theLibrariesAreRelocatedWithTheirServiceFiles() throws Exception {
    try (JarFile j = new JarFile(jar().toFile())) {
      List<String> names = j.stream().map(ZipEntry::getName).toList();
      assertThat(names)
          .noneMatch(
              n -> n.startsWith("org/eclipse/") || n.startsWith("jakarta/") || n.startsWith("com/modcron/kit/"));
      assertThat(names)
          .contains(
              SHADED + "angus/mail/imap/IMAPStore.class",
              SHADED + "angus/mail/smtp/SMTPTransport.class",
              SHADED + "jakarta/mail/Session.class",
              SHADED + "jakarta/activation/DataHandler.class",
              "com/modcron/nodes/email/kit/PollingTrigger.class",
              "com/modcron/nodes/email/MailIn.class");
      assertThat(names).noneMatch(n -> n.endsWith("module-info.class") || n.startsWith("META-INF/versions/"));
      // the stream provider Jakarta Mail looks up, under its relocated name
      assertThat(text(j, "META-INF/services/com.modcron.nodes.email.shaded.jakarta.mail.util.StreamProvider").strip())
          .isEqualTo("com.modcron.nodes.email.shaded.angus.mail.util.MailStreamProvider");
      assertThat(names).noneMatch(n -> n.startsWith("META-INF/services/jakarta."));
      // text files naming the libraries' classes unrelocated are left out
      assertThat(names)
          .doesNotContain("META-INF/mailcap", "META-INF/javamail.providers", "META-INF/javamail.default.providers",
              "META-INF/jakarta.providers", "META-INF/jakarta.default.providers");
      assertThat(names)
          .contains(
              "META-INF/LICENSE", "META-INF/NOTICE", "META-INF/modcron/node-types",
              "META-INF/LICENSES/angus-mail-EPL-2.0-or-GPL-2.0-with-classpath-exception.md",
              "META-INF/LICENSES/jakarta-mail-api-EPL-2.0-or-GPL-2.0-with-classpath-exception.md",
              "META-INF/LICENSES/angus-activation-BSD-3-Clause.md",
              "META-INF/LICENSES/jakarta-activation-api-BSD-3-Clause.md");
      assertThat(text(j, "META-INF/LICENSE")).contains("Apache License").contains("Version 2.0");
      assertThat(text(j, "META-INF/NOTICE")).contains("Eclipse Angus").contains("Luumo Factory Limited");
      assertThat(j.getManifest().getMainAttributes().getValue("Modcron-Plugin-Id")).isEqualTo("modcron-nodes-email");
    }
  }

  static String text(JarFile j, String name) throws Exception {
    ZipEntry e = j.getEntry(name);
    assertThat(e).as(name).isNotNull();
    return new String(j.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
  }

  // ------------------------------------------------------------------ in an engine

  @Test
  void itSendsAndReadsMailFromAPluginFolderAndItsOldClassLoaderIsCollectedAfterAnUpgrade() throws Exception {
    Path plugins = Files.createTempDirectory("plugins");
    Files.copy(jar(), plugins.resolve(NAME));
    Engine engine = engine(plugins);
    engine.start();
    try {
      assertThat(engine.plugins().list()).extracting(p -> p.name()).contains(NAME);
      String settings =
          "{\"imapHost\":\"127.0.0.1\",\"imapSecurity\":\"none\",\"imapPort\":" + imap
              + ",\"smtpHost\":\"127.0.0.1\",\"smtpSecurity\":\"none\",\"smtpPort\":" + smtp
              + ",\"user\":\"" + ADA + "\"}";
      engine.configure().putService("server", "mail", "email-account", JSON.readTree(settings), null, true);
      List<Node> nodes =
          List.of(
              node("start", "email-it-start", Map.of("key", "go")),
              node("send", "email-send",
                  Map.of("account", "mail", "to", ADA, "subject", "Grüße {{payload.n}}", "text", "Text ✓",
                      "html", "<p>HTML ✓</p>", "allAttachments", true)),
              node("in", "email-in", Map.of("account", "mail")),
              node("sent", "email-it-sink", Map.of("key", "sent")),
              node("failed", "email-it-sink", Map.of("key", "failed")),
              node("read", "email-it-sink", Map.of("key", "read")));
      List<Connection> wires =
          List.of(
              wire("start", "out", "send"),
              wire("send", "out", "sent"),
              wire("send", "error", "failed"),
              wire("in", "out", "read"));
      String ns = engine.configure().draft().configuration().namespaces().getFirst().id();
      engine.configure().putFlow(new Flow("f", ns, "f", "", nodes, wires, List.of()));
      engine.configure().deploy("it");
      awaitPlace(engine);

      Message read = sendAndRead(engine, 1);
      assertThat(read.payload().path("subject").asString()).isEqualTo("Grüße 1");
      assertThat(read.payload().path("text").asString()).isEqualTo("Text ✓");
      assertThat(read.payload().path("html").asString()).isEqualTo("<p>HTML ✓</p>");
      assertThat(read.attachments().get("note.txt").copyBytes()).isEqualTo("attached".getBytes(StandardCharsets.UTF_8));

      WeakReference<ClassLoader> old = new WeakReference<>(loader(engine));
      Path upgrade = Files.createTempDirectory("upgrade").resolve(NAME);
      Files.copy(jar(), upgrade);
      engine.plugins().install("it", upgrade);
      assertThat(loader(engine)).isNotSameAs(old.get());
      Thread.sleep(500); // the new Mail In connects and goes on from the saved place
      assertThat(sendAndRead(engine, 2).payload().path("subject").asString()).isEqualTo("Grüße 2");

      for (int i = 0; i < 120 && old.get() != null; i++) {
        System.gc();
        Thread.sleep(250);
      }
      assertThat(old.get()).as("the replaced version's class loader is collected").isNull();
    } finally {
      engine.shutdown(Duration.ofSeconds(5));
    }
  }

  private static Message sendAndRead(Engine engine, int n) throws Exception {
    TriggerHost<Start.Config> host = start("go");
    host.emit(
        "out",
        host.newMessage(JSON.readTree("{\"n\":" + n + "}"))
            .withAttachment("note.txt", "text/plain", "attached".getBytes(StandardCharsets.UTF_8)));
    Message sent = queue("sent").poll(30, TimeUnit.SECONDS);
    assertThat(sent).as("error: %s", queue("failed").peek() == null ? null : queue("failed").peek().error()).isNotNull();
    Message read = queue("read").poll(30, TimeUnit.SECONDS);
    assertThat(read).as("Mail In read nothing").isNotNull();
    assertThat(read.payload().path("messageId").asString()).isEqualTo(sent.payload().path("email").path("messageId").asString());
    return read;
  }

  private static void awaitPlace(Engine engine) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (System.nanoTime() < end) {
      try {
        if (engine.operate().context(Context.Level.NODE, "in").toString().contains("uidValidity")) {
          Thread.sleep(300);
          return;
        }
      } catch (RuntimeException notYet) {
        // not started yet
      }
      Thread.sleep(50);
    }
    throw new AssertionError("Mail In saved no place within 30 s");
  }

  static Engine engine(Path plugins) {
    return Engine.builder()
        .classPathNodeTypes(false)
        .pluginFolder(plugins)
        .nodeTypes(Start.class, Sink.class)
        .serviceCredentials(
            new ServiceCredentials() {
              @Override
              public String secret(String scope, String service, String field) {
                return field.equals("password") ? PASSWORD : null;
              }

              @Override
              public String accessToken(String scope, String service) {
                return null;
              }
            })
        .build();
  }

  /** The plugin's class loader in the engine (its internals: a test only). */
  static ClassLoader loader(Engine engine) throws Exception {
    Object plugins = engine.plugins();
    java.lang.reflect.Field coreField = plugins.getClass().getDeclaredField("core");
    coreField.setAccessible(true);
    Object core = coreField.get(plugins);
    java.lang.reflect.Field registryField = core.getClass().getDeclaredField("registry");
    registryField.setAccessible(true);
    Object registry = registryField.get(core);
    java.lang.reflect.Method plugin = registry.getClass().getDeclaredMethod("plugin", String.class);
    plugin.setAccessible(true);
    Object p = plugin.invoke(registry, NAME);
    java.lang.reflect.Method loader = p.getClass().getDeclaredMethod("loader");
    loader.setAccessible(true);
    return (ClassLoader) loader.invoke(p);
  }

  // ------------------------------------------------------------------ a flow's own nodes

  /** A trigger the test emits from, found by its key. */
  @NodeType(id = "email-it-start", name = "Start")
  public static class Start implements TriggerNode<Start.Config> {
    public record Config(@Field String key) {}

    @Override
    public void start(TriggerHost<Config> host) {
      HOSTS.put(host.config().key(), host);
    }
  }

  /** Collects what reaches it, by its key. */
  @NodeType(id = "email-it-sink", name = "Sink")
  public static class Sink implements ProcessNode<Sink.Config> {
    public record Config(@Field String key) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      queue(host.config().key()).add(in);
      return Outputs.none();
    }
  }

  static LinkedBlockingQueue<Message> queue(String key) {
    return GOT.computeIfAbsent(key, k -> new LinkedBlockingQueue<>());
  }

  static Node node(String id, String type, Object config) {
    return new Node(id, null, id, type, JSON.valueToTree(config), null, null);
  }

  static Connection wire(String from, String output, String to) {
    return new Connection(from + "-" + output + "-" + to, new Connection.From(from, output), new Connection.To(to));
  }

  static TriggerHost<Start.Config> start(String key) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (HOSTS.get(key) == null && System.nanoTime() < end) Thread.sleep(10);
    return HOSTS.get(key);
  }
}
