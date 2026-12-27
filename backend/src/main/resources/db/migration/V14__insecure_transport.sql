-- SQL Server의 인증서 확인, Oracle의 암호화를 사용자가 끈 연결. 기본은 끄지 않는다
ALTER TABLE team
    ADD COLUMN insecure_transport BOOLEAN NOT NULL DEFAULT FALSE;
