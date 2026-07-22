# Build stage - compiles the jar so you don't need Maven/Java installed locally to build the image
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
# Downloads dependencies as their own Docker layer, so code-only changes don't re-download everything
RUN mvn dependency:go-offline -B
COPY src ./src
RUN mvn clean package -B

# Runtime stage - small JRE-only image, no Maven/JDK/build tools shipped
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# Run as an unprivileged user. Nothing here needs root, and if the container is ever
# compromised this limits what the attacker inherits.
RUN addgroup -S listener && adduser -S listener -G listener
COPY --from=build /build/target/discord-listener.jar ./discord-listener.jar
COPY config ./config
USER listener

# MaxRAMPercentage is the important one: without it the JVM sizes its heap against a fraction
# of what it *thinks* is available and ignores the Fargate task's 512 MB limit, so the task can
# get OOM-killed by ECS rather than throwing a clean OutOfMemoryError. Raise this if you raise
# the task's Memory in ecs-template.yaml.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70.0", "-jar", "discord-listener.jar"]
