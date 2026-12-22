-- 팀마다 감시할 DB와 데이터를 나눈다. 비밀번호와 웹훅 주소는 QS_SECRET_KEY로 암호화한 값이다
CREATE TABLE team (
    id                 BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name               VARCHAR(50)   NOT NULL,
    host               VARCHAR(255)  NULL,
    port               INT           NULL,
    schema_name        VARCHAR(64)   NULL,
    target_username    VARCHAR(32)   NULL,
    target_password    VARCHAR(1000) NULL,
    sandbox_username   VARCHAR(32)   NULL,
    sandbox_password   VARCHAR(1000) NULL,
    -- 연결을 바꿀 때마다 올린다. 다른 서버도 이 값을 보고 다시 연결한다
    connection_version INT           NOT NULL,
    alert_webhook      VARCHAR(3000) NULL,
    created_at         DATETIME(3)   NOT NULL,
    UNIQUE KEY uk_team_name (name)
);
-- 1번은 서버 환경변수의 DB를 쓰는 기본 팀. 지금까지의 데이터는 모두 여기에 속한다
INSERT INTO team (id, name, connection_version, created_at) VALUES (1, '기본 팀', 0, NOW(3));

ALTER TABLE account
    ADD COLUMN team_id BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT fk_account_team FOREIGN KEY (team_id) REFERENCES team (id);
ALTER TABLE monitored_query
    ADD COLUMN team_id BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT fk_query_team FOREIGN KEY (team_id) REFERENCES team (id);
ALTER TABLE experiment
    ADD COLUMN team_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_experiment_team (team_id, kind, id),
    ADD CONSTRAINT fk_experiment_team FOREIGN KEY (team_id) REFERENCES team (id);
-- NULL은 어느 팀인지 알 수 없는 로그인 실패. 운영 권한에만 보인다
ALTER TABLE audit_log ADD COLUMN team_id BIGINT NULL DEFAULT 1, ADD KEY idx_audit_log_team (team_id, id);
UPDATE audit_log SET team_id = NULL WHERE username IN ('(없는 계정)', '(SSO)');

-- 팀을 빠뜨린 저장이 기본 팀으로 섞이지 않게 기본값을 없앤다
ALTER TABLE account ALTER COLUMN team_id DROP DEFAULT;
ALTER TABLE monitored_query ALTER COLUMN team_id DROP DEFAULT;
ALTER TABLE experiment ALTER COLUMN team_id DROP DEFAULT;
ALTER TABLE audit_log ALTER COLUMN team_id SET DEFAULT NULL;

-- 지금까지의 관리자는 도구 전체를 관리했으므로 운영 권한이 된다
UPDATE account SET role = 'OPERATOR', session_version = session_version + 1 WHERE role = 'ADMIN';

UPDATE schedule_state SET name = CONCAT(name, ':1') WHERE name IN ('slow', 'outage');
