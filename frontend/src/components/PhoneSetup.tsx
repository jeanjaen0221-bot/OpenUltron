import { useEffect, useState } from 'react';
import { ArrowLeft, Check, KeyRound, Monitor, Smartphone, X } from 'lucide-react';
import { cloudNames, FREE, gemmaDelete, gemmaGet, gemmaState, keyOwner, openKeyPage, pasteKey, pcKeys, tryKey, type GemmaState, type Paid, type Provider } from '../lib/brain';
import type { PhoneLink } from '../lib/phone';

export type SetupStep = 'start' | 'key' | 'gemma';
const NAMES: Record<Provider, string> = { openrouter: 'OpenRouter', nvidia: 'NVIDIA', google: 'Google', claude: 'Claude', openai: 'OpenAI' };
const BRAINS: (Provider | 'other')[] = ['openrouter', 'nvidia', 'google', 'claude', 'openai', 'other'];
const SIGN_IN: Record<Provider, string> = {
  openrouter: 'Gratuit, sans carte bancaire.',
  nvidia: 'Gratuit ; ton numéro de téléphone peut être demandé.',
  google: 'Gratuit, sans carte bancaire, adapté aux photos. Google peut utiliser tes envois pour améliorer ses produits. Si tu actives la facturation, des frais peuvent s’appliquer.',
  claude: 'Anthropic facture selon ton utilisation.',
  openai: 'OpenAI facture selon ton utilisation.',
};
const MAKE: Record<Provider, string> = { openrouter: 'Create Key', nvidia: 'Generate API Key', google: 'Create API key', claude: 'Create Key', openai: 'Create new secret key' };

/** First run on the phone, and "Configurer Ultron's brain" in Settings: three ways, none needs the others. */
export function PhoneSetup(p: { link: PhoneLink; step: SetupStep; onStep: (s: SetupStep) => void; onSave: (l: PhoneLink) => void; onScan: () => void; onClose: () => void }) {
  const { link, step, onStep: setStep } = p;
  const [gemma, setGemma] = useState<GemmaState | null>(null);
  useEffect(() => {
    const look = () => void gemmaState().then(setGemma);
    look();
    const id = setInterval(look, 1000);
    return () => clearInterval(id);
  }, []);
  const clouds = cloudNames(link);
  const ready = clouds.length > 0 || gemma?.state === 'ready';
  return (
    <div className="pu" role="dialog" aria-modal="true" aria-label="Configurer Ultron">
      <header>
        {step === 'start' ? <span /> : <button className="ph-ico" onClick={() => setStep('start')} aria-label="Retour"><ArrowLeft size={24} /></button>}
        <button className="ph-ico" onClick={p.onClose} aria-label="Fermer la configuration"><X size={24} /></button>
      </header>
      {step === 'start' && (
        <>
          <h2>Comment dois-je réfléchir ?</h2>
          <p>Choisis une option. Tu peux ajouter les autres ensuite.</p>
          <button className="pu-way" onClick={p.onScan}>
            <Monitor size={26} aria-hidden />
            <span><b>Relier mon serveur ou PC</b><small>Utilise les paramètres de connexion pour Railway, ou scanne le QR code de ton PC.</small></span>
          </button>
          <button className="pu-way" onClick={() => setStep('key')}>
            {clouds.length ? <Check size={26} aria-hidden /> : <KeyRound size={26} aria-hidden />}
            <span><b>Clé IA</b><small>{clouds.length ? `Prêt : ${clouds.join(', ')}` : 'Clés gratuites OpenRouter, NVIDIA ou Google, ou tes propres clés Claude ou OpenAI.'}</small></span>
          </button>
          <button className="pu-way" onClick={() => setStep('gemma')}>
            {gemma?.state === 'ready' ? <Check size={26} aria-hidden /> : <Smartphone size={26} aria-hidden />}
            <span><b>Sur ce téléphone</b><small>{gemma?.state === 'ready' ? 'Prêt : Google Gemma' : 'Google Gemma. Sans clé, privé et hors ligne. 2,5 Go.'}</small></span>
          </button>
          <button className={ready ? 'jv-reset jv-go' : 'jv-reset'} onClick={p.onClose}>{ready ? 'Terminé' : 'Plus tard'}</button>
        </>
      )}
      {step === 'key' && <KeyStep link={link} onSave={p.onSave} />}
      {step === 'gemma' && <GemmaStep link={link} gemma={gemma} onSave={p.onSave} onDone={() => setStep('start')} />}
      <style>{CSS}</style>
    </div>
  );
}

