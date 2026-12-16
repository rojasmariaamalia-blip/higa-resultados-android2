/**
 * Arma el texto de un PDF "ordenado por posición", como lo hace la app de Android:
 * cada renglón del PDF queda en una línea, con sus columnas de izquierda a derecha.
 *
 * Recibe, por página, los pedacitos de texto que da pdf.js ({str, transform, width, height}).
 */
(function (global) {
  'use strict';

  function armarTexto(paginas) {
    const salida = [];
    for (const items of paginas) {
      const piezas = items
        .filter((it) => it.str && it.str.trim() !== '')
        .map((it) => {
          const t = it.transform;
          const alto = Math.abs(it.height) || Math.hypot(t[2], t[3]) || 10;
          return { texto: it.str, x: t[4], y: t[5], ancho: it.width || 0, alto };
        })
        // De arriba hacia abajo (en el PDF la y crece hacia arriba), y de izquierda a derecha.
        .sort((a, b) => b.y - a.y || a.x - b.x);

      // Junta en un mismo renglón lo que está a la misma altura (con un margen chico).
      const renglones = [];
      for (const p of piezas) {
        const r = renglones[renglones.length - 1];
        if (r && Math.abs(r.y - p.y) <= Math.max(2, 0.45 * Math.min(r.alto, p.alto))) r.piezas.push(p);
        else renglones.push({ y: p.y, alto: p.alto, piezas: [p] });
      }

      for (const r of renglones) {
        r.piezas.sort((a, b) => a.x - b.x);
        let linea = '', finAnterior = null;
        for (const p of r.piezas) {
          if (finAnterior !== null) {
            const hueco = p.x - finAnterior;
            if (hueco > 0.15 * p.alto && !/\s$/.test(linea) && !/^\s/.test(p.texto)) linea += ' ';
          }
          linea += p.texto;
          finAnterior = Math.max(finAnterior === null ? -Infinity : finAnterior, p.x + p.ancho);
        }
        salida.push(linea);
      }
    }
    return salida.join('\n');
  }

  const TextoPdf = { armarTexto };
  if (typeof module !== 'undefined' && module.exports) module.exports = TextoPdf;
  else global.TextoPdf = TextoPdf;
})(typeof window !== 'undefined' ? window : globalThis);
