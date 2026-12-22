"""Headless Android gateway. Deliberately separate from the desktop control API."""
import os
import secrets
import sqlite3
import time
import json
import re
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo
from typing import Literal

import httpx
from fastapi import FastAPI, Request, HTTPException, Query
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import PlainTextResponse, StreamingResponse, JSONResponse
from pydantic import BaseModel, Field

KEY = os.environ.get("ULTRON_PHONE_KEY", "")
if len(KEY) < 32:
    raise RuntimeError("Set ULTRON_PHONE_KEY to a strong random secret")
HOME = Path(os.environ.get("OPENJARVIS_HOME", "/data/ultron"))
HOME.mkdir(parents=True, exist_ok=True)
DB = HOME / "railway.sqlite3"
TZ = ZoneInfo(os.environ.get("TZ", "Europe/Brussels"))
PROVIDERS = {
    "openrouter": ("https://openrouter.ai/api/v1/chat/completions", "OPENROUTER_API_KEY", "openrouter/free"),
    "google": ("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "GEMINI_API_KEY", "gemini-2.5-flash-lite"),
    "nvidia": ("https://integrate.api.nvidia.com/v1/chat/completions", "NVIDIA_API_KEY", "meta/llama-3.1-8b-instruct"),
    "openai": ("https://api.openai.com/v1/chat/completions", "OPENAI_API_KEY", "gpt-4.1-mini"),
}
URL, KEY_NAME, DEFAULT_MODEL = PROVIDERS[os.getenv("ULTRON_PROVIDER", "openrouter")]
MODEL = os.getenv("ULTRON_BRAIN_MODEL", DEFAULT_MODEL)
LIMIT = max(0, min(1000, int(os.getenv("ULTRON_MAX_DAILY_REQUESTS", "30"))))
API_KEY = os.getenv(KEY_NAME, "")
MAX_BODY = 2_500_000

@contextmanager
def db():
    conn = sqlite3.connect(DB, timeout=10)
    conn.row_factory = sqlite3.Row
    try:
        with conn:
            yield conn
    finally:
        conn.close()

with db() as c:
    c.executescript("""
        CREATE TABLE IF NOT EXISTS history(id TEXT PRIMARY KEY, ts REAL, role TEXT, text TEXT, source TEXT);
        CREATE TABLE IF NOT EXISTS notes(id INTEGER PRIMARY KEY, text TEXT);
        CREATE TABLE IF NOT EXISTS usage(day TEXT PRIMARY KEY, count INTEGER);
    """)

app = FastAPI(title="OpenUltron Cloud", docs_url=None, redoc_url=None, openapi_url=None)

@app.middleware("http")
async def protect(request: Request, call_next):
    if request.url.path != "/health":
        token = request.headers.get("x-ultron-phone", "")
        if not secrets.compare_digest(token.encode(), KEY.encode()):
            return JSONResponse({"detail": "Téléphone non associé"}, status_code=403)
        if request.method == "POST":
            body = bytearray()
            async for chunk in request.stream():
                body.extend(chunk)
                if len(body) > MAX_BODY:
                    return JSONResponse({"detail": "Requête trop grande"}, status_code=413)
            request._body = bytes(body)
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store"
    return response

app.add_middleware(CORSMiddleware, allow_origins=["http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"], allow_methods=["GET", "POST"], allow_headers=["X-Ultron-Phone", "Content-Type", "Authorization"])

class Line(BaseModel):
    id: str = Field(max_length=128)
    ts: float
    role: Literal["user", "ultron"]
    text: str = Field(max_length=32000)
    source: str = Field(default="phone", alias="from", max_length=32)

class History(BaseModel):
    entries: list[Line] = Field(max_length=400)

class Message(BaseModel):
    role: Literal["system", "user", "assistant"]
    content: str = Field(max_length=32000)

class Chat(BaseModel):
    messages: list[Message] = Field(min_length=1, max_length=80)
    stream: bool = False
    spoken: bool = False
    image: str | None = Field(default=None, max_length=2_000_000)

@app.get("/health")
def health():
    with db() as c:
        c.execute("SELECT 1")
    return {"status": "ok"}

@app.get("/v1/ultron/phone")
def phone():
    return {"paired": True, "server": "OpenUltron Cloud", "ai_configured": bool(API_KEY)}

@app.get("/v1/ultron/phone/keys")
def keys():
    return {}

@app.get("/v1/ultron/history")
def history(limit: int = Query(30, ge=1, le=400)):
    with db() as c:
        rows = c.execute("SELECT id,ts,role,text,source AS 'from' FROM history ORDER BY ts DESC LIMIT ?", (limit,)).fetchall()
    return {"entries": [dict(row) for row in reversed(rows)]}

@app.post("/v1/ultron/history")
def save_history(body: History):
    with db() as c:
        before = c.total_changes
        c.executemany("INSERT OR IGNORE INTO history VALUES(?,?,?,?,?)", [(x.id,x.ts,x.role,x.text,x.source) for x in body.entries])
        added = c.total_changes - before
        c.execute("DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY ts DESC LIMIT 2000)")
    return {"added": added}

@app.get("/v1/ultron/events")
def events():
    return {"events": [], "look": "idle"}

@app.get("/v1/ultron/presence")
def presence():
    return {"look": "idle", "state": "idle"}

@app.get("/v1/ultron/actions")
def actions():
    return {"actions": []}

@app.get("/v1/ultron/stats")
def stats():
    return {"server": "Railway", "ai_configured": bool(API_KEY)}

def reserve():
    day = datetime.now(TZ).date().isoformat()
    with db() as c:
        c.execute("BEGIN IMMEDIATE")
        row = c.execute("SELECT count FROM usage WHERE day=?", (day,)).fetchone()
        if (row[0] if row else 0) >= LIMIT:
            raise HTTPException(429, "Limite quotidienne IA atteinte")
        c.execute("INSERT INTO usage VALUES(?,1) ON CONFLICT(day) DO UPDATE SET count=count+1", (day,))

def local_reply(body: Chat):
    last = next((m.content.strip() for m in reversed(body.messages) if m.role == "user"), "")
    if re.fullmatch(r"(quelle heure est-il|quelle heure est il|il est quelle heure|heure)[ ?.]*", last, re.I):
        return "Il est " + datetime.now(TZ).strftime("%H:%M") + " à Bruxelles."
    match = re.match(r"^(?:mémorise|memorise|retiens|souviens-toi de)\s*[: ]\s*(.+)$", last, re.I | re.S)
    if match:
        note = match.group(1).strip()
        if len(note) > 4000:
            return "Cette note est trop longue."
        with db() as c:
            c.execute("INSERT INTO notes(text) VALUES(?)", (note,))
            c.execute("DELETE FROM notes WHERE id NOT IN (SELECT id FROM notes ORDER BY id DESC LIMIT 500)")
        return "C'est mémorisé sur ton serveur."
    if re.fullmatch(r"(mes notes|ma mémoire|liste mes notes|qu'as-tu mémorisé)[ ?.]*", last, re.I):
        with db() as c:
            rows = c.execute("SELECT id,text FROM notes ORDER BY id DESC LIMIT 20").fetchall()
        return "\n".join(f"{r['id']}. {r['text']}" for r in rows) or "Tu n'as pas encore de note."
    return None

def payload(body: Chat, stream: bool):
    messages = [{"role": "system", "content": "Tu es Ultron, l'assistant personnel. Réponds en français sauf demande contraire, de façon naturelle et concise. Tu n'as pas accès aux applications, aux e-mails, ni au PC. Ne prétends jamais avoir effectué une action externe."}]
    messages.extend(m.model_dump() for m in body.messages[-24:] if m.role != "system")
    if body.image:
        if not re.fullmatch(r"data:image/(?:jpeg|png|webp);base64,[A-Za-z0-9+/=]+", body.image):
            raise HTTPException(422, "Image non valide")
        if messages[-1]["role"] != "user":
            raise HTTPException(422, "Image sans question")
        messages[-1]["content"] = [{"type":"text","text":messages[-1]["content"]},{"type":"image_url","image_url":{"url":body.image}}]
    return {"model": MODEL, "messages": messages, "stream": stream, "max_tokens": 1000}

def speak(body: Chat):
    local = local_reply(body)
    if local is not None:
        return local
    if not API_KEY:
        raise HTTPException(503, "Configure " + KEY_NAME + " dans Railway pour activer le modèle IA.")
    reserve()
    try:
        with httpx.Client(timeout=30, follow_redirects=False) as client:
            response = client.post(URL, headers={"Authorization": "Bearer " + API_KEY}, json=payload(body, False))
            response.raise_for_status()
            answer = response.json()["choices"][0]["message"]["content"]
            if not isinstance(answer, str) or not answer.strip():
                raise ValueError("empty")
            return answer
    except (httpx.HTTPError, KeyError, ValueError, IndexError, TypeError):
        raise HTTPException(502, "Le fournisseur IA ne répond pas. Vérifie sa clé, son quota et son modèle.") from None

def chunks(body: Chat):
    local = local_reply(body)
    if local is not None:
        return iter([local])
    if not API_KEY:
        raise HTTPException(503, "Configure " + KEY_NAME + " dans Railway pour activer le modèle IA.")
    reserve()
    data = payload(body, True)
    def generate():
        try:
            with httpx.Client(timeout=30, follow_redirects=False) as client:
                with client.stream("POST", URL, headers={"Authorization":"Bearer "+API_KEY}, json=data) as response:
                    response.raise_for_status()
                    emitted = False
                    for line in response.iter_lines():
                        if not line.startswith("data:"):
                            continue
                        value = line[5:].strip()
                        if value == "[DONE]":
                            break
                        part = json.loads(value)
                        if part.get("error"):
                            raise ValueError("provider")
                        delta = (part.get("choices") or [{}])[0].get("delta", {}).get("content")
                        if isinstance(delta, str) and delta:
                            emitted = True
                            yield delta
                    if not emitted:
                        yield "Le modèle n'a retourné aucune réponse."
        except (httpx.HTTPError, ValueError, KeyError, TypeError):
            yield " Le fournisseur IA est indisponible. Vérifie la configuration Railway."
    return generate()

@app.post("/v1/ultron/reply/stream")
def reply(body: Chat):
    return StreamingResponse(chunks(body), media_type="text/plain")

@app.post("/v1/chat/completions")
def completions(body: Chat):
    ident = "chatcmpl-" + secrets.token_hex(12)
    if body.stream:
        parts = chunks(body)
        def sse():
            for value in parts:
                yield "data: " + json.dumps({"id":ident,"object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":value},"finish_reason":None}]}, ensure_ascii=False) + "\n\n"
            yield "data: [DONE]\n\n"
        return StreamingResponse(sse(), media_type="text/event-stream")
    return {"id":ident,"object":"chat.completion","created":int(time.time()),"model":MODEL,"choices":[{"index":0,"message":{"role":"assistant","content":speak(body)},"finish_reason":"stop"}]}