/** Every AI service in its own section: its key, and a switch once it has one. A paid one asks before it goes on. */
function KeyStep({ link, onSave }: { link: PhoneLink; onSave: (l: PhoneLink) => void }) {
  const [open, setOpen] = useState<Provider | null>(null);
  const [asking, setAsking] = useState<Paid | null>(null);
  const [key, setKey] = useState('');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const pc = pcKeys();
  const show = (p: Provider | null) => (setOpen(p), setKey(''), setNote(''));

  const add = async (raw: string) => {
    const k = raw.trim();
    const owner = keyOwner(k);
    setKey(k);
    if (!owner) return setNote('Cette clé IA n’est pas reconnue. Les clés commencent ainsi : OpenRouter sk-or-, NVIDIA nvapi-, Google AQ. or AIza, Claude sk-ant-api, OpenAI sk-proj-.');
    setBusy(true);
    setNote('Vérification…');
    const problem = await tryKey(link, owner, k);
    setBusy(false);
    if (problem) return setNote(problem);
    onSave({ ...link, [owner]: k });
    show(null);
    if (!FREE.includes(owner)) setAsking(owner as Paid);
  };
  const flip = (b: Provider | 'other', on: boolean) => {
    if (FREE.includes(b as Provider)) onSave({ ...link, off: on ? link.off.filter((x) => x !== b) : [...link.off, b as Provider] });
    else if (on) setAsking(b as Paid);
    else onSave({ ...link, paid: '' });
  };

  return (
    <>
      <h2>Tes clés IA</h2>
      <p>Les services gratuits se relaient en cas d’indisponibilité. Un service payant ne répond en priorité que si tu l’actives.</p>
      {BRAINS.map((b) => {
        const free = FREE.includes(b as Provider);
        const mine = b === 'other' ? link.cloudKey : link[b];
        const has = !!(mine || pc[b]);
        if (b === 'other' && !has) return null; // added under Settings, "Use another AI"
        const name = b === 'other' ? 'Autre IA' : NAMES[b];
        const on = has && (free ? !link.off.includes(b as Provider) : link.paid === b);
        return (
          <section key={b} className="pu-ai" aria-label={name}>
            <div>
              <button onClick={() => b !== 'other' && show(open === b ? null : b)} aria-expanded={open === b}>
                <b>{name}</b>
                <small>{free ? 'Gratuit' : 'Payant'} · {!has ? 'Ajouter une clé' : `${mine ? 'Clé ajoutée' : 'Clé du PC'}, ${on ? 'activé' : 'désactivé'}`}</small>
              </button>
              {has && <input type="checkbox" role="switch" checked={on} onChange={(e) => flip(b, e.target.checked)} aria-label={`Utiliser ${name}`} />}
            </div>
            {asking === b && (
              <div className="pu-cost" role="alertdialog" aria-label={`Utiliser ${name} ?`}>
                <p><b>Cette option est payante.</b> {name} est une API payante : chaque réponse sera facturée sur ton compte. Vérifie tes crédits.</p>
                <button className="jv-reset jv-go" onClick={() => (onSave({ ...link, paid: b as Paid }), setAsking(null))}>Oui, utiliser {name}</button>
                <button className="jv-reset" onClick={() => setAsking(null)}>Laisser désactivé</button>
              </div>
            )}
            {open === b && (
              <>
                <ol>
                  <li>
                    Ouvre {name} et connecte-toi. {SIGN_IN[b]}
                    <button className="jv-reset jv-go" onClick={() => void openKeyPage(b).catch((e) => setNote(String(e)))}>Ouvrir {name}</button>
                  </li>
                  <li>Appuie sur <b>{MAKE[b]}</b>, donne un nom à la clé puis copie-la.</li>
                  <li>
                    Reviens ici et colle la clé.
                    <button className="jv-reset jv-go" disabled={busy} onClick={() => void pasteKey().then(add).catch((e) => setNote(String(e)))}>Coller ma clé</button>
                  </li>
                </ol>
                <form onSubmit={(e) => (e.preventDefault(), void add(key))}>
                  <input type="password" value={key} onChange={(e) => setKey(e.target.value)} placeholder="Ou saisis-la ici" aria-label="Clé IA" autoComplete="off" />
                  {key && <button className="jv-reset" disabled={busy}>Ajouter</button>}
                </form>
                <p role="status">{note || 'La clé reste sur le téléphone et n’est transmise qu’au service choisi.'}</p>
                {mine && <button className="jv-reset" onClick={() => (onSave({ ...link, [b]: '', paid: link.paid === b ? '' : link.paid }), show(null))}>Supprimer cette clé</button>}
              </>
            )}
          </section>
        );
      })}
    </>
  );
}

