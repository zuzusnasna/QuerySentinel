-- 연결된 DB나 올린 프로젝트를 분석한 결과. 올린 파일은 남기지 않고, 팀마다 최근 20건만 둔다
CREATE TABLE diagnosis (
    id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    team_id    BIGINT       NOT NULL,
    name       VARCHAR(200) NOT NULL,
    kind       VARCHAR(10)  NOT NULL,
    created_at DATETIME(3)  NOT NULL,
    created_by VARCHAR(100) NOT NULL,
    queries    INT          NOT NULL,
    high       INT          NOT NULL,
    medium     INT          NOT NULL,
    low        INT          NOT NULL,
    report     LONGTEXT     NOT NULL,
    INDEX idx_diagnosis_team (team_id, id),
    CONSTRAINT fk_diagnosis_team FOREIGN KEY (team_id) REFERENCES team (id)
);
