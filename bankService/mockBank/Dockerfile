# ---- Build stage ----
# Контекст сборки — корень multi-module (./bankService), Dockerfile лежит в mockBank/.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

COPY gradlew ./
COPY gradle ./gradle
COPY build.gradle.kts settings.gradle.kts ./
RUN chmod +x gradlew

COPY shared ./shared
COPY mockBank ./mockBank
COPY src ./src
RUN ./gradlew :mockBank:bootJar -x test --no-daemon --stacktrace

# ---- Runtime stage ----
FROM eclipse-temurin:21-jre
WORKDIR /app

RUN groupadd --system app && useradd --system --gid app app

COPY --from=build /app/mockBank/build/libs/mockBank-*-SNAPSHOT.jar app.jar
USER app

EXPOSE 8100
ENTRYPOINT ["java", "-jar", "app.jar"]