function GemmaStep({ link, gemma, onSave, onDone }: { link: PhoneLink; gemma: GemmaState | null; onSave: (l: PhoneLink) => void; onDone: () => void }) {
  const [note, setNote] = useState('');
  const s = gemma?.state ?? 'none';
  const pct = Math.min(100, Math.round((gemma?.done ?? 0) * 100));
  const get = () => (setNote(''), void gemmaGet().catch((e) => setNote(String(e))));
  return (
    <>
      <h2>Gemma sur ce téléphone</h2>
      <p>L’IA gratuite de Google tourne sur ton téléphone sans Internet. Les échanges avec Gemma restent sur l’appareil. Les modèles distants peuvent être plus rapides et économiser la batterie.</p>
      {gemma?.lowMemory && s !== 'ready' && <p className="pu-warn">Ce téléphone a moins de 6 Go de RAM : Gemma peut être lent ou s’arrêter. Une clé gratuite peut mieux convenir.</p>}
      {(s === 'none' || s === 'failed') && (
        <>
          {s === 'failed' && !note && <p role="status">Le téléchargement a échoué. Réessaie.</p>}
          <button className="jv-reset jv-go" onClick={get}>Télécharger (2,5 Go, en Wi-Fi)</button>
        </>
      )}
      {(s === 'loading' || s === 'waiting' || s === 'checking') && (
        <>
          <progress max={100} value={s === 'checking' ? 100 : pct} aria-label="Téléchargement de Gemma" />
          <p role="status">
            {s === 'checking' ? 'Vérification du téléchargement…' : s === 'waiting' ? `En attente du Wi-Fi (${pct}%)` : `${pct}%. Tu peux quitter Ultron, le téléchargement continue.`}
          </p>
        </>
      )}
      {s === 'ready' && (
        <>
          <label className="pu-check">
            <input type="checkbox" checked={link.gemmaFirst} onChange={(e) => onSave({ ...link, gemmaFirst: e.target.checked })} />
            <span><b>Toujours privilégier Gemma</b><small>Désactivé : Gemma prend le relais sans Internet ou sans clé.</small></span>
          </label>
          <button className="jv-reset jv-go" onClick={onDone}>Terminé</button>
        </>
      )}
      {s !== 'none' && s !== 'checking' && (
        <button className="jv-reset" onClick={() => void gemmaDelete()}>{s === 'ready' ? 'Supprimer (libère 2,5 Go)' : 'Annuler'}</button>
      )}
      <p role="alert">{note}</p>
    </>
  );
}

const CSS = `
.pu{position:absolute;inset:0;z-index:11;display:flex;flex-direction:column;gap:16px;overflow-y:auto;padding:max(env(safe-area-inset-top),36px) 20px max(env(safe-area-inset-bottom),28px);background:#0d0404;color:var(--text);font:400 16px/1.45 "Geist Variable",sans-serif}
.pu>header{display:flex;justify-content:space-between;flex:none}
.pu h2{margin:0 0 -4px;font-size:32px;font-weight:300;line-height:1.15;letter-spacing:-.02em}
.pu p{margin:0;color:var(--muted)}.pu p:empty{display:none}.pu .pu-warn{color:#ffb4a0}
.pu-way{display:flex;align-items:center;gap:18px;flex:none;min-height:96px;padding:18px 20px;border:1px solid var(--edge);border-radius:28px;background:#1d0b0b;color:var(--text);text-align:left;font:inherit}
.pu-way:active{background:#2c1010}.pu-way svg{flex:none;color:var(--acc)}
.pu b{font-weight:500}.pu-way b{font-size:18px}.pu small{display:block;margin-top:2px;font-size:15px;line-height:1.4;color:var(--muted)}
.pu .jv-reset{flex:none;width:100%;min-height:52px;border:1px solid var(--edge);border-radius:26px;background:none;color:var(--text);font:500 16px "Geist Variable",sans-serif}
.pu .jv-go{border-color:var(--acc);background:color-mix(in srgb,var(--acc) 22%,transparent)}.pu .jv-reset:disabled{opacity:.5}
.pu-ai{flex:none;display:flex;flex-direction:column;gap:16px;padding:6px 20px;border:1px solid var(--edge);border-radius:28px;background:#1d0b0b}
.pu-ai>div:first-child{display:flex;align-items:center;gap:16px}.pu-ai>div:first-child>button{flex:1;min-height:60px;padding:0;border:0;background:none;color:var(--text);text-align:left;font:inherit}
.pu-ai>:last-child:not(:first-child){margin-bottom:14px}.pu-cost{display:flex;flex-direction:column;gap:12px}.pu-cost p{color:#ffb4a0}
.pu [role=switch]{appearance:none;flex:none;position:relative;width:56px;height:32px;margin:0;border-radius:16px;background:rgba(255,255,255,.16);transition:background .2s}
.pu [role=switch]::before{content:"";position:absolute;inset:-8px}
.pu [role=switch]::after{content:"";position:absolute;left:4px;top:4px;width:24px;height:24px;border-radius:50%;background:var(--text);transition:transform .2s}
.pu [role=switch]:checked{background:var(--acc)}.pu [role=switch]:checked::after{transform:translateX(24px)}
.pu ol{margin:0;padding:0;list-style:none;counter-reset:s;display:flex;flex-direction:column;gap:18px}
.pu li{position:relative;padding-left:42px;counter-increment:s}
.pu li::before{content:counter(s);position:absolute;left:0;top:-3px;width:28px;height:28px;border-radius:50%;background:rgba(255,255,255,.1);text-align:center;font-size:15px;line-height:28px}
.pu li .jv-reset{margin-top:12px}
.pu form{display:flex;gap:10px}.pu form .jv-reset{width:auto;padding:0 22px}
.pu input[type=password]{flex:1;min-width:0;height:52px;padding:0 18px;border:1px solid var(--edge);border-radius:26px;background:#1d0b0b;color:var(--text);font:inherit}
.pu progress{width:100%;height:8px;accent-color:var(--acc)}
.pu-check{display:flex;gap:16px;align-items:center;min-height:56px}.pu-check input{flex:none;width:24px;height:24px;accent-color:var(--acc)}
`;
