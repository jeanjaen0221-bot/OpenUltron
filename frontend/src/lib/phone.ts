/**
 * The Android app's link to the desktop Ultron.
 *
 * Synced: the PC answered at the saved Tailscale address with the pairing key,
 * so the phone uses the PC's brain, tools, voice and shared history.
 * Standalone: no PC in reach, so the phone talks to a cloud model with the
 * user's own key, speaks with Android's voice, and queues chat lines to upload
 * to the PC's history on the next sync.
 *
 * On the PC (browser HUD or desktop app) none of this applies: hub() is '' and
 * every call stays same-origin, exactly as before.
 */
import { invoke } from '@tauri-apps/api/core';
import { secureLink, saveSecureLink } from './phoneVault';
import { authHeaders, isTauri } from './api';
import { copyPcKeys, type Paid, type Provider } from './brain';

export type PhoneLink = {
  address: string; // https://my-pc.tail1234.ts.net (from Settings on the PC)
  key: string; // pairing key shown on the PC
  cloudBase: string; // OpenAI-compatible endpoint for standalone mode
  cloudKey: string;
  cloudModel: string;
  standalone: boolean; // chosen in Settings: never use the PC
  nvidia: string; // free keys, added in the setup screen (lib/brain.ts)
  openrouter: string;
  google: string;
  claude: string;
  openai: string;
  paid: Paid | ''; // the one paid AI you switched on, if any
  off: Provider[]; // free ones you switched off
  gemmaFirst: boolean;
};

export const RAILWAY_URL = 'https://ultron-api-production-ec00e336.up.railway.app';
const LINK = 'ultron.phone';
const QUEUE = 'ultron.phone.queue';
const JOURNAL = 'ultron.phone.journal';
const DEFAULTS: PhoneLink = {
  address: '',
  key: '',
  cloudBase: 'https://openrouter.ai/api/v1',
  cloudKey: '',
  cloudModel: 'google/gemini-2.5-flash',
  standalone: false,
  nvidia: '',
  openrouter: '',
  google: '',
  claude: '',
  openai: '',
  paid: '',
  off: [],
  gemmaFirst: false,
};

export const onPhone = (): boolean => isTauri() && /Android/i.test(navigator.userAgent);

export function loadLink(): PhoneLink {
  try {
    return { ...DEFAULTS, ...secureLink(JSON.parse(localStorage.getItem(LINK) || '{}')) };
  } catch {
    return DEFAULTS;
  }
}

export function saveLink(l: PhoneLink): void {
  localStorage.setItem(LINK, JSON.stringify(saveSecureLink({ ...l, address: l.address.trim().replace(/\/+$/, '') })));
}

let synced = false;
let probe: { address: string; key: string; promise: Promise<boolean> } | null = null;
export const isSynced = (): boolean => !onPhone() || synced;

/** Prefix for Ultron API calls: '' on the PC, the PC's address on a synced phone. */
export const hub = (): string => (onPhone() && synced ? loadLink().address : '');

/** Is the PC reachable right now? Updates hub(). On sync, uploads queued chat. */
export async function checkLink(): Promise<boolean> {
  if (!onPhone()) return true;
  const { address, key, standalone } = loadLink();
  if (!address || !key || standalone) { synced = false; return false; }
  if (probe?.address === address && probe.key === key) return probe.promise;
  const promise = (async () => {
    let ok = false;
    try {
      const r = await fetch(`${address}/v1/ultron/phone`, {
        headers: { 'X-Ultron-Phone': key },
        signal: AbortSignal.timeout(6000),
      });
      ok = r.ok;
    } catch { /* disconnected */ }
    const current = loadLink();
    if (current.address !== address || current.key !== key || current.standalone) return false;
    const was = synced;
    synced = ok;
    if (ok) {
      void flushQueue();
      if (!was) void copyPcKeys(address, key);
    }
    return ok;
  })();
  probe = { address, key, promise };
  try { return await promise; }
  finally { if (probe?.promise === promise) probe = null; }
}

// ------------------------------------------------------------- shared history
export type HistoryEntry = { id: string; ts: number; role: 'user' | 'ultron'; text: string; from?: string };

function readQueue(): HistoryEntry[] {
  try {
    return JSON.parse(localStorage.getItem(QUEUE) || '[]');
  } catch {
    return [];
  }
}

function journal(): HistoryEntry[] {
  try { return JSON.parse(localStorage.getItem(JOURNAL) || '[]'); } catch { return []; }
}
function mergeHistory(...groups: HistoryEntry[][]): HistoryEntry[] {
  const unique = new Map(groups.flat().map(e => [e.id, e]));
  return [...unique.values()].sort((a,b) => a.ts-b.ts).slice(-400);
}

async function postHistory(entries: HistoryEntry[], headers: Record<string, string>): Promise<boolean> {
  try {
    const r = await fetch(`${hub()}/v1/ultron/history`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...headers },
      body: JSON.stringify({ entries }),
      signal: AbortSignal.timeout(8000),
    });
    return r.ok;
  } catch {
    return false;
  }
}

let flushing = false;
async function flushQueue(): Promise<void> {
  if (flushing || !isSynced()) return;
  flushing = true;
  try {
    const q = readQueue();
    if (q.length && await postHistory(q, authHeaders())) {
      const sent = new Set(q.map(e => e.id));
      localStorage.setItem(QUEUE, JSON.stringify(readQueue().filter(e => !sent.has(e.id))));
    }
  } finally { flushing = false; }
}

