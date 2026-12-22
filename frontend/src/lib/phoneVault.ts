import { invoke } from '@tauri-apps/api/core';

const SECRET_FIELDS = ['key','cloudKey','nvidia','openrouter','google','claude','openai'] as const;
type Name = 'link' | 'pcKeys' | 'memory';
const values: Record<Name, string> = {link:'', pcKeys:'', memory:''};
let ready = false;
let writes = Promise.resolve();
export const vaultReady = () => ready;
export const vaultValue = (name: Name) => values[name];
function parse(raw: string): Record<string, unknown> {
  try { return JSON.parse(raw || '{}'); } catch { return {}; }
}
function splitLink(raw: Record<string, unknown>) {
  const clean = {...raw}, secret: Record<string, unknown> = {};
  for (const k of SECRET_FIELDS) { if (k in clean) { secret[k] = clean[k]; delete clean[k]; } }
  return {clean, secret};
}
export function secureLink(raw: Record<string, unknown>) {
  return ready ? {...raw, ...parse(values.link)} : raw;
}
export function saveSecureLink(raw: Record<string, unknown>) {
  if (!ready) return raw;
  const {clean, secret} = splitLink(raw);
  saveVault('link', JSON.stringify(secret));
  return clean;
}
export function saveVault(name: Name, value: string) {
  values[name] = value;
  writes = writes.catch(() => undefined).then(() => invoke<void>('plugin:ultronvoice|vaultwrite', {name,value}));
  // Leave storage in memory if a write fails; never reintroduce plaintext.
  void writes.catch(() => { window.dispatchEvent(new Event('ultron-vault-error')); });
}
export async function initPhoneVault() {
  const oldLink = localStorage.getItem('ultron.phone') || '{}';
  const oldKeys = localStorage.getItem('ultron.phone.pckeys') || '';
  const oldMemory = localStorage.getItem('ultron.phone.memory') || '';
  const read = async (name: Name) => (await invoke<{value:string}>('plugin:ultronvoice|vaultread',{name})).value;
  const [link,pcKeys,memory] = await Promise.all([read('link'),read('pcKeys'),read('memory')]);
  const {clean,secret} = splitLink(parse(oldLink));
  const migrated: Record<Name,string> = {
    link: JSON.stringify({...parse(link),...secret}), pcKeys: oldKeys || pcKeys || '{}', memory: oldMemory || memory || '[]',
  };
  for (const name of Object.keys(migrated) as Name[]) {
    await invoke('plugin:ultronvoice|vaultwrite',{name,value:migrated[name]});
    values[name] = migrated[name];
  }
  ready = true;
  localStorage.setItem('ultron.phone',JSON.stringify(clean));
  localStorage.removeItem('ultron.phone.pckeys');
  localStorage.removeItem('ultron.phone.memory');
}
