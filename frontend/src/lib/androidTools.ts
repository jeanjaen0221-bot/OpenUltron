import { vaultReady, vaultValue, saveVault } from './phoneVault';
import { invoke } from '@tauri-apps/api/core';

export type WakeState = { active: boolean; status: string; text: string; interrupted: boolean };
export const wakeStart = (lang: string, word: string, hub = '', key = '', barge = true) => invoke('plugin:ultronvoice|wakestart', { lang, word, hub, key, barge });
export const wakeStop = () => invoke('plugin:ultronvoice|wakestop');
export const wakePoll = (consume = true) => invoke<WakeState>('plugin:ultronvoice|wakepoll', { consume });
export const wakeResume = () => invoke('plugin:ultronvoice|wakeresume');
export const wakePause = () => invoke('plugin:ultronvoice|wakepause');

export type DeviceCommand = { action: string; value: string };
export function deviceCommand(raw: string): DeviceCommand | null {
  const text = raw.trim().replace(/[.!?]+$/, '').trim();
  const s = text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
  const cmd = (action: string, value = '') => ({action, value});
  if (/^(?:ouvre|affiche) (?:les )?(?:parametres|reglages)(?: du telephone)?$/.test(s)) return cmd('deviceSettings');
  if (/^(?:ouvre|affiche) (?:les )?(?:parametres|reglages) (?:du )?wi[ -]?fi$/.test(s)) return cmd('wifiSettings');
  if (/^(?:ouvre|affiche) (?:les )?(?:parametres|reglages) bluetooth$/.test(s)) return cmd('bluetoothSettings');
  if (/^(?:ouvre|affiche) (?:les )?(?:parametres|reglages) (?:de (?:la )?)?batterie$/.test(s)) return cmd('batterySettings');
  if (/^(?:ouvre|affiche) (?:les )?(?:parametres|reglages) (?:d.affichage|de l.ecran)$/.test(s)) return cmd('displaySettings');
  const timer = s.match(/^(?:minuteur|(?:mets|lance|programme) un minuteur) (?:de |pour )?(\d{1,5})\s*(secondes?|minutes?|heures?)$/);
  if (timer) {
    const seconds = Number(timer[1]) * (timer[2].startsWith('heure') ? 3600 : timer[2].startsWith('minute') ? 60 : 1);
    return seconds >= 1 && seconds <= 86400 ? cmd('timer', String(seconds)) : null;
  }
  if (/^(?:quelle heure est.il|quelle heure est.il maintenant|donne moi l.heure|l.heure)$/.test(s)) return cmd('time');
  if (/^(?:niveau de batterie|batterie|combien de batterie)$/.test(s)) return cmd('battery');
  if (/^ouvre (?:mon |l.|le )?(?:agenda|calendrier)$/.test(s)) return cmd('calendarView');
  if (/^(?:lis|affiche|montre) (?:mes |les )?notifications$/.test(s)) return cmd('notifications');
  if (/^autorise (?:les )?notifications$/.test(s)) return cmd('notificationSettings');
  if (/^(?:reprends|lance|joue) (?:la )?musique$/.test(s)) return cmd('play');
  if (/^(?:pause|arrete|coupe) (?:la )?musique$/.test(s)) return cmd('pause');
  if (/^(?:piste|chanson|morceau) suivant(?:e)?$/.test(s)) return cmd('next');
  if (/^(?:piste|chanson|morceau) precedent(?:e)?$/.test(s)) return cmd('previous');
  let m = s.match(/^(?:regle|mets|met) (?:le )?volume (?:a )?(\d{1,3})\s*(?:%|pour cent)?$/);
  if (m && Number(m[1]) <= 100) return cmd('volume', m[1]);
  if (/^(?:augmente|monte) (?:le )?volume$/.test(s)) return cmd('volumeUp');
  if (/^(?:baisse|diminue) (?:le )?volume$/.test(s)) return cmd('volumeDown');
  m = s.match(/^(?:appelle|compose) (\+?[\d ().-]{3,30})$/);
  if (m) return cmd('dial', m[1]);
  m = s.match(/^(?:sms|prepare un sms|ecris un sms) (?:a )?(\+?[\d ().-]{3,30})$/);
  if (m) return cmd('sms', m[1]);
  if (/^(?:appelle|compose) [\p{L} '-]{2,60}$/u.test(s)) return cmd('dialContact', text.replace(/^(?:appelle|compose)\s+/i,''));
  if (/^(?:sms|prepare un sms|ecris un sms) (?:a )?[\p{L} '-]{2,60}$/u.test(s)) return cmd('smsContact', text.replace(/^(?:sms|prépare un sms|écris un sms)\s+(?:à\s+)?/i,''));
  const reminder = s.match(/^rappelle.moi (.+) a (\d{1,2})\s*(?:h|:)\s*(\d{2})?$/);
  if (reminder && +reminder[2] < 24 && +(reminder[3] || 0) < 60) return cmd('alarm', reminder[2] + ':' + (reminder[3] || '00') + '|' + text.slice(12).replace(/\s+à\s+\d{1,2}\s*(?:h|:)\s*\d{0,2}$/i, ''));
  m = s.match(/^(?:alarme|reveil|mets une alarme|programme une alarme) (?:a )?(\d{1,2})\s*(?:h|:)\s*(\d{2})?$/);
  if (m && +m[1] < 24 && +(m[2] || 0) < 60) return cmd('alarm', m[1] + ':' + (m[2] || '00'));
  if (/^(?:ouvre|lance) (?:gmail|mes mails|mon mail)$/.test(s)) return cmd('app', 'Gmail');
  if (/^(?:redige|prepare|ecris) un (?:mail|email|courriel)$/.test(s)) return cmd('gmail');
  if (/^(?:cree|ajoute|prepare) un (?:rendez-vous|evenement)$/.test(s)) return cmd('calendar');
  if (/^ouvre (?:mes |les )?contacts$/.test(s)) return cmd('contacts');
  if (/^ouvre (?:mes |les )?fichiers$/.test(s)) return cmd('files');
  if (/^(?:ouvre|lance) (?:l.application |l.appli )?/.test(s)) {
    const name = text.replace(/^(?:ouvre|lance)\s+(?:l['’]application\s+|l['’]appli\s+)?/i, '');
    // Explicit app name only; do not intercept open-ended requests addressed to the PC.
    if (/^[\p{L}\p{N} ._-]{1,45}$/u.test(name) && name.split(' ').length <= 3) return cmd('app', name);
  }
  return null;
}
export async function runDevice(command: DeviceCommand): Promise<string> {
  const result = await invoke<{ text: string }>('plugin:ultronvoice|device', command);
  return result.text;
}

// Explicit, local-only notes. Do not copy secrets into model context.
export function localMemory(raw: string): string | null {
  const match = raw.trim().match(/^(?:souviens[- ]toi que|retiens que|memorise que|mémorise que) (.+)$/i);
  const recall = /^(?:que sais-tu de moi|lis mes souvenirs|rappelle mes souvenirs)[?.!]*$/i.test(raw.trim());
  const clear = /^(?:efface|oublie) (?:tous )?mes souvenirs[.!]*$/i.test(raw.trim());
  if (!match && !recall && !clear) return null;
  const key = 'ultron.phone.memory';
  let notes: string[] = [];
  try { notes = JSON.parse((vaultReady() ? vaultValue('memory') : localStorage.getItem(key)) || '[]'); } catch { /* empty */ }
  if (clear) { if (vaultReady()) saveVault('memory','[]'); localStorage.removeItem(key); return 'Mémoire locale effacée.'; }
  if (recall) return notes.length ? notes.join(' ; ') : 'Aucun souvenir local.';
  const note = match![1].trim().slice(0, 300);
  if (/mot de passe|password|token|clé api|code pin|code secret/i.test(note)) return 'Je ne conserve pas les secrets dans la mémoire de conversation.';
  const value = JSON.stringify([...new Set([...notes, note])].slice(-100));
  if (vaultReady()) saveVault('memory',value); else localStorage.setItem(key,value);
  return 'Souvenir enregistré sur ce téléphone.';
}
