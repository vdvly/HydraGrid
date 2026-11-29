# One image for both the master and the workers (the compose file picks the main class).
# Stage 1: compile with the plain JDK using the same build.sh as locally.
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY build.sh ./
COPY src ./src
# Strip Windows line endings in case the repo was checked out on Windows.
RUN sed -i 's/\r$//' build.sh && bash build.sh

# Stage 2: small runtime image with just the JRE and the compiled classes.
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/out ./out
COPY presets.properties ./
ENTRYPOINT ["java", "-cp", "/app/out"]
