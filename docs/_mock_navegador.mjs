// docs/_mock_navegador.mjs — navegador de mentirijillas compartido por los repros.
//
// Node >= 21 expone `globalThis.navigator` como una propiedad con getter y SIN
// setter (`Object.getOwnPropertyDescriptor(globalThis,'navigator').set ===
// undefined`). Hacer `globalThis.navigator = ...` revienta con:
//   TypeError: Cannot set property navigator of #<Object> which has only a getter
// La propiedad sí es `configurable`, así que Object.defineProperty es la forma
// portable de instalar el mock tanto en Node 18/20 como en Node 22+.
//
// Uso: instalarNavegadorFalso(win) después de construir el objeto `win` y antes
// de evaluar app/src/main/assets/drama_auto.js.

export function instalarNavegadorFalso(win) {
  const setTimeoutReal = globalThis.setTimeout;
  const definir = (nombre, valor) => Object.defineProperty(globalThis, nombre, {
    value: valor,
    configurable: true,
    writable: true,
    enumerable: true,
  });

  definir('window', win);
  definir('document', {
    readyState: 'complete',
    addEventListener() {},
    createElement: () => ({}),
  });
  definir('location', win.location);
  definir('navigator', win.navigator);
  definir('localStorage', win.localStorage);
  // El JS del asset usa temporizadores: se deja pasar setTimeout al timer real
  // (los repros miden cadencias), pero el intervalo de fondo se neutraliza.
  definir('setInterval', () => 0);
  definir('setTimeout', (f, ms) => setTimeoutReal(f, ms));
  definir('clearInterval', () => {});
  definir('clearTimeout', () => {});
}
