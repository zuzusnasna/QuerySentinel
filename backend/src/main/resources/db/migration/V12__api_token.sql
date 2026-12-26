-- CI처럼 로그인할 수 없는 곳이 점검을 돌릴 때 쓰는 토큰. 토큰 자체는 저장하지 않고 SHA-256만 남긴다
CREATE TABLE api_token (
    id         BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    team_id    BIGINT      NOT NULL,
    name       VARCHAR(30) NOT NULL,
    token_hash CHAR(64)    NOT NULL,
    created_by VARCHAR(50) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    -- 폐기해도 지우지 않는다. 작업 기록의 번호가 무엇이었는지 알 수 있어야 한다
    revoked_at DATETIME(3) NULL,
    UNIQUE KEY uk_api_token_hash (token_hash),
    KEY idx_api_token_team (team_id, id),
    CONSTRAINT fk_api_token_team FOREIGN KEY (team_id) REFERENCES team (id)
);
