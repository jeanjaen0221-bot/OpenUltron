import { describe, it, expect } from 'vitest';
import { deviceCommand } from './androidTools';

describe('Android deterministic French commands', () => {
  it('handles local media and alarms', () => {
    expect(deviceCommand('Règle le volume à 50 %')).toEqual({action:'volume',value:'50'});
    expect(deviceCommand('alarme à 7 h 30')).toEqual({action:'alarm',value:'7:30'});
    expect(deviceCommand('pause la musique')).toEqual({action:'pause',value:''});
  });
  it('prepares, never directly sends, a phone action', () => {
    expect(deviceCommand('appelle +32470000000')).toEqual({action:'dial',value:'+32470000000'});
    expect(deviceCommand('prépare un SMS à 0470000000')).toEqual({action:'sms',value:'0470000000'});
    expect(deviceCommand('envoie un SMS à 0470000000')).toBeNull();
  });
  it('does not claim to execute unrelated or malformed requests', () => {
    expect(deviceCommand('résume mes mails')).toBeNull();
    expect(deviceCommand('alarme à 25 h 00')).toBeNull();
    expect(deviceCommand('règle le volume à 200 %')).toBeNull();
  });
});