/** Store one exchange in the shared history (or queue it until the PC is back). */
export async function logTurn(user: string, reply: string): Promise<void> {
  const ts = Date.now() / 1000;
  const from = onPhone() ? 'phone' : 'pc';
  const id = () => `${from}-${crypto.randomUUID()}`;
  const entries: HistoryEntry[] = [
    { id: id(), ts, role: 'user', text: user, from },
    { id: id(), ts: ts + 0.001, role: 'ultron', text: reply, from },
  ];
  if (onPhone()) {
    localStorage.setItem(JOURNAL, JSON.stringify(mergeHistory(journal(), entries)));
    localStorage.setItem(QUEUE, JSON.stringify([...readQueue(), ...entries].slice(-400)));
    if (isSynced()) void flushQueue();
  } else if (isSynced()) await postHistory(entries, authHeaders());
}

export async function fetchHistory(limit = 30): Promise<HistoryEntry[]> {
  const fallback = () => mergeHistory(journal(), readQueue()).slice(-limit);
  if (!isSynced()) return fallback();
  try {
    const r = await fetch(`${hub()}/v1/ultron/history?limit=${limit}`, { headers: authHeaders(), signal: AbortSignal.timeout(8000) });
    if (!r.ok) return onPhone() ? fallback() : [];
    const received = (await r.json()).entries as HistoryEntry[];
    if (!onPhone()) return received;
    const merged = mergeHistory(journal(), readQueue(), received);
    localStorage.setItem(JOURNAL, JSON.stringify(merged));
    return merged.slice(-limit);
  } catch {
    return onPhone() ? fallback() : [];
  }
}

// ------------------------------------------------- Android speech in and out
// Android's WebView has no Web Speech API, so the app's VoicePlugin (Kotlin)
// uses the phone's own recognizer and text-to-speech.

/** Listen for one sentence. Resolves '' on silence or no match. */
export async function listenOnce(lang: string): Promise<string> {
  const r = await invoke<{ text?: string }>('plugin:ultronvoice|listen', { lang });
  return r?.text ?? '';
}

export async function speakNative(text: string, lang: string, rate = 1): Promise<void> {
  await invoke('plugin:ultronvoice|speak', { text, lang, rate });
}

export function stopNative(): void {
  void invoke('plugin:ultronvoice|stop').catch(() => undefined);
}

/** The text of a QR code in the camera's picture, or ''. Only the middle square is read. */
export async function readQr(v: HTMLVideoElement): Promise<string> {
  const side = Math.min(v.videoWidth, v.videoHeight);
  if (!side) return '';
  const n = Math.min(side, 720);
  const c = document.createElement('canvas');
  c.width = c.height = n;
  const g = c.getContext('2d', { willReadFrequently: true })!;
  g.drawImage(v, (v.videoWidth - side) / 2, (v.videoHeight - side) / 2, side, side, 0, 0, n, n);
  const px = g.getImageData(0, 0, n, n).data;
  let gray = '';
  for (let i = 0; i < px.length; i += 4) gray += String.fromCharCode((px[i] * 77 + px[i + 1] * 150 + px[i + 2] * 29) >> 8);
  const r = await invoke<{ text?: string }>('plugin:ultronvoice|qr', { gray: btoa(gray), width: n });
  return r?.text ?? '';
}

// ------------------------------------------------------------------- cameras
export type Cam = 'back' | 'front' | 'both';

/** "open the front camera", "use both cameras", "flip the camera", "exit vision": which one, or null. */
export function cameraCommand(said: string, now: Cam): Cam | 'on' | 'off' | null {
  const s = said
    .normalize('NFD').replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z ]/g, ' ')
    .replace(/\b(ultron|please|the|my|to|mode|now)\b/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  const fr = s.replace(/\b(la|le|les|ma|mon|s il te plait)\b/g, ' ').replace(/\s+/g, ' ').trim();
  if (/^(ferme|arrete|coupe|desactive) (vision|camera)$/.test(fr)) return 'off';
  if (/^(change|inverse|bascule) camera$/.test(fr)) return now === 'back' ? 'front' : 'back';
  if (/^(ouvre|active|allume) (vision|camera)$/.test(fr)) return 'on';
  if (/^(?:(?:ouvre|active|utilise|affiche) )?camera (avant|arriere|double)$/.test(fr)) return fr.endsWith('avant') ? 'front' : fr.endsWith('double') ? 'both' : 'back';
  if (/^(exit|close|stop|end|turn off) (vision|cameras?)$/.test(s)) return 'off';
  if (/^(flip|switch|change) cameras?$/.test(s)) return now === 'back' ? 'front' : 'back';
  const m = s.match(/^(?:(?:open|start|turn on|switch|use|show) )?(back|rear|front|selfie|both|dual) cameras?$/);
  if (m) return /front|selfie/.test(m[1]) ? 'front' : /both|dual/.test(m[1]) ? 'both' : 'back';
  return /^((open|start|turn on) (vision|camera)|vision)$/.test(s) ? 'on' : null;
}

type Msg = { role: string; content: string };
/** Standalone phone: put the camera picture into the last question (OpenAI image format). */
export function withImage(messages: Msg[], image: string | null): object[] {
  if (!image || !messages.length) return messages;
  const last = messages[messages.length - 1];
  const text =
    `${last.content}\n\n(This picture is what my phone camera sees right now. Answer from it. Name things exactly, ` +
    'read any text, and say so if you cannot tell. If two pictures are side by side, they are my back and front cameras.)';
  return [...messages.slice(0, -1), { role: last.role, content: [{ type: 'text', text }, { type: 'image_url', image_url: { url: image } }] }];
}

/** A camera that has just opened sends black pictures first. */
export function isBlack(px: Uint8ClampedArray): boolean {
  for (let i = 0; i < px.length; i += 4) if (px[i] + px[i + 1] + px[i + 2] > 36) return false;
  return true;
}
