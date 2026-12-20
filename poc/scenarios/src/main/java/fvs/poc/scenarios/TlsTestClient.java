package fvs.poc.scenarios;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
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
   * @param requestBytes 이 요청으로 쓴 HTTP 요청의 바이트 수. 요청을 쓰지 못했으면 0
   */
  public record Result(boolean handshakeCompleted, boolean clientCertificateSent, String protocol,
    Integer status, String body, IOException failure, int requestBytes) {
  }

  /**
   * HTTP 요청. target은 경로와 쿼리 문자열이다. body가 null이면 본문과 Content-Length를 보내지 않는다.
   */
  public record Request(String method, String target, Map<String, String> headers, byte[] body) {

    public static Request get(String path) {
      return new Request("GET", path, Map.of(), null);
    }
  }

  public static Result get(SSLContext context, String host, int port, String path) {
    return send(context, host, port, List.of(Request.get(path)), index -> {
    }).getFirst();
  }

  /**
   * 한 TLS 연결에서 요청을 두 번 보내고 두 요청 사이에 between을 실행한다 (SC-G1A-06: 연결 유지 중 상태 변경).
   * 핸드셰이크에 실패하거나 첫 요청이 응답을 받지 못하면 결과는 하나다.
   */
  public static List<Result> getTwice(SSLContext context, String host, int port, String path, Runnable between) {
    return send(context, host, port, List.of(Request.get(path), Request.get(path)), index -> {
      if (index == 1) {
        between.run();
      }
    });
  }

  /**
   * 한 TLS 연결에서 requests를 차례로 보내고, 각 요청을 쓰기 직전에 beforeRequest(요청 순번, 0부터)를 실행한다.
   * 마지막 요청은 Connection: close로 보낸다. 핸드셰이크에 실패하거나 어떤 요청이 응답을 받지 못하면 그 결과까지만
   * 반환한다.
   */
  public static List<Result> send(SSLContext context, String host, int port, List<Request> requests,
    IntConsumer beforeRequest) {
    try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(host, port)) {
      socket.setSoTimeout(TIMEOUT_MILLIS);
      SSLParameters parameters = socket.getSSLParameters();
      parameters.setEndpointIdentificationAlgorithm("HTTPS");
      socket.setSSLParameters(parameters);

      try {
        socket.startHandshake();
      } catch (IOException e) {
        return List.of(new Result(false, false, null, null, null, e, 0));
      }
      String protocol = socket.getSession().getProtocol();
      boolean certificateSent = socket.getSession().getLocalCertificates() != null;

      List<Result> results = new ArrayList<>();
      for (int i = 0; i < requests.size(); i++) {
        beforeRequest.accept(i);
        Result result = exchange(socket, host, port, requests.get(i), i == requests.size() - 1, certificateSent,
          protocol);
        results.add(result);
        if (result.status() == null) {
          break;
        }
      }
      return results;
    } catch (IOException e) {
      return List.of(new Result(false, false, null, null, null, e, 0));
    }
  }

  private static Result exchange(SSLSocket socket, String host, int port, Request request, boolean last,
    boolean certificateSent, String protocol) {
    byte[] encoded = encode(request, host + ":" + port, last);
    try {
      OutputStream out = socket.getOutputStream();
      out.write(encoded);
      out.flush();
      return read(socket.getInputStream(), last, certificateSent, protocol, encoded.length);
    } catch (IOException e) {
      return new Result(true, certificateSent, protocol, null, null, e, encoded.length);
    }
  }

  private static byte[] encode(Request request, String authority, boolean last) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Host", authority);
    headers.putAll(request.headers());
    if (request.body() != null) {
      headers.put("Content-Length", Integer.toString(request.body().length));
    }
    if (last) {
      headers.put("Connection", "close");
    }
    StringBuilder head = new StringBuilder(request.method() + " " + request.target() + " HTTP/1.1\r\n");
    headers.forEach((name, value) -> head.append(name).append(": ").append(value).append("\r\n"));
    head.append("\r\n");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(head.toString().getBytes(StandardCharsets.US_ASCII));
    if (request.body() != null) {
      out.writeBytes(request.body());
    }
    return out.toByteArray();
  }

  // 같은 연결에서 다음 응답을 읽을 수 있도록 헤더 끝까지 읽은 뒤 본문은 Content-Length만큼만 읽는다.
  // Content-Length가 없는 응답(Spring 오류 응답의 chunked 등)은 연결을 닫는 마지막 요청에서만 받고, 본문은 연결이
  // 닫힐 때까지 그대로 읽는다(chunk 구분자 포함).
  private static Result read(InputStream in, boolean last, boolean certificateSent, String protocol,
    int requestBytes) throws IOException {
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
        new String(in.readAllBytes(), StandardCharsets.UTF_8), null, requestBytes);
    }
    byte[] body = in.readNBytes(length);
    if (body.length != length) {
      throw new EOFException("connection closed before the end of the response body");
    }
    return new Result(true, certificateSent, protocol, status, new String(body, StandardCharsets.UTF_8), null,
      requestBytes);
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
