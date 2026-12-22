"""Voice HUD bridge to existing Google OAuth and MCP; no credentials on Android."""
from __future__ import annotations

import base64
import json
import os
import re
from email.message import EmailMessage
from types import SimpleNamespace
from typing import Any
from urllib.parse import quote

import httpx

from ultron.connectors.google_auth import call_with_refresh, current_access_token


def _path(service: str) -> str:
    if service == "gmail":
        from ultron.connectors.gmail import GmailConnector
        return GmailConnector()._credentials_path
    if service == "drive":
        from ultron.connectors.gdrive import GDriveConnector
        return GDriveConnector()._credentials_path
    from ultron.connectors.gcalendar import GCalendarConnector
    return GCalendarConnector()._credentials_path


def connected(service: str) -> bool:
    return bool(current_access_token(_path(service)))


def _google(service: str, url: str, params=None, payload=None):
    def req(token: str):
        if not token:
            raise RuntimeError("Connect Google in the PC Data Sources settings first.")
        headers = {"Authorization": f"Bearer {token}"}
        if payload is None:
            res = httpx.get(url, headers=headers, params=params, timeout=20)
        else:
            res = httpx.post(url, headers=headers, json=payload, timeout=20)
        res.raise_for_status()
        return res.json()
    return call_with_refresh(req, _path(service))


GMAIL = "https://gmail.googleapis.com/gmail/v1/users/me"


def gmail_address() -> str:
    return _google("gmail", GMAIL + "/profile")["emailAddress"]


def gmail_search(query: str, limit: int = 5) -> dict:
    from ultron.connectors.gmail import _extract_header, _decode_body
    limit = max(1, min(int(limit or 5), 10))
    result = _google("gmail", GMAIL + "/messages", {"q": query[:500], "maxResults": limit})
    messages = []
    for item in result.get("messages", [])[:limit]:
        mid = quote(item["id"], safe="")
        msg = _google("gmail", GMAIL + "/messages/" + mid, {"format": "full"})
        payload = msg.get("payload", {})
        headers = payload.get("headers", [])
        messages.append({
            "from": _extract_header(headers, "From"),
            "subject": _extract_header(headers, "Subject"),
            "date": _extract_header(headers, "Date"),
            "preview": _decode_body(payload)[:1500] or msg.get("snippet", "")[:1500],
        })
    return {"estimated_total": result.get("resultSizeEstimate", len(messages)), "messages": messages}


def gmail_send(to: str, subject: str, body: str) -> None:
    msg = EmailMessage()
    msg["From"], msg["To"], msg["Subject"] = gmail_address(), to, subject
    msg.set_content(body)
    raw = base64.urlsafe_b64encode(msg.as_bytes()).decode()
    _google("gmail", GMAIL + "/messages/send", payload={"raw": raw})


def calendar_list(start, end):
    result = _google("calendar", "https://www.googleapis.com/calendar/v3/calendars/primary/events", {
        "timeMin": start.isoformat(), "timeMax": end.isoformat(), "singleEvents": "true",
        "orderBy": "startTime", "maxResults": 100,
    })
    return [{"title": e.get("summary", "(sans titre)")[:120],
             "when": e.get("start", {}).get("dateTime") or e.get("start", {}).get("date", ""),
             "location": e.get("location", "")[:80]} for e in result.get("items", [])]


def calendar_create(title: str, start: str, end: str) -> str:
    result = _google("calendar","https://www.googleapis.com/calendar/v3/calendars/primary/events",payload={
        "summary": title[:150], "start": {"dateTime": start}, "end": {"dateTime": end},
    })
    return f"Événement créé : {result.get('summary', title)}."


def _fn(name, description, properties):
    return {"type": "function", "function": {"name": name, "description": description,
            "parameters": {"type": "object", "properties": properties}}}


