# ---- Build stage ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

# Copy wrapper + build files first for better layer caching
COPY gradlew ./
COPY gradle ./gradle
COPY build.gradle.kts settings.gradle.kts ./
RUN chmod +x gradlew

# Copy all modules (multi-module: root + shared + mockBank) and build the fat jar
COPY shared ./shared
COPY mockBank ./mockBank
COPY src ./src
RUN ./gradlew bootJar -x test --no-daemon --stacktrace

# ---- Runtime stage ----
FROM eclipse-temurin:21-jre
WORKDIR /app

# Run as a non-root user
RUN groupadd --system app && useradd --system --gid app app

COPY --from=build /app/build/libs/bankService-*-SNAPSHOT.jar app.jar
USER app

EXPOSE 8090
ENTRYPOINT ["java", "-jar", "app.jar"]