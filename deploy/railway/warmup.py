"""Boot-time real inference smoke test, without sending personal data."""
import json
import os
import time
import urllib.request
from urllib.error import URLError

base = "http://127.0.0.1:11434"
for _ in range(60):
    try:
        with urllib.request.urlopen(base + "/api/tags", timeout=2) as response:
            json.load(response)
        break
    except (URLError, TimeoutError, ValueError):
        time.sleep(1)
else:
    raise RuntimeError("Local model server did not start")

model = os.getenv("ULTRON_LOCAL_MODEL", "qwen3:1.7b")
payload = {"model": model, "messages": [{"role":"user","content":"Réponds uniquement par le mot BONJOUR."}], "stream":False,"think":False,"options":{"num_ctx":4096,"num_predict":32,"num_thread":2},"keep_alive":os.getenv("ULTRON_KEEP_ALIVE", "15m")}
request = urllib.request.Request(base + "/api/chat", data=json.dumps(payload).encode(), headers={"Content-Type":"application/json"})
with urllib.request.urlopen(request, timeout=180) as response:
    answer = json.load(response)["message"]["content"]
if "bonjour" not in answer.casefold():
    raise RuntimeError("French inference smoke test failed")
print("Local model ready: French inference test passed", flush=True)
