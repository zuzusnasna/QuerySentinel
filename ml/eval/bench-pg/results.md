| 번호 | 테이블 | 새 인덱스 컬럼 | 결과 행 | 시간(ms) 전→후 | 블록 전→후 | 인덱스 크기 | 판정 |
|---|---|---|---|---|---|---|---|
| 1 | task_questions | `(task_id, stage, active, seq)` | 2 | 1.01 → 0.04 | 155 → 4 | 0.6MB | 있음(절대값 1ms 미만) |
| 2 | users | `(role, created_at)` | 1 | 32.12 → 0.62 | 8942 → 769 | 9.0MB | 있음 |
| 3 | exam_sessions | `(canceled_at, session_id, starts_at)` | 253 | 102.70 → 100.84 | 38796 → 38796 | 2.0MB | 없음(새 인덱스 안 씀) |
| 4 | tasks | `(base_task_id, task_id)` | 1 | 0.47 → 0.02 | 120 → 3 | 0.1MB | 있음(절대값 1ms 미만) |
| 5 | attempts | `(status, attempt_id)` | 3332 | 54.66 → 0.55 | 35771 → 18 | 30.1MB | 있음 |
| 9 | companies | `(deleted_at, company_id)` | 4750 | 0.74 → 0.76 | 163 → 163 | 0.2MB | 없음(새 인덱스 안 씀) |
| 10 | credit_purchases | `(status, confirmation_started_at)` | 100 | 19.59 → 0.54 | 5880 → 77 | 1.6MB | 있음 |
| 11 | vision_server_requests | `(notified_at, request_id)` | 1087 | 2.54 → 1.03 | 408 → 405 | 1.5MB | 있음 |
| 12 | prompt_versions | `(name, version_id)` | 1 | 0.02 → 0.02 | 3 → 3 | 0.0MB | 없음(새 인덱스 안 씀) |
| 13 | question_choices | `(question_id, choice_id)` | 7 | 2.59 → 0.05 | 442 → 10 | 1.8MB | 있음 |
| 14 | tasks | `(parent_task_id)` | 25 | 0.41 → 0.08 | 120 → 48 | 0.1MB | 있음(절대값 1ms 미만) |
| 16 | service_announcements | `(closed_at, ends_at)` | 10 | 0.05 → 0.04 | 9 → 13 | 0.0MB | 없음(써도 안 줄어듦) |
| 17 | attempts | `(status, followups_done_at)` | 3332 | 53.25 → 3.77 | 35697 → 3338 | 29.6MB | 있음 |
| 18 | attempts | `(deleted_at, started_at)` | 2 | 198.40 → 50.66 | 62539 → 11409 | 30.1MB | 있음 |
| 19 | attempts | `(forked_from_checkpoint_id)` | 51 | 65.74 → 0.10 | 35697 → 94 | 10.1MB | 있음 |
| 20 | users | `(deleted_at, member_status, role)` | 1 | 23.69 → 0.03 | 8942 → 4 | 2.6MB | 있음 |
| 21 | users | `(member_status, deleted_at)` | 1 | 24.11 → 0.38 | 8942 → 265 | 2.4MB | 있음 |
| 23 | company_invites | `(accepted_at)` | 1 | 14.54 → 5.83 | 3244 → 2553 | 3.1MB | 있음 |
| 24 | credit_ledger | `(reason, created_at)` | 5456 | 39.30 → 27.12 | 41949 → 41187 | 19.8MB | 작음(1.3~2배) |
| 25 | credit_purchases | `(paid_at)` | 1 | 31.95 → 0.77 | 5806 → 571 | 4.2MB | 있음 |
| 26 | credit_purchases | `(status, refunded_at)` | 1 | 17.75 → 0.03 | 5806 → 3 | 1.6MB | 있음 |
| 27 | credit_purchases | `(user_id, purchase_id)` | 1 | 13.81 → 0.01 | 5806 → 5 | 6.0MB | 있음 |
| 28 | credit_purchases | `(status, refund_started_at)` | 100 | 17.56 → 0.94 | 5880 → 74 | 1.7MB | 있음 |
| 29 | proctor_event_frames | `(session_id, event_id, frame_id)` | 50 | 88.53 → 0.07 | 38536 → 12 | 77.4MB | 있음 |
| 30 | rating_events | `(season_id)` | 22731 | 36.32 → 25.03 | 3128 → 3149 | 1.2MB | 작음(1.3~2배) |
| 31 | scoring_batches | `(attempt_id, status)` | 1 | 0.02 → 0.02 | 3 → 3 | 5.9MB | 없음(새 인덱스 안 씀) |
| 33 | task_files | `(path)` | 1 | 19.92 → 0.03 | 6668 → 4 | 18.2MB | 있음 |
| 34 | task_questions | `(task_id, stage, seq)` | 2 | 1.29 → 0.04 | 155 → 4 | 0.6MB | 있음 |
| 35 | tasks | `(usage, status)` | 511 | 0.83 → 0.55 | 120 → 123 | 0.0MB | 없음(써도 안 줄어듦) |
| 36 | attempts | `(task_id)` | 1 | 16.51 → 0.07 | 3880 → 5 | 6.9MB | 있음 |
| 37 | exam_session_tasks | `(task_id)` | 1 | 9.86 → 0.03 | 1457 → 3 | 1.3MB | 있음 |
| 38 | task_gen_calls | `(created_at)` | 1 | 33.07 → 0.89 | 8000 → 508 | 4.3MB | 있음 |
| 39 | task_gen_jobs | `(created_at)` | 1 | 6.59 → 0.93 | 1528 → 533 | 4.3MB | 있음 |
| 40 | task_gen_jobs | `(status, finished_at)` | 200 | 36.95 → 0.23 | 11837 → 185 | 6.0MB | 있음 |
| 41 | exam_participants | `(session_id, participant_id)` | 22 | 0.06 → 0.06 | 25 → 25 | 30.1MB | 없음(써도 안 줄어듦) |
| 42 | exam_audit_logs | `(session_id, audit_id)` | 15 | 0.02 → 0.04 | 18 → 19 | 30.1MB | 없음(써도 안 줄어듦) |
| 43 | proctor_events | `(snapshot_deleted_at, participant_id, proctor_event_id)` | 18696 | 266.22 → 253.16 | 97281 → 79013 | 77.3MB | 없음(써도 안 줄어듦) |
| 44 | scoring_batches | `(status, batch_job_id)` | 3996 | 0.97 → 0.47 | 81 → 20 | 6.0MB | 있음(절대값 1ms 미만) |
| 45 | scorings | `(attempt_id, status, scoring_id)` | 1 | 0.03 → 0.04 | 5 → 4 | 38.7MB | 없음(써도 안 줄어듦) |
| 46 | attempt_events | `(attempt_id, event_id)` | 3 | 0.02 → 0.03 | 6 → 6 | 60.1MB | 없음(써도 안 줄어듦) |
| 47 | attempt_events | `(attempt_id, type, event_id)` | 0 | 0.03 → 0.02 | 5 → 3 | 82.1MB | 작음(1.3~2배) |
| 48 | attempt_report_history | `(attempt_id, history_id)` | 2 | 0.01 → 0.01 | 5 → 6 | 6.0MB | 없음(써도 안 줄어듦) |
| 49 | attempts | `(user_id, mode, started_at)` | 2 | 0.04 → 0.02 | 7 → 6 | 38.7MB | 없음(써도 안 줄어듦) |
| 50 | attempts | `(participant_id, attempt_id)` | 3 | 0.03 → 0.02 | 6 → 6 | 30.1MB | 없음(써도 안 줄어듦) |
| 51 | users | `(company_id, user_id)` | 52 | 0.08 → 0.09 | 54 → 54 | 9.0MB | 없음(새 인덱스 안 씀) |
| 52 | users | `(company_id, role, name)` | 52 | 0.12 → 0.18 | 54 → 54 | 24.8MB | 없음(새 인덱스 안 씀) |
| 53 | user_consents | `(user_id, agreed_at)` | 2 | 0.03 → 0.02 | 5 → 5 | 6.0MB | 없음(써도 안 줄어듦) |
| 54 | company_inquiry_members | `(inquiry_id, inquiry_member_id)` | 2 | 0.03 → 0.03 | 5 → 5 | 6.0MB | 없음(써도 안 줄어듦) |
| 55 | env_check_photos | `(deleted_at, participant_id, env_check_photo_id)` | 5 | 0.10 → 0.13 | 96 → 96 | 7.6MB | 없음(새 인덱스 안 씀) |
| 56 | env_check_photos | `(participant_id, env_check_photo_id)` | 1 | 0.02 → 0.02 | 4 → 4 | 5.9MB | 없음(써도 안 줄어듦) |
| 57 | exam_audit_logs | `(company_id, audit_id)` | 20 | 0.03 → 0.02 | 23 → 23 | 30.1MB | 없음(써도 안 줄어듦) |
| 58 | exam_sessions | `(company_id, starts_at)` | 8 | 0.04 → 0.04 | 10 → 10 | 1.5MB | 없음(써도 안 줄어듦) |
| 59 | proctor_event_frames | `(session_id, deleted_at, frame_id)` | 50 | 0.07 → 0.07 | 53 → 53 | 77.5MB | 없음(새 인덱스 안 씀) |
| 60 | proctor_event_frames | `(event_id, offset_ms, source)` | 2 | 0.03 → 0.02 | 5 → 5 | 77.3MB | 없음(써도 안 줄어듦) |
| 61 | proctor_stream_packs | `(session_id, deleted_at, pack_id)` | 4 | 0.05 → 0.05 | 6 → 6 | 7.8MB | 없음(새 인덱스 안 씀) |
| 62 | notifications | `(user_id, created_at, notification_id)` | 6 | 0.02 → 0.03 | 9 → 10 | 77.4MB | 없음(써도 안 줄어듦) |
| 63 | push_subscriptions | `(user_id, subscription_id)` | 1 | 0.02 → 0.01 | 4 → 4 | 6.0MB | 없음(써도 안 줄어듦) |
| 64 | rating_events | `(user_id, scored_at, event_id)` | 1 | 0.04 → 0.04 | 4 → 4 | 7.0MB | 없음(써도 안 줄어듦) |
| 65 | tier_cutoffs | `(season_id, computed_at)` | 1 | 0.02 → 0.02 | 3 → 3 | 0.0MB | 없음(써도 안 줄어듦) |
| 66 | short_answer_keys | `(question_id, answer_key_id)` | 15 | 0.06 → 0.06 | 18 → 18 | 6.0MB | 없음(써도 안 줄어듦) |
| 67 | task_files | `(task_id, visibility, path)` | 25 | 0.11 → 0.06 | 70 → 28 | 20.1MB | 있음(절대값 1ms 미만) |
| 68 | task_gen_jobs | `(env, created_at)` | 2125 | 48.99 → 37.68 | 11839 → 11839 | 6.0MB | 없음(새 인덱스 안 씀) |
| 69 | task_gen_jobs | `(batch_id, created_at)` | 13 | 0.05 → 0.05 | 15 → 15 | 6.0MB | 없음(새 인덱스 안 씀) |
| 72 | exam_sessions | `(canceled_at, starts_at)` | 1 | 13.03 → 13.84 | 4862 → 4862 | 1.5MB | 없음(새 인덱스 안 씀) |
| 73 | scorings | `(attempt_id, started_at)` | 20 | 0.13 → 0.08 | 93 → 62 | 30.1MB | 작음(1.3~2배) |
| 74 | attempts | `(deleted_at, mode, user_id)` | 6 | 0.08 → 0.11 | 44 → 30 | 26.5MB | 작음(1.3~2배) |
| 75 | users | `(company_id, deleted_at, member_status, role)` | 2 | 0.09 → 0.03 | 63 → 7 | 2.9MB | 있음(절대값 1ms 미만) |
| 77 | exam_participants | `(link_expired_at, session_id, last_seen_at)` | 270 | 150.25 → 199.79 | 38802 → 38802 | 38.7MB | 없음(새 인덱스 안 씀) |
| 78 | exam_participants | `(reminded_at, invite_status, session_id, participant_id)` | 1123 | 21.82 → 17.70 | 4293 → 3086 | 47.3MB | 작음(1.3~2배) |
| 80 | exam_sessions | `(canceled_at, ends_at)` | 19 | 21.59 → 22.80 | 10750 → 10569 | 1.5MB | 없음(써도 안 줄어듦) |
| 81 | proctor_events | `(review, participant_id, type)` | 2 | 0.56 → 0.71 | 267 → 265 | 91.5MB | 없음(써도 안 줄어듦) |
| 82 | exam_sessions | `(server_vision, canceled_at, ends_at)` | 98 | 21.45 → 11.63 | 2017 → 511 | 2.0MB | 있음 |
| 84 | scoring_batches | `(status, lease_until)` | 3996 | 4.96 → 4.98 | 81 → 81 | 1.6MB | 없음(써도 안 줄어듦) |
| 85 | scorings | `(status, attempt_id)` | 7 | 0.09 → 0.13 | 64 → 49 | 27.1MB | 작음(1.3~2배) |
| 86 | task_files | `(task_id, read_only)` | 4 | 0.14 → 0.04 | 76 → 6 | 1.5MB | 있음(절대값 1ms 미만) |
| 87 | task_gen_calls | `(job_id, status)` | 1 | 0.04 → 0.04 | 5 → 4 | 2.4MB | 없음(써도 안 줄어듦) |
| 88 | task_gen_jobs | `(status, id)` | 0 | 0.15 → 0.22 | 80 → 12 | 11.3MB | 있음(절대값 1ms 미만) |
| 90 | season_results | `(user_id)` | 1 | 12.56 → 0.03 | 1870 → 4 | 4.0MB | 있음 |
| 91 | company_inquiries | `(company_id)` | 32 | 21.39 → 0.06 | 6052 → 33 | 1.4MB | 있음 |
| 92 | task_issue_reports | `(user_id)` | 2 | 23.95 → 0.03 | 3710 → 5 | 4.0MB | 있음 |
| 93 | chat_attachments | `(task_file_id)` | 2 | 15.72 → 0.02 | 6452 → 5 | 3.8MB | 있음 |
| 95 | company_invites | `(company_id)` | 28 | 13.32 → 0.14 | 3244 → 30 | 1.1MB | 있음 |
| 96 | task_stars | `(attempt_id)` | 2 | 8.54 → 0.03 | 1505 → 5 | 3.1MB | 있음 |
| 100 | judge_verdicts | `(judge_call_id)` | 2 | 36.67 → 0.03 | 8334 → 5 | 18.8MB | 있음 |
| 101 | scoring_batches | `(scoring_id)` | 2 | 10.40 → 0.02 | 3282 → 5 | 4.2MB | 있음 |
| 102 | question_sources | `(task_file_id)` | 2 | 12.87 → 0.03 | 2666 → 5 | 3.8MB | 있음 |
| J1 | users | `(lower(email))` | 20 | 53.40 → 7.63 | 9024 → 78 | 9.0MB | 있음 |
| J2 | company_invites | `(lower(email))` | 1 | 15.83 → 0.02 | 3244 → 4 | 4.4MB | 있음 |
| J3a | attempts | `(status, attempt_id) where status <> 'DONE'` | 3332 | 71.93 → 0.63 | 35773 → 16 | 0.9MB | 있음 |
| J3b | attempts | `(status, attempt_id) where status <> 'DONE'` | 3332 | 73.87 → 3.33 | 35697 → 3351 | 0.9MB | 있음 |
| J4 | proctor_events | `(received_at)` | 191 | 155.89 → 8.33 | 60143 → 6835 | 42.9MB | 있음 |
| J5 | company_invites | `(company_id)` | 28 | 8.71 → 0.06 | 3244 → 30 | 1.1MB | 있음 |
| J6 | exam_participants | `(last_seen_at)` | 270 | 122.25 → 102.06 | 38802 → 38802 | 21.1MB | 없음(새 인덱스 안 씀) |
