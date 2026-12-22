# OpenUltron Cloud
Dockerfile deploy/railway/Dockerfile; volume /data; health /health; PORT=8000.
Model Qwen3 1.7B on Ollama, CPU, no paid AI API. Set ULTRON_PHONE_KEY, OPENJARVIS_HOME, ULTRON_LOCAL_MODEL, ULTRON_PUBLIC_URL (HTTPS).
## Google
Create a Google Cloud OAuth **Web application** client, enable Gmail and Google Calendar APIs, set the exact authorized redirect URI to ULTRON_PUBLIC_URL + /oauth/google/callback. Configure consent and add the user's account as a test user if applicable. Set ULTRON_GOOGLE_CLIENT_ID and ULTRON_GOOGLE_CLIENT_SECRET in Railway variables, never Git. Gmail readonly and Calendar events readonly are authorized separately on first request. Tokens are encrypted on the persistent volume; refresh happens automatically while Google permits it. Google test-mode authorizations may expire and require user consent again.
Example requests: "Lis mes mails non lus", "Mon agenda demain". A disconnected service returns its short-lived OAuth link. No automatic mail sending or calendar modification.
## MCP
Set ULTRON_MCP_URL (trusted HTTPS streamable HTTP MCP endpoint), ULTRON_MCP_TOKEN if required, ULTRON_MCP_READ_ONLY (comma-delimited exact verified read-only tool names). Never allowlist write or sensitive export tools. "MCP" lists available tools; "MCP tool_name {JSON}" invokes an allowlisted tool. Remote MCP OAuth is not implemented; use the service's own token if offered. No external URL can be supplied from chat.
The phone pairing key is mandatory on all private endpoints. OAuth callback accepts only a valid single-use state with PKCE; /health returns no personal data. Do not share the pairing key. Rotate with caution: OAuth tokens derive encryption from this key and must be reauthorized after rotation.