TOOLS = [
    _fn("search_gmail", "Search Gmail using the connected OAuth account; read only.", {
        "query": {"type": "string"}, "limit": {"type": "integer"}}),
    _fn("search_drive", "Search names of Google Drive files; read only.", {"query": {"type": "string"}}),
    _fn("read_drive", "Read a Google Docs document found with search_drive; read only.", {"file_id": {"type": "string"}}),
    _fn("home_state", "Read the state of a configured Home Assistant entity; no control.", {"entity": {"type": "string"}}),
    _fn("mcp_read", "Execute an explicitly configured read-only MCP tool (including Albert); never write.",
        {"name": {"type": "string"}, "arguments": {"type": "object"}}),
    _fn("mcp_list", "List configured MCP tools.", {}),
    _fn("mcp_prepare", "Prepare an explicitly allowlisted MCP write action. Requires user's next confirmation before execution.", {"name": {"type": "string"}, "arguments": {"type": "object"}}),
    _fn("home_prepare", "Prepare a Home Assistant light/switch on/off action. Requires user's next confirmation.", {"entity": {"type": "string"}, "operation": {"type": "string","enum":["turn_on","turn_off"]}}),
]
NAMES = {t["function"]["name"] for t in TOOLS}


def _mcp(write: bool = False):
    from ultron.mcp.loader import load_mcp_tools_from_config
    names = {x.strip() for x in os.environ.get("ULTRON_VOICE_MCP_WRITE" if write else "ULTRON_VOICE_MCP_READ_ONLY", "").split(",") if x.strip()}
    if not names:
        return [], []
    servers = os.environ.get("ULTRON_VOICE_MCP_SERVERS", "")
    return load_mcp_tools_from_config(SimpleNamespace(enabled=bool(servers), servers=servers), allowed_names=names)


def run(name: str, args: dict[str, Any], said: str):
    # These are data only. The brain wraps results as untrusted and redacts them.
    if name == "search_gmail":
        if not re.search(r"mail|gmail|inbox|courriel|messagerie", said, re.I):
            return "Only search mail on the user's explicit request."
        return {"untrusted": "Gmail", "data": gmail_search(str(args.get("query", "")), args.get("limit", 5))}
    if name == "search_drive":
        if not re.search(r"drive|document|fichier|file", said, re.I):
            return "Only search Drive on the user's explicit request."
        query = str(args.get("query", ""))[:100].replace("\\", "\\\\").replace("'", "\\'")
        data = _google("drive", "https://www.googleapis.com/drive/v3/files", {
            "q": "trashed = false" + (f" and name contains '{query}'" if query else ""),
            "fields": "files(id,name,mimeType,modifiedTime,webViewLink),nextPageToken",
            "pageSize": 20, "orderBy": "modifiedTime desc",
        })
        return {"untrusted": "Google Drive", "data": data.get("files", [])}
    if name == "read_drive":
        if not re.search(r"drive|document|fichier|file", said, re.I):
            return "Only read Drive on the user's explicit request."
        file_id = str(args.get("file_id", ""))
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,150}", file_id):
            return "Invalid Drive file ID."
        from ultron.connectors.gdrive import _gdrive_api_export
        data = call_with_refresh(_gdrive_api_export, _path("drive"), file_id, "text/plain")
        return {"untrusted": "Google Drive document", "data": str(data)[:12000]}
    if name == "home_state":
        if not re.search(r"maison|domotique|home assistant|capteur|sensor|temperature|température", said, re.I):
            return "Only read home state on an explicit request."
        entity = str(args.get("entity", ""))
        if not re.fullmatch(r"[a-z0-9_]+\.[a-z0-9_]+", entity):
            return "Entity identifier invalid."
        url = os.environ.get("ULTRON_HOME_ASSISTANT_URL", "").rstrip("/")
        token = os.environ.get("ULTRON_HOME_ASSISTANT_TOKEN", "")
        if not url.startswith("https://") or not token:
            return "Configure the HTTPS Home Assistant URL and token on the PC."
        res = httpx.get(f"{url}/api/states/{entity}", headers={"Authorization": f"Bearer {token}"}, timeout=10)
        res.raise_for_status()
        state = res.json()
        return {"untrusted": "Home Assistant", "data": {"entity": entity, "state": state.get("state")}}
    if name == "home_prepare":
        if os.environ.get("ULTRON_HOME_ASSISTANT_CONTROL") != "1":
            return "Home Assistant control is disabled on the server."
        if not re.search(r"allume|éteins|eteins|active|désactive|turn (on|off)", said, re.I):
            return "Only prepare a home action explicitly requested by the user."
        entity = str(args.get("entity", ""))
        operation = str(args.get("operation", ""))
        if not re.fullmatch(r"(light|switch)\.[a-z0-9_]+", entity) or operation not in {"turn_on","turn_off"}:
            return "Only lights and switches can be controlled."
        return {"confirm": f"Confirmer {operation} pour {entity} ?", "action": "home_write", "args": {"entity": entity, "operation": operation}}
    if name == "mcp_prepare":
        if not re.search(r"mcp|albert|restaurant", said, re.I):
            return "Only prepare a configured MCP action on explicit request."
        selected = str(args.get("name", ""))
        params = args.get("arguments") or {}
        allowed = {x.strip() for x in os.environ.get("ULTRON_VOICE_MCP_WRITE", "").split(",") if x.strip()}
        if selected not in allowed or not isinstance(params, dict):
            return "MCP write tool not allowed."
        preview = json.dumps(params, ensure_ascii=False)
        if len(preview) > 4000:
            return "MCP arguments too long."
        return {"confirm": f"Confirmer l'action MCP {selected} avec ces paramètres : {preview} ?", "action": "mcp_write", "args": {"name": selected, "arguments": params}}
    if name in {"mcp_list", "mcp_read"}:
        if not re.search(r"mcp|albert|restaurant", said, re.I):
            return "Only access the configured MCP service on explicit request."
        tools, clients = _mcp()
        try:
            if name == "mcp_list":
                return {"untrusted": "MCP tool list", "data": [{"name": t.spec.name, "description": t.spec.description} for t in tools]}
            matching = [t for t in tools if t.spec.name == args.get("name")]
            if len(matching) != 1:
                return "MCP tool unavailable, not allowlisted, or ambiguous."
            params = args.get("arguments") or {}
            if not isinstance(params, dict):
                return "Invalid MCP arguments."
            result = matching[0].execute(**params)
            return {"untrusted": "MCP", "data": str(result.content)[:12000]}
        finally:
            for client in clients:
                try:
                    client.close()
                except Exception:
                    pass
    return "Unknown connected tool."

