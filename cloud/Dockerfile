FROM node:22-slim AS ui
WORKDIR /build
COPY . .
RUN mkdir -p web/dist && cd web && if [ -f package.json ]; then \
    if [ -f package-lock.json ]; then npm ci; else npm install; fi && npm run build; fi

FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 KUNGUR_DATA_DIR=/data HOME=/data
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg ca-certificates tzdata \
    && rm -rf /var/lib/apt/lists/* && useradd --uid 10001 --no-create-home kungur \
    && install -d -o kungur -g kungur /data /data/exports
WORKDIR /app
COPY pyproject.toml .
COPY src src
ARG LOCAL_ASR=false
RUN if [ "$LOCAL_ASR" = true ]; then pip install --no-cache-dir '.[local]'; else pip install --no-cache-dir .; fi
COPY --from=ui /build/web/dist web/dist
USER kungur
EXPOSE 8080
CMD ["uvicorn","kungur_cloud.main:app","--host","0.0.0.0","--port","8080"]
