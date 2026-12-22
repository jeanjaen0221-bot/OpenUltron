# OpenUltron Cloud (Android)
Set Dockerfile path to deploy/railway/Dockerfile, health check /health, volume /data, PORT=8000.
Set ULTRON_PHONE_KEY (random secret >=32 characters), OPENJARVIS_HOME=/data/ultron,
TZ=Europe/Brussels, ULTRON_PROVIDER=openrouter, ULTRON_BRAIN_MODEL=openrouter/free,
ULTRON_MAX_DAILY_REQUESTS=30 and OPENROUTER_API_KEY in Railway Variables, never in Git.
Alternative providers: google (GEMINI_API_KEY), nvidia (NVIDIA_API_KEY), openai (OPENAI_API_KEY).
Set the model for the chosen provider. Only the operator can select the upstream.
In Android Settings > Phone, enter the HTTPS URL and pairing secret; disable standalone mode.
The same APK can still use on-device speech, Android tools, and offline mode.
The gateway persists synced history and explicit notes, streams chat in French, limits provider calls per day.
No PC controls, arbitrary commands, provider key export, biometric speaker verification,
Gmail/Calendar OAuth or reminder delivery in this first cloud gateway. These need separate integrations.
Provider and Railway charges depend on your plans; no GPU or local model is deployed.
