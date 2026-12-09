# 0008 The mail libraries travel unmodified in the plugin's lib/, not relocated
**Status:** Accepted (9 Dec 2026)

**Context:** Angus Mail and Jakarta Mail are under the Eclipse Public License 2.0 (or GPL 2.0 with the Classpath
Exception), not Apache, BSD or MIT. Relocating them, as the plugin kit is, rewrites their class files; a user could
no longer put another version in their place.

**Decision:** Angus Mail, Jakarta Mail, Angus Activation and Jakarta Activation go into the plugin jar's `lib/` as the
projects published them, byte for byte, and the server loads them for the plugin's class loader. Only the kit is
shaded and relocated. The README, the NOTICE and the catalogue entry say "Contains Angus Mail and Jakarta Mail
(EPL-2.0 or GPL-2.0 with Classpath Exception)". The server's class loader is asked first, so a copy of these libraries on the server's own class path
would be used in place of the plugin's, of a version it was not built and tested with: the Email nodes check which
copy they are using and are refused at deploy, in words naming the other copy, if it is not their own. Rejected:
relocating (rewrites the libraries); writing our own IMAP and SMTP client (years of mail servers' quirks); Commons Net
(SMTP only, and no MIME).

**Consequences:** The plugin needs a server that loads a plugin's `lib/` jars. `PluginJarIT` checks the jars are the
published bytes and that the plugin uses them with no other copy on the class path; `OtherMailLibrariesIT` checks the
refusal beside another copy.
