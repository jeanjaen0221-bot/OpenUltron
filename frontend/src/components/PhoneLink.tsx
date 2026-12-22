import { useEffect, useMemo, useRef, useState } from 'react';
import { ScanLine, Sparkles, X } from 'lucide-react';
import { cloudNames, pcKeys } from '../lib/brain';
import { readQr, RAILWAY_URL, type PhoneLink } from '../lib/phone';
import { linkCode, qr, readLinkCode } from '../lib/qr';
import { CAM_CSS, openCam } from './PhoneVision';

/** On the PC: the code the phone scans. Dark on white, with the quiet border readers need. */
export function LinkQr({ address, pairKey }: { address: string; pairKey: string }) {
  const path = useMemo(() => {
    try {
      return qr(linkCode(address, pairKey)).flatMap((row, y) => row.map((on, x) => (on ? `M${x + 4} ${y + 4}h1v1h-1z` : ''))).join('');
    } catch {
      return ''; // a very long PC name: type it in instead
    }
  }, [address, pairKey]);
  if (!path) return null;
  return (
    <svg viewBox="0 0 45 45" role="img" aria-label="QR code d’appairage du téléphone" shapeRendering="crispEdges" style={{ width: 220, maxWidth: '100%', borderRadius: 12, background: '#fff' }}>
      <path d={path} fill="#000" />
    </svg>
  );
}

/** On the phone: run alone, or linked to the PC. */
export function PhoneLinkSettings(p: {
  link: PhoneLink;
  linked: boolean;
  onChange: (l: PhoneLink) => void;
  onSave: (l: PhoneLink) => void;
  onScan: () => void;
  onSetup: () => void;
  onForget: () => void;
}) {
  const { link } = p;
  const paired = !!(link.address && link.key);
  const clouds = cloudNames(link);
  const field = (k: 'address' | 'key' | 'cloudBase' | 'cloudKey' | 'cloudModel') => ({
    value: link[k],
    onChange: (e: { target: { value: string } }) => p.onChange({ ...link, [k]: e.target.value }),
  });
  return (
    <fieldset>
      <legend>Mode de fonctionnement</legend>
      <div className="ph-tabs pl-mode" role="group" aria-label="Mode de fonctionnement">
        <button aria-pressed={link.standalone} onClick={() => p.onSave({ ...link, standalone: true })}>Autonome</button>
        <button aria-pressed={!link.standalone} onClick={() => p.onSave({ ...link, standalone: false })}>Connecté à un serveur ou PC</button>
      </div>
      {link.standalone ? (
        <p className="jv-hint">Ultron fonctionne uniquement sur ce téléphone.</p>
      ) : (
        <>
          <p className="jv-hint" role="status">
            {p.linked
              ? `Connecté à ${link.address.replace('https://', '')}. Moteur IA et outils disponibles sur ce serveur.`
              : paired
                ? 'Le serveur ne répond pas. Ultron utilise le moteur du téléphone s’il est disponible.'
                : 'Sélectionne le serveur Railway personnel ou scanne le QR code de ton PC.'}
          </p>
          <button className="jv-reset jv-go" onClick={p.onScan}>
            <ScanLine size={18} aria-hidden /> {paired ? 'Scanner un nouveau code' : 'Scanner le QR code'}
          </button>
          <button className="jv-reset" type="button" onClick={() => p.onChange({ ...link, address: RAILWAY_URL, key: link.address === RAILWAY_URL ? link.key : '' })}>
            Utiliser mon serveur Railway
          </button>
          <details open={link.address === RAILWAY_URL ? true : undefined}>
            <summary>Saisir manuellement</summary>
            <label>
              Adresse HTTPS du serveur ou PC
              <input {...field('address')} placeholder="https://my-pc.tail1234.ts.net" autoCapitalize="none" />
            </label>
            <label>
              Clé d’appairage
              <input type="password" {...field('key')} />
            </label>
            <button className="jv-reset" onClick={() => p.onSave(link)}>Enregistrer et connecter</button>
          </details>
          {paired && <button className="jv-reset" onClick={p.onForget}>Oublier ce serveur et ses clés IA</button>}
        </>
      )}
      <p className="jv-hint">
        {clouds.length
          ? `Sans le serveur : ${clouds.join(', ')}${Object.values(pcKeys()).some(Boolean) ? ' (clés copiées depuis ton PC)' : ''}.`
          : 'Sans serveur, installe Gemma pour utiliser Ultron sans clé API.'}
      </p>
      <button className="jv-reset jv-go" onClick={p.onSetup}><Sparkles size={18} aria-hidden /> Configurer le moteur IA</button>
      <details>
        <summary>Utiliser une autre IA (avancé)</summary>
        <label>
          Clé API
          <input type="password" {...field('cloudKey')} />
        </label>
        <label>
          Modèle
          <input {...field('cloudModel')} autoCapitalize="none" />
        </label>
        <label>
          Adresse API
          <input {...field('cloudBase')} autoCapitalize="none" />
        </label>
        <button className="jv-reset" onClick={() => p.onSave(link)}>Enregistrer</button>
        <p className="jv-hint">Ta clé reste sur ce téléphone et n’est transmise qu’à cette adresse. Ce service peut être payant : active-le seulement si tu le souhaites, dans la configuration du moteur IA.</p>
      </details>
    </fieldset>
  );
}

