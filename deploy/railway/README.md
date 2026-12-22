# OpenUltron Cloud
Dockerfile: deploy/railway/Dockerfile. Health: /health (300s timeout), PORT=8000.
Mount /data (history and notes). Set ULTRON_PHONE_KEY (>=32 random characters), OPENJARVIS_HOME=/data/ultron, TZ=Europe/Brussels.
The image includes Ollama and Qwen3 1.7B, downloaded at build time. No external API key or provider inference. CPU-only, 4 GB RAM and 2 vCPUs recommended. The local inference API listens on loopback only. Public gateway requires the phone pairing key. A French generation smoke test must pass before HTTP service starts.
Set ULTRON_MAX_DAILY_REQUESTS=100 if desired; restrict to one concurrent inference. Model unloads after two idle minutes.
Android Settings > Phone: HTTPS address and key; disable standalone. Offline Android and speech remain available locally.
The model is text-only; vision, Gmail, Calendar, and MCP are separate integrations, not yet available through this gateway. Railway charges for compute/storage/traffic according to plan. No paid AI API.
