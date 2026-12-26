# pAIr 판정 (QuerySentinel 실행 전 작성, @Query 98개 + 마이그레이션 기준)
J1 높음: users `lower(email) in` — UNIQUE(email)는 못 씀. lower(email) 인덱스 또는 정규화 저장 후 lower 제거
J2 중간: company_invites `lower(email)=.. and accepted_at is null` — 부분 인덱스는 revoked_at is null까지 요구해 못 씀
J3 중간: attempts `status = ?` 주기 조회 — status 인덱스 없음
J4 중간: proctor_events `received_at >= ? and type in` — received_at 인덱스 없음
J5 낮음: company_invites(company_id) 인덱스 없음
J6 낮음: exam_participants `last_seen_at < ?` 주기 점검 — 인덱스 없음
문제 아님: proctor_event_frames/stream_packs(session_id, 부분 인덱스), scorings RUNNING, scoring_batches WAITING, notifications
한계: 파생 메서드(findBy...)는 판정 안 함. 실제 데이터·실행 계획 없음.
