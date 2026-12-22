# 화면과 API를 한 이미지로 만든다. 저장소 루트에서 빌드한다: docker build -f docker/Dockerfile -t querysentinel .
FROM node:22-alpine AS frontend
WORKDIR /src
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM eclipse-temurin:21-jdk AS backend
WORKDIR /src
COPY backend/gradlew backend/build.gradle backend/settings.gradle ./
COPY backend/gradle ./gradle
RUN sh ./gradlew dependencies --configuration runtimeClasspath --no-daemon -q > /dev/null
COPY backend/src ./src
COPY --from=frontend /src/dist ./src/main/resources/static
RUN sh ./gradlew bootJar --no-daemon -q && mv build/libs/*.jar /app.jar

FROM eclipse-temurin:21-jre
RUN useradd --system --no-create-home querysentinel
COPY --from=backend /app.jar /app.jar
USER querysentinel
ENV SERVER_ADDRESS=0.0.0.0
EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
