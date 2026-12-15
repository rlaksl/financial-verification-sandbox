package fvs.poc.scenarios;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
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
    try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(host, port)) {
      socket.setSoTimeout(TIMEOUT_MILLIS);
      SSLParameters parameters = socket.getSSLParameters();
      parameters.setEndpointIdentificationAlgorithm("HTTPS");
      socket.setSSLParameters(parameters);

      try {
        socket.startHandshake();
      } catch (IOException e) {
        return new Result(false, false, null, null, null, e);
      }
      String protocol = socket.getSession().getProtocol();
      boolean certificateSent = socket.getSession().getLocalCertificates() != null;

      try {
        OutputStream out = socket.getOutputStream();
        String request = "GET " + path + " HTTP/1.1\r\nHost: " + host + ":" + port
          + "\r\nConnection: close\r\n\r\n";
        out.write(request.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return parse(certificateSent, protocol, response);
      } catch (IOException e) {
        return new Result(true, certificateSent, protocol, null, null, e);
      }
    } catch (IOException e) {
      return new Result(false, false, null, null, null, e);
    }
  }

  private static Result parse(boolean certificateSent, String protocol, String response) throws IOException {
    int headerEnd = response.indexOf("\r\n\r\n");
    if (!response.startsWith("HTTP/1.1 ") || headerEnd < 0) {
      throw new IOException("not an HTTP/1.1 response");
    }
    int status = Integer.parseInt(response.substring(9, 12));
    return new Result(true, certificateSent, protocol, status, response.substring(headerEnd + 4), null);
  }
}