/** On the phone: point the back camera at the PC's code. Links only after you say yes. */
export function PhoneScan({ onLink, onExit }: { onLink: (l: { address: string; key: string }) => void; onExit: () => void }) {
  const video = useRef<HTMLVideoElement>(null);
  const [found, setFound] = useState<{ address: string; key: string } | null>(null);
  const [note, setNote] = useState('');

  useEffect(() => {
    if (found) return;
    let dead = false;
    let stream: MediaStream | null = null;
    void (async () => {
      try {
        const s = await openCam('back');
        if (dead) return s.getTracks().forEach((t) => t.stop());
        stream = s;
        const v = video.current!;
        v.srcObject = s;
        await v.play();
        while (!dead) {
          const text = await readQr(v);
          if (dead) return;
          if (text) {
            const l = readLinkCode(text);
            if (l) return setFound(l);
            setNote('That isn’t an Ultron code. On your PC: Settings, Phone, Pair my phone.');
          }
          await new Promise((r) => setTimeout(r, 250));
        }
      } catch (e) {
        if (!dead) setNote((e as Error).name === 'NotAllowedError' ? 'Ultron needs the camera. Allow it in Android Settings, Apps, Ultron, Permissions.' : 'The scanner didn’t start. Choose “Saisir manuellement”.');
      }
    })();
    return () => {
      dead = true;
      stream?.getTracks().forEach((t) => t.stop());
    };
  }, [found]);

  return (
    <div className="pv pl-scan" role="dialog" aria-label="Scanner le code de ton PC">
      <video ref={video} className="pv-cam" muted playsInline />
      <div className="pv-frame" aria-hidden><i /><i /><i /><i /></div>
      <header className="pv-top">
        <button className="ph-ico" onClick={onExit} aria-label="Fermer le scanner"><X size={24} /></button>
        <b>Scanner le code du PC</b>
      </header>
      {found ? (
        <section className="pl-ask" role="alertdialog" aria-label="Relier ce téléphone ?">
          <h3>Relier ce PC ?</h3>
          <p>{found.address.replace('https://', '')}</p>
          <p>Ultron utilisera le moteur IA et les outils du PC, partagera les conversations et copiera les clés IA sur ce téléphone. Accepte uniquement si c’est ton PC.</p>
          <button className="jv-reset jv-go" onClick={() => onLink(found)}>Oui, relier</button>
          <button className="jv-reset" onClick={onExit}>Non</button>
        </section>
      ) : (
        note && <p className="pv-note" role="status">{note}</p>
      )}
      <style>{CAM_CSS + CSS}</style>
    </div>
  );
}

const CSS = `
.pl-scan{z-index:12}
.pl-scan .pv-top{min-height:56px;font-weight:500;font-size:17px}
.pl-scan .pv-frame{inset:0;margin:auto;width:70vw;height:70vw;max-width:340px;max-height:340px}
.pl-ask{position:absolute;left:14px;right:14px;bottom:max(env(safe-area-inset-bottom),14px);z-index:4;display:flex;flex-direction:column;gap:12px;padding:24px;border-radius:32px;background:#1d0b0b;color:var(--text)}
.pl-ask h3{margin:0;font-size:24px;font-weight:400;letter-spacing:-.02em}
.pl-ask p{margin:0;line-height:1.45;overflow-wrap:anywhere}.pl-ask p+p{color:var(--muted)}
.pl-ask .jv-reset{height:52px;border-radius:26px;border:1px solid var(--edge);background:none;color:var(--text);font:500 16px "Geist Variable",sans-serif}
`;
