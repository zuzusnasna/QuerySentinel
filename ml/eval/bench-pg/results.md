| 번호 | 테이블 | 새 인덱스 컬럼 | 결과 행 | 시간(ms) 전→후 | 블록 전→후 | 인덱스 크기 | 판정 |
|---|---|---|---|---|---|---|---|
| 1 | tasks | `(base_task_id, task_id)` | 1 | 0.31 → 0.01 | 120 → 3 | 0.1MB | 있음(절대값 1ms 미만) |
| 2 | users | `(role, created_at)` | 1 | 19.96 → 0.36 | 8942 → 818 | 9.0MB | 있음 |
| 3 | exam_sessions | `(canceled_at, starts_at)` | 1 | 11.06 → 10.71 | 5049 → 5049 | 1.5MB | 없음(새 인덱스 안 씀) |
| 4 | attempts | `(deleted_at, started_at)` | 519 | 84.03 → 46.49 | 40488 → 12759 | 30.1MB | 있음 |
| 5 | attempts | `(status, attempt_id)` | 3332 | 33.45 → 0.32 | 35773 → 18 | 30.1MB | 있음 |
| 9 | credit_purchases | `(status, confirmation_started_at)` | 100 | 8.88 → 0.41 | 5882 → 77 | 1.6MB | 있음 |
| 10 | vision_server_requests | `(notified_at, request_id)` | 1087 | 1.75 → 0.65 | 408 → 405 | 1.5MB | 있음 |
| 11 | prompt_versions | `(name, version_id)` | 1 | 0.01 → 0.01 | 3 → 3 | 0.0MB | 없음(새 인덱스 안 씀) |
| 12 | tasks | `(parent_task_id)` | 25 | 0.23 → 0.03 | 120 → 48 | 0.1MB | 있음(절대값 1ms 미만) |
| 13 | task_gen_jobs | `(created_at)` | 1 | 2.83 → 0.39 | 1517 → 524 | 4.3MB | 있음 |
| 15 | service_announcements | `(closed_at, ends_at)` | 10 | 0.04 → 0.03 | 9 → 13 | 0.0MB | 없음(써도 안 줄어듦) |
| 16 | attempts | `(status, followups_done_at)` | 3332 | 39.00 → 1.63 | 35697 → 3338 | 29.6MB | 있음 |
| 18 | attempts | `(mode, forked_from_checkpoint_id, started_at, attempt_id)` | 326597 | 232.66 → 229.20 | 35817 → 35817 | 47.4MB | 없음(새 인덱스 안 씀) |
| 19 | attempts | `(forked_from_checkpoint_id)` | 50 | 35.87 → 0.09 | 35697 → 94 | 10.1MB | 있음 |
| 20 | chat_turns | `(role, created_at)` | 2797 | 88.37 → 10.16 | 49522 → 13919 | 60.1MB | 있음 |
| 21 | users | `(deleted_at, member_status, role)` | 1 | 13.10 → 0.02 | 8942 → 4 | 2.6MB | 있음 |
| 22 | users | `(member_status, deleted_at)` | 1 | 12.43 → 0.17 | 8942 → 258 | 2.4MB | 있음 |
| 24 | company_invites | `(accepted_at)` | 1 | 7.03 → 2.42 | 3244 → 2553 | 3.1MB | 있음 |
| 25 | credit_ledger | `(reason, created_at)` | 5456 | 25.86 → 15.97 | 41946 → 41184 | 19.8MB | 작음(1.3~2배) |
| 26 | credit_purchases | `(paid_at)` | 1 | 14.04 → 0.42 | 5806 → 515 | 4.2MB | 있음 |
| 27 | credit_purchases | `(status, refunded_at)` | 1 | 11.75 → 0.02 | 5806 → 3 | 1.6MB | 있음 |
| 28 | credit_purchases | `(user_id, purchase_id)` | 2 | 9.23 → 0.02 | 5806 → 6 | 6.0MB | 있음 |
| 29 | credit_purchases | `(status, refund_started_at)` | 100 | 10.34 → 0.36 | 5882 → 74 | 1.7MB | 있음 |
| 30 | proctor_event_frames | `(session_id, event_id, frame_id)` | 42 | 44.68 → 0.05 | 38538 → 10 | 77.4MB | 있음 |
| 31 | proctor_events | `(type, received_at)` | 23 | 109.69 → 2.30 | 61351 → 3347 | 75.9MB | 있음 |
| 32 | rating_events | `(season_id)` | 22731 | 13.62 → 8.59 | 3128 → 3149 | 1.2MB | 작음(1.3~2배) |
| 33 | users | `(role, member_status)` | 195997 | 79.21 → 78.41 | 8707 → 8707 | 2.0MB | 없음(새 인덱스 안 씀) |
| 34 | scorings | `(started_at)` | 2678 | 50.89 → 10.12 | 31319 → 13482 | 21.4MB | 있음 |
| 35 | scoring_batches | `(attempt_id, status)` | 1 | 0.01 → 0.01 | 3 → 3 | 5.9MB | 없음(새 인덱스 안 씀) |
| 37 | tasks | `(usage, status)` | 511 | 0.37 → 0.15 | 120 → 123 | 0.0MB | 없음(써도 안 줄어듦) |
| 38 | attempts | `(task_id)` | 1 | 6.50 → 0.04 | 3880 → 5 | 6.9MB | 있음 |
| 39 | task_gen_calls | `(created_at)` | 1 | 14.99 → 0.30 | 8000 → 513 | 4.3MB | 있음 |
| 40 | task_gen_jobs | `(status, finished_at)` | 200 | 17.85 → 0.15 | 11839 → 185 | 6.0MB | 있음 |
| 41 | task_questions | `(task_id, stage, active, seq)` | 2 | 0.74 → 0.02 | 155 → 4 | 0.6MB | 있음(절대값 1ms 미만) |
| 42 | question_choices | `(question_id, choice_id)` | 7 | 1.50 → 0.02 | 442 → 10 | 1.8MB | 있음 |
| 43 | scorings | `(attempt_id, status, scoring_id)` | 1 | 0.02 → 0.02 | 5 → 4 | 38.7MB | 없음(써도 안 줄어듦) |
| 44 | task_files | `(path)` | 1 | 8.55 → 0.01 | 6668 → 4 | 18.2MB | 있음 |
| 45 | task_questions | `(task_id, stage, seq)` | 2 | 0.52 → 0.02 | 155 → 4 | 0.6MB | 있음(절대값 1ms 미만) |
| 46 | exam_session_tasks | `(task_id)` | 1 | 5.13 → 0.02 | 1457 → 3 | 1.3MB | 있음 |
| 61 | exam_sessions | `(canceled_at, ends_at)` | 20 | 10.28 → 5.75 | 14044 → 12561 | 1.5MB | 작음(1.3~2배) |
| 64 | exam_sessions | `(server_vision, canceled_at, ends_at)` | 97 | 7.41 → 4.10 | 2017 → 510 | 2.0MB | 있음 |
| 67 | scoring_batches | `(status, lease_until)` | 3996 | 1.54 → 1.39 | 81 → 81 | 1.6MB | 없음(써도 안 줄어듦) |
| 74 | season_results | `(user_id)` | 1 | 5.38 → 0.01 | 1870 → 4 | 4.0MB | 있음 |
| 75 | company_inquiries | `(company_id)` | 41 | 8.45 → 0.03 | 6052 → 43 | 1.4MB | 있음 |
| 76 | task_issue_reports | `(user_id)` | 2 | 6.32 → 0.03 | 3710 → 5 | 4.0MB | 있음 |
| 77 | chat_attachments | `(task_file_id)` | 3 | 7.88 → 0.01 | 6452 → 6 | 3.8MB | 있음 |
| 79 | company_invites | `(company_id)` | 28 | 5.13 → 0.04 | 3244 → 30 | 1.1MB | 있음 |
| 80 | task_stars | `(attempt_id)` | 2 | 4.81 → 0.02 | 1505 → 5 | 3.1MB | 있음 |
| 84 | judge_verdicts | `(judge_call_id)` | 5 | 15.81 → 0.02 | 8334 → 8 | 18.8MB | 있음 |
| 85 | scoring_batches | `(scoring_id)` | 2 | 5.80 → 0.01 | 3282 → 5 | 4.2MB | 있음 |
| 86 | question_sources | `(task_file_id)` | 2 | 5.70 → 0.02 | 2666 → 5 | 3.8MB | 있음 |
| 87 | chunks | `(task_id)` | - | - | - | - | 미측정: ERROR:  relation "chunks" does not exist |
| J1 | users | `(lower(email))` | 20 | 26.77 → 3.70 | 9024 → 78 | 9.0MB | 있음 |
| J2 | company_invites | `(lower(email))` | 1 | 6.41 → 0.02 | 3244 → 4 | 4.4MB | 있음 |
| J3a | attempts | `(status, attempt_id) where status <> 'DONE'` | 3332 | 32.72 → 0.32 | 35773 → 16 | 0.9MB | 있음 |
| J3b | attempts | `(status, attempt_id) where status <> 'DONE'` | 3332 | 39.03 → 1.45 | 35697 → 3351 | 0.9MB | 있음 |
| J4 | proctor_events | `(received_at)` | 188 | 112.56 → 4.08 | 60015 → 6747 | 42.9MB | 있음 |
| J5 | company_invites | `(company_id)` | 28 | 4.96 → 0.04 | 3244 → 30 | 1.1MB | 있음 |
| J6 | exam_participants | `(last_seen_at)` | 119 | 63.91 → 66.80 | 38803 → 38803 | 21.1MB | 없음(새 인덱스 안 씀) |
