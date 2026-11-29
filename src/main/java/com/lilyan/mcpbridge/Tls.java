package com.lilyan.mcpbridge;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Self-signed TLS certificate for the MCP endpoint, created with the JDK's keytool on first use. */
final class Tls {
   static final String ALIAS = "mcpbridge";
   static Path dir;
   static Path keystore;
   static Path certPem;
   private static Path namesFile;

   private Tls() {
   }

   static SSLContext context(Path configDir) throws Exception {
      dir = configDir;
      keystore = dir.resolve("keystore.p12");
      certPem = dir.resolve("mcpbridge-cert.pem");
      namesFile = dir.resolve("keystore-names.txt");
      Files.createDirectories(dir);

      String san = subjectAltNames();
      // regenerate when the configured names changed, so the certificate always matches tlsNames/bind
      boolean stale = !Files.exists(keystore) || !Files.exists(namesFile) || !Files.readString(namesFile).trim().equals(san);
      if (stale) {
         Files.deleteIfExists(keystore);
         keytool("-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
            "-validity", "3650", "-dname", "CN=Minecraft MCP Bridge", "-ext", "SAN=" + san,
            "-keystore", keystore.toString(), "-storetype", "PKCS12", "-storepass:env", "MCP_TLS_PW", "-keypass:env", "MCP_TLS_PW");
         Files.writeString(namesFile, san);
         McpBridgeMod.LOG.info("Created TLS certificate for {}", san);
      }

      KeyStore ks = KeyStore.getInstance("PKCS12");
      try (InputStream in = Files.newInputStream(keystore)) {
         ks.load(in, Config.tlsPassword.toCharArray());
      } catch (java.io.IOException e) {
         if (stale) {
            throw e;
         }
         // keystore from an older config with another password: start over once
         McpBridgeMod.LOG.warn("Existing TLS keystore cannot be opened ({}), creating a new certificate", e.toString());
         Files.deleteIfExists(namesFile);
         return context(configDir);
      }

      Certificate cert = ks.getCertificate(ALIAS);
      String pem = "-----BEGIN CERTIFICATE-----\n"
         + java.util.Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(cert.getEncoded())
         + "\n-----END CERTIFICATE-----\n";
      Files.writeString(certPem, pem, StandardCharsets.US_ASCII);

      KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      kmf.init(ks, Config.tlsPassword.toCharArray());
      SSLContext ctx = SSLContext.getInstance("TLS");
      ctx.init(kmf.getKeyManagers(), null, null);
      McpBridgeMod.LOG.info("TLS certificate: {} (SHA-256 {})", certPem, fingerprint(cert));
      return ctx;
   }

   static String fingerprint(Certificate c) throws Exception {
      return HexFormat.ofDelimiter(":").withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(c.getEncoded()));
   }

   /** keytool SAN list: localhost, 127.0.0.1, the bind address (unless 0.0.0.0) and every tlsNames entry. */
   static String subjectAltNames() {
      Set<String> names = new LinkedHashSet<>(List.of("localhost", "127.0.0.1"));
      if (!Config.bind.equals("0.0.0.0") && !Config.bind.equals("::")) {
         names.add(Config.bind);
      }
      names.addAll(Config.tlsNames);
      List<String> out = new ArrayList<>();
      for (String n : names) {
         if (n.isBlank()) {
            continue;
         }
         if (!n.matches("[A-Za-z0-9.:-]+")) {
            throw new IllegalArgumentException("Invalid tlsNames entry: " + n);
         }
         boolean ip = n.matches("\\d{1,3}(\\.\\d{1,3}){3}") || n.contains(":");
         out.add((ip ? "ip:" : "dns:") + n.toLowerCase(Locale.ROOT));
      }
      return String.join(",", out);
   }

   private static void keytool(String... args) throws Exception {
      String exe = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "keytool.exe" : "keytool";
      Path tool = Path.of(System.getProperty("java.home"), "bin", exe);
      if (!Files.exists(tool)) {
         throw new IllegalStateException("keytool not found at " + tool + "; HTTPS needs a Java runtime that includes keytool");
      }
      List<String> cmd = new ArrayList<>();
      cmd.add(tool.toString());
      cmd.addAll(List.of(args));
      ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
      pb.environment().put("MCP_TLS_PW", Config.tlsPassword); // keeps the password off the process command line
      Process p = pb.start();
      String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
         throw new IllegalStateException("keytool failed: " + output.trim());
      }
   }
}
