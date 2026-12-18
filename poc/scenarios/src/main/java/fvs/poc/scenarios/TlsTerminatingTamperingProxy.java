package fvs.poc.scenarios;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

/**
 * SC-G1A-10: TLS를 종료하고 평문 상태의 요청을 바꿔 애플리케이션에 전달하는 테스트용 변조 프록시 (PoC 계획 1.2절).
 *
 * <p>침해된 L7 프록시(A3-b)를 재현한다. D-X74의 HAProxy 구성이 아니다. 고객사 인증서를 요청하지 않고, 고객사 신원을
 * 애플리케이션에 전달하지도 않는다. 다음 구간은 upstream이 null이면 평문으로, 아니면 그 SSLContext의 인증서로 TLS를
 * 다시 맺어 보낸다(재암호화).
 *
 * <p>연결마다 HTTP/1.1 요청 하나를 Content-Length 본문까지 읽어 한 번 전달하고, 응답을 연결이 닫힐 때까지 그대로
 * 돌려준 뒤 닫는다. chunked 요청은 다루지 않는다.
 */
public final class TlsTerminatingTamperingProxy implements AutoCloseable {

  public enum Part {
    /** 요청 줄의 경로와 쿼리 */
    TARGET,
    /** 헤더 값 */
    HEADER,
    /** 본문 (UTF-8) */
    BODY
  }

  public record Rewrite(Part part, String from, String to) {
  }

  /**
   * @param rewrite 적용한 변조. 변조하지 않았으면 null
   * @param upstreamFailure 다음 구간 연결이나 전달에 실패한 원인. 성공했으면 null
   */
  public record Forwarded(Rewrite rewrite, String upstreamFailure) {
  }

  private final ServerSocket listener;
  private final String targetHost;
  private final int targetPort;
  private final SSLContext upstream;
  private final AtomicReference<Rewrite> nextRewrite = new AtomicReference<>();
  private final List<Forwarded> forwarded = new CopyOnWriteArrayList<>();

  public TlsTerminatingTamperingProxy(SSLContext downstream, String targetHost, int targetPort, SSLContext upstream) {
    this.targetHost = targetHost;
    this.targetPort = targetPort;
    this.upstream = upstream;
    try {
      listener = downstream.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getLoopbackAddress());
    } catch (IOException e) {
      throw new IllegalStateException("failed to open proxy", e);
    }
    Thread.ofPlatform().daemon().name("tls-terminating-proxy").start(this::acceptLoop);
  }

  public int port() {
    return listener.getLocalPort();
  }

  /** 다음 요청 하나에 rewrite를 적용한다. null이면 바꾸지 않고 전달한다. */
  public void rewriteNext(Rewrite rewrite) {
    nextRewrite.set(rewrite);
  }

  public List<Forwarded> forwarded() {
    return List.copyOf(forwarded);
  }

  private void acceptLoop() {
    while (!listener.isClosed()) {
      try (Socket client = listener.accept()) {
        handle(client);
      } catch (IOException e) {
        // 연결 하나가 실패해도 다음 연결을 받는다. 닫혔으면 루프가 끝난다.
      }
    }
  }

  private void handle(Socket client) throws IOException {
    InputStream in = client.getInputStream();
    String head = readHead(in);
    List<String> lines = new ArrayList<>(List.of(head.split("\r\n")));
    String requestLine = lines.removeFirst();
    byte[] body = in.readNBytes(contentLength(lines));

    Rewrite rewrite = nextRewrite.getAndSet(null);
    Rewrite applied = null;
    if (rewrite != null) {
      switch (rewrite.part()) {
        case TARGET -> {
          if (requestLine.contains(rewrite.from())) {
            requestLine = requestLine.replace(rewrite.from(), rewrite.to());
            applied = rewrite;
          }
        }
        case HEADER -> {
          for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(rewrite.from())) {
              lines.set(i, lines.get(i).replace(rewrite.from(), rewrite.to()));
              applied = rewrite;
            }
          }
        }
        case BODY -> {
          String text = new String(body, StandardCharsets.UTF_8);
          if (text.contains(rewrite.from())) {
            body = text.replace(rewrite.from(), rewrite.to()).getBytes(StandardCharsets.UTF_8);
            applied = rewrite;
          }
        }
      }
    }

    StringBuilder out = new StringBuilder(requestLine).append("\r\n");
    for (String line : lines) {
      String name = line.substring(0, Math.max(line.indexOf(':'), 0)).trim();
      if (!name.equalsIgnoreCase("Content-Length") && !name.equalsIgnoreCase("Connection")) {
        out.append(line).append("\r\n");
      }
    }
    out.append("Content-Length: ").append(body.length).append("\r\nConnection: close\r\n\r\n");

    OutputStream toClient = client.getOutputStream();
    try (Socket server = connectUpstream()) {
      OutputStream toServer = server.getOutputStream();
      toServer.write(out.toString().getBytes(StandardCharsets.US_ASCII));
      toServer.write(body);
      toServer.flush();
      byte[] response = server.getInputStream().readAllBytes();
      forwarded.add(new Forwarded(applied, null));
      toClient.write(response);
    } catch (IOException e) {
      forwarded.add(new Forwarded(applied, e.getClass().getName() + ": " + e.getMessage()));
      toClient.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        .getBytes(StandardCharsets.US_ASCII));
    }
    toClient.flush();
  }

  private Socket connectUpstream() throws IOException {
    if (upstream == null) {
      return new Socket(targetHost, targetPort);
    }
    SSLSocket socket = (SSLSocket) upstream.getSocketFactory().createSocket(targetHost, targetPort);
    SSLParameters parameters = socket.getSSLParameters();
    parameters.setEndpointIdentificationAlgorithm("HTTPS");
    socket.setSSLParameters(parameters);
    return socket;
  }

  private static String readHead(InputStream in) throws IOException {
    ByteArrayOutputStream head = new ByteArrayOutputStream();
    int lastFour = 0;
    while (lastFour != 0x0D0A0D0A) {
      int b = in.read();
      if (b < 0) {
        throw new EOFException("connection closed before the end of the request header");
      }
      head.write(b);
      lastFour = (lastFour << 8) | b;
    }
    String text = head.toString(StandardCharsets.US_ASCII);
    return text.substring(0, text.length() - 4);
  }

  private static int contentLength(List<String> headerLines) {
    for (String line : headerLines) {
      int colon = line.indexOf(':');
      if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
        return Integer.parseInt(line.substring(colon + 1).trim());
      }
    }
    return 0;
  }

  @Override
  public void close() {
    try {
      listener.close();
    } catch (IOException ignored) {
      // 테스트 정리 단계
    }
  }
}
