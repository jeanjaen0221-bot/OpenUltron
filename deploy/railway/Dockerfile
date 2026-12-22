FROM python:3.12-slim-bookworm
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends gosu tzdata && rm -rf /var/lib/apt/lists/* && useradd --system --uid 10001 --create-home ultron
COPY deploy/railway/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY src/ultron/server/railway_app.py /app/railway_app.py
COPY deploy/railway/start.sh /app/start.sh
CMD ["sh", "/app/start.sh"]
