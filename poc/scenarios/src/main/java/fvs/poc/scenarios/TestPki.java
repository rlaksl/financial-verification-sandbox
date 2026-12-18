package fvs.poc.scenarios;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509KeyManager;

/**
 * 테스트 실행 중에 키와 인증서를 만든다. 저장소에 키나 인증서를 두지 않는다.
 *
 * <p>JDK의 keytool로 EC P-256 키와 SHA256withECDSA 인증서를 만든다 (D-X75). 각 신원은 지정한
 * 폴더의 {@code <name>.p12} 파일 하나이며 별칭 {@value #ALIAS}에 개인키와 인증서 체인을 둔다.
 */
public final class TestPki {

  private static final String ALIAS = "key";

  private final Path dir;
  private final String password;

  public TestPki(Path dir) {
    this.dir = dir;
    byte[] random = new byte[16];
    new SecureRandom().nextBytes(random);
    this.password = HexFormat.of().formatHex(random);
  }

  public String password() {
    return password;
  }

  /** 자체 서명 인증서를 만든다. CA와 서버 인증서, M-2의 고객사 인증서에 쓴다. */
  public Path selfSigned(String name, String dn, String... extensions) {
    return selfSigned(name, dn, null, 2, "SHA256withECDSA", extensions);
  }

  /**
   * 유효기간과 서명 알고리즘을 지정해 자체 서명 인증서를 만든다 (M-2의 만료 인증서, 알고리즘 제약 확인용 인증서).
   * 키는 항상 EC P-256이다.
   *
   * @param startDate keytool {@code -startdate} 값(예: {@code -3d}). null이면 현재 시각
   * @param signatureAlgorithm 인증서 서명 알고리즘(예: {@code SHA256withECDSA})
   */
  public Path selfSigned(String name, String dn, String startDate, int validityDays, String signatureAlgorithm,
    String... extensions) {
    Path keyStore = dir.resolve(name + ".p12");
    List<String> args = new ArrayList<>(List.of(
      "-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1",
      "-sigalg", signatureAlgorithm, "-dname", dn, "-validity", Integer.toString(validityDays)));
    if (startDate != null) {
      args.add("-startdate");
      args.add(startDate);
    }
    args.addAll(extensionArgs(extensions));
    keytool(keyStore, args);
    return keyStore;
  }

  /**
   * issuer의 키로 서명한 인증서를 만든다.
   *
   * @param startDate keytool {@code -startdate} 값(예: {@code -2d}). null이면 현재 시각
   */
  public Path issue(Path issuer, String name, String dn, String startDate, int validityDays,
    String... extensions) {
    Path keyStore = dir.resolve(name + ".p12");
    Path csr = dir.resolve(name + ".csr");
    Path signed = dir.resolve(name + ".crt");
    keytool(keyStore, List.of(
      "-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1",
      "-sigalg", "SHA256withECDSA", "-dname", dn));
    keytool(keyStore, List.of("-certreq", "-alias", ALIAS, "-file", csr.toString()));

    List<String> args = new ArrayList<>(List.of(
      "-gencert", "-alias", ALIAS, "-sigalg", "SHA256withECDSA", "-infile", csr.toString(),
      "-outfile", signed.toString(), "-validity", Integer.toString(validityDays)));
    if (startDate != null) {
      args.add("-startdate");
      args.add(startDate);
    }
    args.addAll(extensionArgs(extensions));
    keytool(issuer, args);

    // keytool의 인증서 응답 가져오기는 신뢰 확인을 묻기 때문에 체인은 KeyStore API로 넣는다.
    try {
      KeyStore subject = load(keyStore);
      PrivateKey key = (PrivateKey) subject.getKey(ALIAS, password.toCharArray());
      List<Certificate> chain = new ArrayList<>();
      try (InputStream in = Files.newInputStream(signed)) {
        chain.add(CertificateFactory.getInstance("X.509").generateCertificate(in));
      }
      chain.addAll(List.of(load(issuer).getCertificateChain(ALIAS)));
      subject.setKeyEntry(ALIAS, key, password.toCharArray(), chain.toArray(Certificate[]::new));
      store(subject, keyStore);
    } catch (IOException | GeneralSecurityException e) {
      throw new IllegalStateException("failed to build certificate chain for " + name, e);
    }
    return keyStore;
  }

  /**
   * issuer가 서명한 CRL 파일을 만든다. revoked가 없으면 빈 CRL이다.
   *
   * <p>keytool {@code -gencrl}의 {@code -id}는 일련번호를 10진수로 받는다 (Temurin 25.0.5.1에서 실행 확인).
   */
  public Path crl(Path issuer, String name, X509Certificate... revoked) {
    Path crl = dir.resolve(name + ".crl");
    List<String> args = new ArrayList<>(List.of(
      "-gencrl", "-alias", ALIAS, "-sigalg", "SHA256withECDSA", "-file", crl.toString()));
    for (X509Certificate certificate : revoked) {
      args.add("-id");
      args.add(certificate.getSerialNumber().toString());
    }
    keytool(issuer, args);
    return crl;
  }

  /** 주어진 신원들의 인증서(체인의 첫 인증서)만 신뢰하는 PKCS12 신뢰 저장소를 만든다. */
  public Path trustStore(String name, Path... trusted) {
    Path trustStore = dir.resolve(name + ".p12");
    try {
      KeyStore store = KeyStore.getInstance("PKCS12");
      store.load(null, null);
      for (int i = 0; i < trusted.length; i++) {
        store.setCertificateEntry("trusted-" + i, certificate(trusted[i]));
      }
      store(store, trustStore);
    } catch (IOException | GeneralSecurityException e) {
      throw new IllegalStateException("failed to create trust store " + name, e);
    }
    return trustStore;
  }

