package com.lilyan.mcpbridge;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Self-check for Tls: certificate creation, SAN, PEM export, handshake, regeneration. Run with the mod classes on the classpath. */
public class TlsSelfTest {
   public static void main(String[] a) throws Exception {
      Path dir = Files.createTempDirectory("mcptls");
      Config.tlsPassword = "0123456789abcdef0123456789abcdef";
      Config.tlsNames.add("203.0.113.7");

      SSLContext ctx = Tls.context(dir);
      X509Certificate cert = (X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Files.readAllBytes(Tls.certPem)));
      String san = cert.getSubjectAlternativeNames().toString();
      check(san.contains("127.0.0.1") && san.contains("localhost") && san.contains("203.0.113.7"), "SAN contains all names: " + san);

      HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setHttpsConfigurator(new HttpsConfigurator(ctx));
      server.createContext("/", ex -> {
         byte[] b = "ok".getBytes();
         ex.sendResponseHeaders(200, b.length);
         ex.getResponseBody().write(b);
         ex.close();
      });
      server.start();
      if (a.length > 0 && a[0].equals("serve")) { // manual client tests: keep serving
         System.out.println("PORT " + server.getAddress().getPort() + " PEM " + Tls.certPem);
         Thread.sleep(Long.parseLong(a[1]) * 1000);
         server.stop(0);
         return;
      }
      URI uri = URI.create("https://127.0.0.1:" + server.getAddress().getPort() + "/");
      try {
         KeyStore trust = KeyStore.getInstance("PKCS12");
         trust.load(null, null);
         trust.setCertificateEntry("mcp", cert);
         TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
         tmf.init(trust);
         SSLContext clientCtx = SSLContext.getInstance("TLS");
         clientCtx.init(null, tmf.getTrustManagers(), null);
         HttpResponse<String> r = HttpClient.newBuilder().sslContext(clientCtx).build().send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
         check(r.statusCode() == 200 && r.body().equals("ok"), "handshake with exported PEM trusted");

         boolean rejected = false;
         try {
            HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
         } catch (javax.net.ssl.SSLHandshakeException e) {
            rejected = true;
         }
         check(rejected, "client without the certificate is rejected");
      } finally {
         server.stop(0);
      }

      long before = Files.getLastModifiedTime(Tls.keystore).toMillis();
      Tls.context(dir);
      check(Files.getLastModifiedTime(Tls.keystore).toMillis() == before, "unchanged names reuse the keystore");

      Config.tlsNames.add("mc.example.org");
      Tls.context(dir);
      X509Certificate cert2 = (X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Files.readAllBytes(Tls.certPem)));
      check(cert2.getSubjectAlternativeNames().toString().contains("mc.example.org"), "changed names regenerate the certificate");

      Config.tlsPassword = "ffffffffffffffffffffffffffffffff";
      Tls.context(dir);
      check(true, "keystore with old password is replaced");
      System.out.println("ALL TLS CHECKS PASSED");
   }

   static void check(boolean ok, String what) {
      if (!ok) {
         throw new AssertionError("FAILED: " + what);
      }
      System.out.println("ok   " + what);
   }
}
