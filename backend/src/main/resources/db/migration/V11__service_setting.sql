-- 화면에서 바꾸는 서버 설정. 행이 없으면 환경변수의 값을 쓴다
CREATE TABLE service_setting (
    name  VARCHAR(40)  NOT NULL PRIMARY KEY,
    value VARCHAR(200) NOT NULL
);