  public X509Certificate certificate(Path keyStore) {
    try {
      return (X509Certificate) load(keyStore).getCertificate(ALIAS);
    } catch (IOException | GeneralSecurityException e) {
      throw new IllegalStateException("failed to read certificate", e);
    }
  }

  /**
   * 클라이언트용 SSLContext. keyStore가 null이면 클라이언트 인증서를 보내지 않는다.
   *
   * <p>JSSE 기본 키 관리자는 서버가 알린 CA 목록에 없는 발급자의 인증서를 고르지 않아, 신뢰하지
   * 않는 CA의 인증서가 서버에 도달하지 않는다. 서버의 검증을 시험하려고 keyStore의 인증서를 항상
   * 보낸다.
   */
  public SSLContext sslContext(Path keyStore, Path trustStore) {
    return sslContext(keyStore, trustStore, new AtomicInteger());
  }

  /**
   * certificateSelections에 서버의 인증서 요청을 받아 클라이언트 인증서를 고른 횟수를 센다. TLS 1.3 세션
   * 재개에서는 서버가 인증서를 요청하지 않으므로 늘지 않는다 (SC-G1A-07).
   */
  public SSLContext sslContext(Path keyStore, Path trustStore, AtomicInteger certificateSelections) {
    try {
      KeyManager[] keyManagers = null;
      if (keyStore != null) {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(load(keyStore), password.toCharArray());
        keyManagers = new KeyManager[] {
          new FixedAliasKeyManager((X509KeyManager) kmf.getKeyManagers()[0], certificateSelections)};
      }
      TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      tmf.init(load(trustStore));
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(keyManagers, tmf.getTrustManagers(), null);
      return context;
    } catch (IOException | GeneralSecurityException e) {
      throw new IllegalStateException("failed to create SSLContext", e);
    }
  }

  /**
   * 서버 쪽 SSLContext. 클라이언트 인증서는 요청하지 않으므로 신뢰 저장소를 두지 않는다 (SC-G1A-10의 TLS 종료 프록시).
   */
  public SSLContext serverSslContext(Path keyStore) {
    try {
      KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      kmf.init(load(keyStore), password.toCharArray());
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(kmf.getKeyManagers(), null, null);
      return context;
    } catch (IOException | GeneralSecurityException e) {
      throw new IllegalStateException("failed to create SSLContext", e);
    }
  }

  private KeyStore load(Path path) throws IOException, GeneralSecurityException {
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(path)) {
      store.load(in, password.toCharArray());
    }
    return store;
  }

  private void store(KeyStore store, Path path) throws IOException, GeneralSecurityException {
    try (OutputStream out = Files.newOutputStream(path)) {
      store.store(out, password.toCharArray());
    }
  }

  private static List<String> extensionArgs(String... extensions) {
    List<String> args = new ArrayList<>();
    for (String extension : extensions) {
      args.add("-ext");
      args.add(extension);
    }
    return args;
  }

  private static final class FixedAliasKeyManager extends X509ExtendedKeyManager {

    private final X509KeyManager delegate;
    private final AtomicInteger selections;

    FixedAliasKeyManager(X509KeyManager delegate, AtomicInteger selections) {
      this.delegate = delegate;
      this.selections = selections;
    }

    @Override
    public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
      selections.incrementAndGet();
      return ALIAS;
    }

    @Override
    public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
      selections.incrementAndGet();
      return ALIAS;
    }

    @Override
    public String[] getClientAliases(String keyType, Principal[] issuers) {
      return new String[] {ALIAS};
    }

    @Override
    public String[] getServerAliases(String keyType, Principal[] issuers) {
      return null;
    }

    @Override
    public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
      return null;
    }

    @Override
    public X509Certificate[] getCertificateChain(String alias) {
      return delegate.getCertificateChain(alias);
    }

    @Override
    public PrivateKey getPrivateKey(String alias) {
      return delegate.getPrivateKey(alias);
    }
  }

  private void keytool(Path keyStore, List<String> args) {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(args);
    command.addAll(List.of(
      "-keystore", keyStore.toString(), "-storetype", "PKCS12", "-storepass", password, "-noprompt"));
    Process process = null;
    try {
      // 출력은 파일로 받아야 waitFor의 제한 시간이 동작한다. stdin을 닫아 입력 대기 대신 실패하게 한다.
      Path output = Files.createTempFile(dir, "keytool-", ".log");
      process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
      process.getOutputStream().close();
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        throw new IllegalStateException("keytool timed out: " + args.getFirst());
      }
      if (process.exitValue() != 0) {
        // 명령줄에는 저장소 비밀번호가 있으므로 하위 명령과 keytool 메시지만 남기고 비밀번호는 가린다.
        String message = new String(Files.readAllBytes(output), StandardCharsets.UTF_8).replace(password, "<redacted>");
        throw new IllegalStateException("keytool " + args.getFirst() + " failed: " + message);
      }
    } catch (IOException e) {
      throw new IllegalStateException("failed to run keytool", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while running keytool", e);
    } finally {
      if (process != null && process.isAlive()) {
        process.destroyForcibly();
      }
    }
  }
}
