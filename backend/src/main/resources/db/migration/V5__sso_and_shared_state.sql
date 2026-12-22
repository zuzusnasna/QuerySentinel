-- SSO 계정은 비밀번호가 없고, 바뀔 수 있는 이메일 대신 발급자와 그 안의 고유 번호로 찾는다
ALTER TABLE account
    MODIFY password_hash VARCHAR(100) NULL,
    ADD COLUMN sso_issuer  VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN sso_subject VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD UNIQUE KEY uk_account_sso (sso_issuer, sso_subject);

-- 아래는 여러 서버가 함께 보는 상태

-- Spring Session 4.0의 schema-mysql.sql
CREATE TABLE SPRING_SESSION (
    PRIMARY_ID            CHAR(36) NOT NULL,
    SESSION_ID            CHAR(36) NOT NULL,
    CREATION_TIME         BIGINT   NOT NULL,
    LAST_ACCESS_TIME      BIGINT   NOT NULL,
    MAX_INACTIVE_INTERVAL INT      NOT NULL,
    EXPIRY_TIME           BIGINT   NOT NULL,
    PRINCIPAL_NAME        VARCHAR(100),
    CONSTRAINT SPRING_SESSION_PK PRIMARY KEY (PRIMARY_ID)
) ENGINE = InnoDB ROW_FORMAT = DYNAMIC;
CREATE UNIQUE INDEX SPRING_SESSION_IX1 ON SPRING_SESSION (SESSION_ID);
CREATE INDEX SPRING_SESSION_IX2 ON SPRING_SESSION (EXPIRY_TIME);
CREATE INDEX SPRING_SESSION_IX3 ON SPRING_SESSION (PRINCIPAL_NAME);
CREATE TABLE SPRING_SESSION_ATTRIBUTES (
    SESSION_PRIMARY_ID CHAR(36)     NOT NULL,
    ATTRIBUTE_NAME     VARCHAR(200) NOT NULL,
    ATTRIBUTE_BYTES    BLOB         NOT NULL,
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_PK PRIMARY KEY (SESSION_PRIMARY_ID, ATTRIBUTE_NAME),
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_FK FOREIGN KEY (SESSION_PRIMARY_ID) REFERENCES SPRING_SESSION (PRIMARY_ID) ON DELETE CASCADE
) ENGINE = InnoDB ROW_FORMAT = DYNAMIC;

-- 살아 있는 서버. 신호가 끊긴 서버가 하던 작업은 실패로 바꾼다
CREATE TABLE app_instance (
    id      CHAR(36)    NOT NULL PRIMARY KEY,
    seen_at DATETIME(3) NOT NULL
);
ALTER TABLE verification ADD COLUMN instance_id CHAR(36) NULL, ADD KEY idx_verification_status (status);
ALTER TABLE experiment ADD COLUMN instance_id CHAR(36) NULL, ADD KEY idx_experiment_status (status);

-- 1분 단위 비밀번호 실패 수. 아이디 칸에 비밀번호를 넣는 일이 있어 이름 대신 해시를 남긴다
CREATE TABLE login_failure (
    bucket   BINARY(32) NOT NULL,
    minute   BIGINT     NOT NULL,
    failures INT        NOT NULL,
    PRIMARY KEY (bucket, minute),
    KEY idx_login_failure_minute (minute)
);

-- 정기 점검이 다음 차례로 넘기는 값
CREATE TABLE schedule_state (
    name       VARCHAR(50) NOT NULL PRIMARY KEY,
    value      LONGTEXT    NOT NULL,
    updated_at DATETIME(3) NOT NULL
);
INSERT INTO schedule_state VALUES ('check', '', '2000-01-01'), ('slow', '', '2000-01-01'), ('outage', '', '2000-01-01');
