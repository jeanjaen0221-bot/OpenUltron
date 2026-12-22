FROM ollama/ollama:0.11.10 AS engine
FROM python:3.12-slim-bookworm
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 OLLAMA_HOST=127.0.0.1:11434 OLLAMA_MODELS=/opt/ollama-models OLLAMA_NUM_PARALLEL=1 OLLAMA_MAX_LOADED_MODELS=1 OLLAMA_KEEP_ALIVE=2m OLLAMA_NO_CLOUD=1
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends gosu tzdata tini ca-certificates && rm -rf /var/lib/apt/lists/* && useradd --system --uid 10001 --create-home ultron
COPY --from=engine /bin/ollama /usr/local/bin/ollama
COPY --from=engine /lib/ollama /lib/ollama
# Bake the public model in the image. No runtime network or external API needed.
RUN mkdir -p "$OLLAMA_MODELS" && (ollama serve >/tmp/ollama-build.log 2>&1 & pid=$!; trap 'kill "$pid" 2>/dev/null || true' EXIT; for i in $(seq 1 60); do if ollama list >/dev/null 2>&1; then break; fi; sleep 1; done; ollama pull qwen3:1.7b) && chown -R ultron "$OLLAMA_MODELS"
COPY deploy/railway/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY src/ultron/server/railway_app.py /app/railway_app.py
COPY src/ultron/server/railway_connectors.py /app/railway_connectors.py
COPY deploy/railway/start.sh /app/start.sh
COPY deploy/railway/warmup.py /app/warmup.py
ENTRYPOINT ["tini", "--"]
CMD ["sh", "/app/start.sh"]
