FROM node:22-bookworm-slim AS ui
WORKDIR /ui
COPY frontend/package*.json ./
RUN npm ci --no-fund --no-audit
COPY frontend/ .
RUN npm run build

FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
COPY --from=ui /ui/dist frontend/dist
RUN mvn -B package

FROM python:3.11-slim-bookworm
ENV PYTHONUNBUFFERED=1 FFMPEG_PATH=/usr/bin/ffmpeg
RUN apt-get update \
    && apt-get install -y --no-install-recommends openjdk-17-jre-headless ffmpeg libass9 fonts-liberation2 \
    && pip install --no-cache-dir torch --index-url https://download.pytorch.org/whl/cpu \
    && pip install --no-cache-dir 'edge-tts>=7.3.1' openai-whisper \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /app/target/scraper-0.0.1-SNAPSHOT.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
