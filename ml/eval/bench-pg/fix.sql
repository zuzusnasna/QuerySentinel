-- gen.py 뒤에 실행한다. CHECK가 없어 행마다 다른 문자열이 들어간 컬럼을 실제처럼 몇 가지 값으로 바꾼다.
\set ON_ERROR_STOP on
set max_parallel_maintenance_workers = 0;
update task_questions set stage = (array['SOLVE','FOLLOWUP'])[1 + question_id % 2], active = (question_id % 10 <> 0);
update task_files set visibility = (array['PUBLIC','HIDDEN','GRADER'])[1 + task_file_id % 3];
update task_gen_jobs set env = (array['prod','dev'])[1 + (hashtext(id) & 1)], batch_id = 'b' || ((hashtext(id) & 2147483647) % 20000),
  status = case when hashtext(id) & 63 = 0 then (array['QUEUED','RUNNING','CANCELED'])[1 + ((hashtext(id) >> 8) & 2147483647) % 3] else (array['DONE','FAILED'])[1 + ((hashtext(id) >> 9) & 1)] end;
create temp table j as select row_number() over () - 1 as n, id from (select id from task_gen_jobs limit 20000) s;
update task_gen_calls c set job_id = j.id, status = case when c.created_at > now() - interval '3 days' then 'PENDING' else 'DONE' end
  from j where j.n = hashtext(c.id::text)::bigint & 16383;
update scoring_batches set outbox = null where status <> 'WAITING';
update tier_cutoffs set season_id = 1 + cutoff_id % 8;
update rating_events set season_id = 1 + event_id % 8;
update prompt_versions set name = 'prompt-' || (version_id % 10);
-- 시험은 시작 2시간 뒤에 끝나고, 일부는 아직 안 끝났다
update exam_sessions set starts_at = starts_at + interval '14 days';
update exam_sessions set ends_at = starts_at + interval '2 hours', closed_at = case when starts_at < now() then starts_at + interval '110 minutes' end;
-- 진행 중인 응시는 운영에서 아주 적다. 처음 생성한 값은 DONE, ERROR, SCORING이 1/3씩이다
update attempts set status = case when attempt_id % 100 = 0 then (array['SOLVING','FOLLOWUP','SCORING'])[1 + (attempt_id / 100) % 3]
  when attempt_id % 50 = 1 then 'ERROR' else 'DONE' end;
-- UPDATE로 부푼 테이블을 원래 크기로 돌려 읽은 블록 수가 흐려지지 않게 한다
vacuum (full, analyze) task_questions, task_files, task_gen_jobs, task_gen_calls, scoring_batches, tier_cutoffs, rating_events, prompt_versions, exam_sessions, attempts;
-- 생성기는 NULL 허용 시각을 모두 같은 행에서 비운다. 상태와 어긋난 것을 맞춘다
update vision_server_requests set notified_at = null, handled_at = coalesce(handled_at, created_at) where request_id % 47 = 0;
update credit_purchases set refund_started_at = coalesce(refund_started_at, created_at) where status = 'REFUNDING';
update credit_purchases set confirmation_started_at = coalesce(confirmation_started_at, created_at) where status = 'CONFIRMING';
update exam_participants p set reminded_at = null from exam_sessions s where s.session_id = p.session_id and s.starts_at > now();
vacuum (full, analyze) vision_server_requests, credit_purchases, exam_participants;
vacuum (analyze, parallel 0);
