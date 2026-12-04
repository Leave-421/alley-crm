# 운영 이미지. 빌드: backend 디렉터리에서 `docker build -t alley-crm-backend .`
# 실행 값(DB 접속 · 쿠키 · 메모리)은 모두 환경 변수로 받는다. 목록은 docs/DEPLOY.md.

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
# 의존성 층을 먼저 받아 두면 소스만 바뀔 때 다시 받지 않는다
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew --no-daemon dependencies > /dev/null
COPY src src
RUN ./gradlew --no-daemon bootJar -x test && cp "$(ls build/libs/*.jar | grep -v -- '-plain')" app.jar

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /src/app.jar app.jar
USER app
ENV SPRING_PROFILES_ACTIVE=prod \
    TZ=UTC \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -Xss512k -XX:TieredStopAtLevel=1"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
