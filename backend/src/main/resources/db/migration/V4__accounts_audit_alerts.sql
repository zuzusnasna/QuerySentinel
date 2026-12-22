CREATE TABLE account (
    id                   BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    username             VARCHAR(50)  NOT NULL,
    password_hash        VARCHAR(100) NOT NULL,
    role                 VARCHAR(10)  NOT NULL,
    active               BIT(1)       NOT NULL,
    must_change_password BIT(1)       NOT NULL,
    -- 비밀번호, 역할, 사용 여부가 바뀔 때마다 올린다. 이미 로그인한 세션이 이 값과 다르면 끊는다
    session_version      INT          NOT NULL,
    created_at           DATETIME(3)  NOT NULL,
    last_login_at        DATETIME(3)  NULL,
    UNIQUE KEY uk_account_username (username)
);

-- 누가 언제 무엇을 바꾸려 했는지. 거부된 요청도 남긴다
CREATE TABLE audit_log (
    id       BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    at       DATETIME(3)   NOT NULL,
    username VARCHAR(50)   NOT NULL,
    action   VARCHAR(100)  NOT NULL,
    detail   VARCHAR(1000) NULL,
    status   INT           NOT NULL,
    ip       VARCHAR(45)   NOT NULL,
    KEY idx_audit_log_at (at),
    KEY idx_audit_log_username (username, id)
);

-- 마지막으로 알린 상태. 전송에 실패하면 바꾸지 않으므로 다음 정기 점검에서 다시 알린다
CREATE TABLE alert_state (
    query_id BIGINT      NOT NULL PRIMARY KEY,
    status   VARCHAR(10) NOT NULL
);
