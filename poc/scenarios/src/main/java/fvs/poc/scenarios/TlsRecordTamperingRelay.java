package fvs.poc.scenarios;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * SC-G1A-09: 테스트 클라이언트와 애플리케이션 사이의 실제 전송 경로에 두는 TCP 중계 (변조 프록시, PoC 계획 1.2절).
 *
 * <p>TLS 레코드 헤더(유형, 버전, 길이)만 해석하고 복호화하지 않는다. 무장하면 클라이언트 → 서버 방향의 다음
 * application_data 레코드 하나에 변조나 삽입을 적용하고, 적용한 레코드를 기록한다. 서버 → 클라이언트 방향은 그대로
 * 전달한다. 연결 하나만 받는다.
 */
public final class TlsRecordTamperingRelay implements AutoCloseable {

  private static final int APPLICATION_DATA = 23;
  private static final int HEADER_LENGTH = 5;

  public enum Action {
    /** 대상 레코드의 암호문 가운데 1바이트를 바꾼다. */
    MODIFY,
    /** 대상 레코드 앞에 직전 application_data 레코드를 한 번 더 넣는다. */
    INSERT
  }

  /**
   * @param recordIndex 클라이언트 → 서버 방향의 레코드 순번 (0부터, 모든 유형 포함)
   * @param contentType 대상 레코드의 유형
   * @param length 대상 레코드의 본문 길이 (헤더 제외)
   * @param previousLength 직전 application_data 레코드의 본문 길이. 없으면 -1. INSERT는 이 레코드를 넣었다
   */
  public record Applied(Action action, int recordIndex, int contentType, int length, int previousLength) {
  }

  private final ServerSocket listener;
  private final String targetHost;
  private final int targetPort;
  private final AtomicReference<Action> armed = new AtomicReference<>();
  private final List<Applied> applied = new CopyOnWriteArrayList<>();
  private final List<Socket> sockets = new CopyOnWriteArrayList<>();

  public TlsRecordTamperingRelay(String targetHost, int targetPort) {
    this.targetHost = targetHost;
    this.targetPort = targetPort;
    try {
      listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    } catch (IOException e) {
      throw new IllegalStateException("failed to open relay", e);
    }
    Thread.ofPlatform().daemon().name("tls-record-relay").start(this::acceptOne);
  }

  public int port() {
    return listener.getLocalPort();
  }

  /** 클라이언트 → 서버 방향의 다음 application_data 레코드에 action을 적용한다. */
  public void arm(Action action) {
    armed.set(action);
  }

  public List<Applied> applied() {
    return List.copyOf(applied);
  }

  private void acceptOne() {
    try {
      Socket client = listener.accept();
      sockets.add(client);
      Socket server = new Socket(targetHost, targetPort);
      sockets.add(server);
      Thread.ofPlatform().daemon().name("tls-record-relay-s2c").start(() -> copy(server, client));
      relayClientRecords(client, server);
    } catch (IOException e) {
      // 한쪽이 닫히면 중계를 끝낸다.
    } finally {
      close();
    }
  }

  private void relayClientRecords(Socket client, Socket server) throws IOException {
    DataInputStream in = new DataInputStream(client.getInputStream());
    OutputStream out = server.getOutputStream();
    byte[] previousApplicationData = null;
    for (int index = 0; ; index++) {
      byte[] header = new byte[HEADER_LENGTH];
      try {
        in.readFully(header);
      } catch (EOFException e) {
        return;
      }
      int contentType = header[0] & 0xFF;
      int length = ((header[3] & 0xFF) << 8) | (header[4] & 0xFF);
      byte[] record = new byte[HEADER_LENGTH + length];
      System.arraycopy(header, 0, record, 0, HEADER_LENGTH);
      in.readFully(record, HEADER_LENGTH, length);

      if (contentType == APPLICATION_DATA) {
        Action action = armed.getAndSet(null);
        int previousLength = previousApplicationData == null ? -1 : previousApplicationData.length - HEADER_LENGTH;
        if (action == Action.MODIFY) {
          record[HEADER_LENGTH + length / 2] ^= 0x01;
          applied.add(new Applied(action, index, contentType, length, previousLength));
        } else if (action == Action.INSERT && previousApplicationData != null) {
          out.write(previousApplicationData);
          applied.add(new Applied(action, index, contentType, length, previousLength));
        }
        previousApplicationData = record.clone();
      }
      out.write(record);
      out.flush();
    }
  }

  private void copy(Socket from, Socket to) {
    try (InputStream in = from.getInputStream()) {
      in.transferTo(to.getOutputStream());
    } catch (IOException e) {
      // 한쪽이 닫히면 중계를 끝낸다.
    } finally {
      close();
    }
  }

  @Override
  public void close() {
    try {
      listener.close();
    } catch (IOException ignored) {
      // 테스트 정리 단계
    }
    for (Socket socket : sockets) {
      try {
        socket.close();
      } catch (IOException ignored) {
        // 테스트 정리 단계
      }
    }
  }
}