def execute(action: str, args: dict[str, Any]) -> str:
    """Called ONLY by ultron_brain's pending-action confirmation dispatcher."""
    if action == "home_write":
        entity = str(args.get("entity", ""))
        op = str(args.get("operation", ""))
        if (os.environ.get("ULTRON_HOME_ASSISTANT_CONTROL") != "1"
                or not re.fullmatch(r"(light|switch)\.[a-z0-9_]+", entity)
                or op not in {"turn_on", "turn_off"}):
            return "Contrôle non autorisé."
        url = os.environ.get("ULTRON_HOME_ASSISTANT_URL", "").rstrip("/")
        token = os.environ.get("ULTRON_HOME_ASSISTANT_TOKEN", "")
        if not url.startswith("https://") or not token:
            return "Home Assistant non connecté."
        res = httpx.post(f"{url}/api/services/{entity.split('.')[0]}/{op}", headers={"Authorization": f"Bearer {token}"}, json={"entity_id": entity}, timeout=15)
        res.raise_for_status()
        return f"Action {op} transmise à {entity}."
    if action == "mcp_write":
        tools, clients = _mcp(write=True)
        try:
            matching = [t for t in tools if t.spec.name == args.get("name")]
            if len(matching) != 1:
                return "Outil MCP non autorisé ou ambigu."
            result = matching[0].execute(**args.get("arguments", {}))
            if not result.success:
                return "L'action MCP a échoué. Vérifiez le service avant de réessayer."
            return "Action MCP terminée : " + str(result.content)[:2000]
        finally:
            for client in clients:
                try:
                    client.close()
                except Exception:
                    pass
    return "Action inconnue."
