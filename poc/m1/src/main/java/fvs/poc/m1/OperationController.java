package fvs.poc.m1;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * PoC 임시 보호 API (PoC 계획 1.2절의 공통 최소 보호 API, SC-G1A-09·10).
 *
 * <p>본문, 쿼리, Idempotency-Key, operationId를 받아 그대로 수락한다. 인증은 앞단 필터가 맡는다. 자원 이름, 본문
 * 형식, 응답은 실험용이며 정식 API 계약이 아니다. operationId의 고객사별 유일성은 확인하지 않는다(후속 관문).
 */
@RestController
class OperationController {

  /** @param content 업무 내용을 대신하는 문자열 */
  record OperationRequest(String operationId, String content) {
  }

  @PostMapping("/operations")
  ResponseEntity<String> create(@RequestParam Map<String, String> query,
    @RequestHeader("Idempotency-Key") String idempotencyKey, @RequestBody OperationRequest request) {
    return ResponseEntity.ok("accepted");
  }
}
