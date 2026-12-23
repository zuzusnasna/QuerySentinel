-- 팀이 PostgreSQL도 연결할 수 있게 한다. engine이 NULL이면 MySQL이다
ALTER TABLE team
    ADD COLUMN engine        VARCHAR(20) NULL,
    ADD COLUMN database_name VARCHAR(63) NULL,
    MODIFY COLUMN target_username  VARCHAR(63) NULL,
    MODIFY COLUMN sandbox_username VARCHAR(63) NULL;
