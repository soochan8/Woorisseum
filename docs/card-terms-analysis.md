# 카드 조건 자료와 개인정보

- 카드 조건은 현재 자료 첨부·직접 입력·확인·저장 방식이다. 자동 AI 분석 전송 경로는 제거했다.
- 지출 캡처 OCR과 카드 뒷번호 매칭은 기기 안에서 실행한다.
- 기존 자료·조건은 보존하며 자동 전송하지 않는다.
- 과거 `analyze-card-terms`를 배포했다면 해당 함수를 삭제하거나 저장소의 410 차단 함수로 교체한다. Supabase Secrets의 `GEMINI_FREE_API_KEY`, `GEMINI_FREE_PROJECT_CONFIRMED`도 삭제한다.
- 이전 SQL 파일은 이미 적용한 서버 변경 이력이므로 임의 삭제하지 않는다.

암호화 저장·기존 배포 정리·검증 범위는 [개인정보 보호 문서](privacy-security.md)를 참고한다.
