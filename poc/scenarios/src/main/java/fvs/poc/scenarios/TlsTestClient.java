package fvs.poc.scenarios;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

/**
 * 실제 TLS 연결로 HTTP 요청을 보내는 테스트 고객사 클라이언트.
 *
 * <p>HTTP 클라이언트 라이브러리 대신 SSLSocket을 직접 써서 핸드셰이크 완료와 HTTP 응답 수신을
 * 따로 기록한다 (SC-G1A-02: 거부 단계 기록).
 */
public final class TlsTestClient {

  private static final int TIMEOUT_MILLIS = 10_000;

  private TlsTestClient() {
  }

  /**
   * @param handshakeCompleted 클라이언트 쪽에서 {@code startHandshake()}가 정상 반환했는지
   * @param clientCertificateSent 핸드셰이크에서 클라이언트 인증서를 보냈는지
   * @param protocol 핸드셰이크가 끝난 뒤의 TLS 버전. 핸드셰이크 실패 시 null
   * @param status HTTP 상태 코드. 응답을 받지 못했으면 null
   * @param failure 응답을 받지 못한 원인. 응답을 받았으면 null
   */
  public record Result(boolean handshakeCompleted, boolean clientCertificateSent, String protocol,
    Integer status, String body, IOException failure) {
  }

  public static Result get(SSLContext context, String host, int port, String path) {
    return send(context, host, port, path, null).getFirst();
  }

  /**
   * 한 TLS 연결에서 요청을 두 번 보내고 두 요청 사이에 between을 실행한다 (SC-G1A-06: 연결 유지 중 상태 변경).
   * 핸드셰이크에 실패하거나 첫 요청이 응답을 받지 못하면 결과는 하나다.
   */
  public static List<Result> getTwice(SSLContext context, String host, int port, String path, Runnable between) {
    return send(context, host, port, path, between);
  }

  private static List<Result> send(SSLContext context, String host, int port, String path, Runnable between) {
    try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(host, port)) {
      socket.setSoTimeout(TIMEOUT_MILLIS);
      SSLParameters parameters = socket.getSSLParameters();
      parameters.setEndpointIdentificationAlgorithm("HTTPS");
      socket.setSSLParameters(parameters);

      try {
        socket.startHandshake();
      } catch (IOException e) {
        return List.of(new Result(false, false, null, null, null, e));
      }
      String protocol = socket.getSession().getProtocol();
      boolean certificateSent = socket.getSession().getLocalCertificates() != null;

      List<Result> results = new ArrayList<>();
      results.add(exchange(socket, host, port, path, between == null, certificateSent, protocol));
      if (between != null && results.getFirst().status() != null) {
        between.run();
        results.add(exchange(socket, host, port, path, true, certificateSent, protocol));
      }
      return results;
    } catch (IOException e) {
      return List.of(new Result(false, false, null, null, null, e));
    }
  }

  private static Result exchange(SSLSocket socket, String host, int port, String path, boolean last,
    boolean certificateSent, String protocol) {
    try {
      OutputStream out = socket.getOutputStream();
      String request = "GET " + path + " HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n"
        + (last ? "Connection: close\r\n" : "") + "\r\n";
      out.write(request.getBytes(StandardCharsets.US_ASCII));
      out.flush();
      return read(socket.getInputStream(), last, certificateSent, protocol);
    } catch (IOException e) {
      return new Result(true, certificateSent, protocol, null, null, e);
    }
  }

  // 같은 연결에서 다음 응답을 읽을 수 있도록 헤더 끝까지 읽은 뒤 본문은 Content-Length만큼만 읽는다.
  // Content-Length가 없는 응답(Spring 오류 응답의 chunked 등)은 연결을 닫는 마지막 요청에서만 받고, 본문은 연결이
  // 닫힐 때까지 그대로 읽는다(chunk 구분자 포함).
  private static Result read(InputStream in, boolean last, boolean certificateSent, String protocol)
    throws IOException {
    ByteArrayOutputStream head = new ByteArrayOutputStream();
    int lastFour = 0;
    while (lastFour != 0x0D0A0D0A) {
      int b = in.read();
      if (b < 0) {
        throw new EOFException("connection closed before the end of the response header");
      }
      head.write(b);
      lastFour = (lastFour << 8) | b;
    }
    String header = head.toString(StandardCharsets.US_ASCII);
    if (!header.startsWith("HTTP/1.1 ")) {
      throw new IOException("not an HTTP/1.1 response");
    }
    int status = Integer.parseInt(header.substring(9, 12));
    Integer length = contentLength(header);
    if (length == null) {
      if (!last) {
        throw new IOException("response without Content-Length");
      }
      return new Result(true, certificateSent, protocol, status,
        new String(in.readAllBytes(), StandardCharsets.UTF_8), null);
    }
    byte[] body = in.readNBytes(length);
    if (body.length != length) {
      throw new EOFException("connection closed before the end of the response body");
    }
    return new Result(true, certificateSent, protocol, status, new String(body, StandardCharsets.UTF_8), null);
  }

  private static Integer contentLength(String header) {
    for (String line : header.split("\r\n")) {
      int colon = line.indexOf(':');
      if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
        return Integer.parseInt(line.substring(colon + 1).trim());
      }
    }
    return null;
  }
}
