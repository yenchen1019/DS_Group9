FROM node:22-slim AS web
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM eclipse-temurin:21-jdk
WORKDIR /app
ENV LANG=C.UTF-8
COPY src/ src/
COPY seeds.txt ./
RUN javac -encoding UTF-8 -d out src/*.java
COPY --from=web /web/dist web/dist
CMD ["java", "-cp", "out", "WebServer"]
