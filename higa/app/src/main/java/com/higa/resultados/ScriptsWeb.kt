package com.higa.resultados

/**
 * Pequeños programas (JavaScript) que la app ejecuta dentro de las páginas del HIGA
 * para completar formularios y tocar botones sola.
 *
 * Todos devuelven un texto JSON como {"estado": "..."} para que la app sepa qué pasó.
 */
object ScriptsWeb {

    /** Convierte un texto en un literal de JavaScript seguro ('...' con comillas escapadas). */
    private fun js(texto: String): String =
        "'" + texto
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " ")
            .replace("\r", " ") + "'"

    // ---------------------------------------------------------------------
    //  Inicio de sesión
    // ---------------------------------------------------------------------

    /** Completa usuario y contraseña en la página de login de la intranet (no envía el formulario). */
    fun completarLogin(usuario: String, clave: String): String = """
        (function() {
            var usuario = document.getElementById('user_name');
            var clave = document.getElementById('user_pass');
            var ingresar = document.getElementById('btningresar');
            if (!usuario || !clave || !ingresar) return 'FORMULARIO_NO_ENCONTRADO';

            var form = usuario.form;
            if (!form || form.action.indexOf('/intranet/higa/index.php') === -1) {
                return 'FORMULARIO_NO_CORRESPONDE';
            }

            usuario.value = ${js(usuario)};
            clave.value = ${js(clave)};
            [usuario, clave].forEach(function(e) {
                e.dispatchEvent(new Event('input', {bubbles: true}));
                e.dispatchEvent(new Event('change', {bubbles: true}));
            });
            return 'CAMPOS_COMPLETADOS';
        })();
    """.trimIndent()

    /** Toca "Ingresar" en la página de login (se usa solo si la sesión venció en medio de una consulta). */
    const val TOCAR_INGRESAR = """
        (function() {
            var ingresar = document.getElementById('btningresar');
            if (!ingresar) return 'NO';
            ingresar.click();
            return 'OK';
        })();
    """

    // ---------------------------------------------------------------------
    //  Búsqueda por DNI
    // ---------------------------------------------------------------------

    /** Completa DNI y fechas en la búsqueda de resultados y toca "Buscar". */
    fun buscarDni(documento: String, desde: String, hasta: String): String = """
        (function() {
            function poner(campo, valor) {
                if (!campo) return;
                var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');
                if (setter && setter.set) setter.set.call(campo, valor); else campo.value = valor;
                campo.dispatchEvent(new Event('input', {bubbles: true}));
                campo.dispatchEvent(new Event('change', {bubbles: true}));
            }

            // Tipo de documento: DNI.
            var selectorTipo = Array.from(document.querySelectorAll('select')).find(function(s) {
                return /D\.?N\.?I\.?|DNI/i.test(s.innerText || '');
            });
            if (selectorTipo) {
                var opcion = Array.from(selectorTipo.options).find(function(o) {
                    return /D\.?N\.?I\.?|DNI/i.test(o.text);
                });
                if (opcion) {
                    selectorTipo.value = opcion.value;
                    selectorTipo.dispatchEvent(new Event('change', {bubbles: true}));
                }
            }

            var campos = Array.from(document.querySelectorAll('input')).filter(function(x) {
                return x.offsetParent !== null;
            });
            function describe(x) { return (x.name || '') + ' ' + (x.id || '') + ' ' + (x.placeholder || ''); }

            var campoDni = campos.find(function(x) { return /dni|document|documento/i.test(describe(x)); }) || campos[0];
            poner(campoDni, ${js(documento)});

            var campoFechas = campos.filter(function(x) { return /date|fecha/i.test(describe(x)); });
            var desde = ${js(desde)};
            var hasta = ${js(hasta)};
            if (campoFechas[0] && desde) poner(campoFechas[0], desde);
            if (campoFechas[1] && hasta) poner(campoFechas[1], hasta);

            setTimeout(function() {
                var buscar = Array.from(document.querySelectorAll('button, input, a')).find(function(x) {
                    return /buscar/i.test((x.innerText || x.value || '').trim());
                });
                if (buscar) buscar.click();
            }, 700);
            return 'OK';
        })();
    """.trimIndent()

    /** Devuelve la dirección del recuadro (iframe) donde el HIGA muestra la lista del laboratorio. */
    const val LEER_DIRECCION_LISTA = """
        (function() {
            var f = document.getElementById('frame-laboratorio') ||
                    document.querySelector('iframe[src*="consultaresultado"]') ||
                    document.querySelector('iframe');
            return f ? (f.src || '') : '';
        })();
    """

    // ---------------------------------------------------------------------
    //  Lista de órdenes y botón PDF
    // ---------------------------------------------------------------------

    /**
     * Toca el ícono PDF de la orden número [indice] (0 = la primera) en la lista del paciente.
     * Solo cuenta las órdenes PLANTA · DERIVACION cuyo origen es CEMA GRAL. PUEYRREDON
     * o CENTRO DE SALUD: las demás (ambulatorio, internación…) se saltean.
     *
     * Si la lista está dividida en páginas, primero intenta mostrar todas las órdenes
     * juntas ("Mostrar Todos"). Si aun así quedan páginas, avisa con masPaginas: true
     * para que el control por DNI lo marque y se revise a mano.
     *
     * Con [soloCompletos] (revisión diaria): si alguna orden derivada no está en FIN, VALIDADO o LIBERADO,
     * o la lista tiene más páginas, no toca nada y devuelve PENDIENTE.
     */
    fun tocarOrden(indice: Int, soloCompletos: Boolean = false): String = """
        (function(i) {
            try {
                function vis(e) { return !!(e.getClientRects().length); }

                // --- Páginas: intenta mostrar todas las órdenes en una sola página ---
                try {
                    // Tablas DataTables (las más comunes): "mostrar todos".
                    if (window.jQuery && jQuery.fn && jQuery.fn.dataTable) {
                        jQuery('table').each(function() {
                            if (jQuery.fn.dataTable.isDataTable(this)) {
                                var tabla = jQuery(this).DataTable();
                                if (tabla.page.len() !== -1) tabla.page.len(-1).draw(false);
                            }
                        });
                    }
                } catch (_) {}
                // Selector "Mostrar 10 / 25 / 50 / Todos registros": elige la opción más grande.
                Array.from(document.querySelectorAll('select')).forEach(function(s) {
                    var cerca = (s.name || '') + ' ' + (s.id || '') + ' ' + (s.getAttribute('aria-controls') || '') + ' ' +
                        ((s.closest('label') || s.parentElement || {}).innerText || '');
                    if (!/length|registros|entries|por\s*p[aá]gina|mostrar|cantidad/i.test(cerca)) return;
                    var mejor = null, mejorValor = -1;
                    Array.from(s.options).forEach(function(o) {
                        var v = (/todos|todas|all/i.test(o.text) || o.value === '-1') ? Infinity : parseInt(o.text, 10);
                        if (!isNaN(v) && v > mejorValor) { mejorValor = v; mejor = o; }
                    });
                    if (mejor && s.value !== mejor.value) {
                        s.value = mejor.value;
                        s.dispatchEvent(new Event('change', {bubbles: true}));
                    }
                });

                // ¿Quedan otras páginas? (botón "Siguiente" habilitado o "Mostrando 1 a 10 de 23")
                function quedanPaginas() {
                    var paginador = Array.from(document.querySelectorAll(
                        '.pagination, .dataTables_paginate, .dt-paging, [class*="paginat"], [class*="paginac"], nav[aria-label*="ag"]'
                    )).filter(vis);
                    var siguiente = paginador.some(function(p) {
                        return Array.from(p.querySelectorAll('a, button, li, span')).some(function(b) {
                            var t = (b.innerText || '').trim();
                            var deshabilitado = /disabled|deshabilit/i.test(b.className || '') ||
                                /disabled/i.test((b.parentElement && b.parentElement.className) || '') || b.disabled;
                            return vis(b) && !deshabilitado && (/^(siguiente|next|›|»|>|2)$/i.test(t));
                        });
                    });
                    var info = (document.body ? document.body.innerText : '')
                        .match(/(\d+)\s*(?:a|al|-|to)\s*(\d+)\s*(?:de|of)\s*(\d+)\s*(?:registros|entradas|entries|resultados|[oó]rdenes)/i);
                    var faltan = info ? parseInt(info[2], 10) < parseInt(info[3], 10) : false;
                    // Formato de la lista del HIGA: "Página [1] de N".
                    var paginas = (document.body ? document.body.innerText : '').match(/P[aá]gina\s*\d*\s*de\s*(\d+)/i);
                    var variasPaginas = paginas ? parseInt(paginas[1], 10) > 1 : false;
                    // Botón "siguiente" con ícono (sin texto) que no esté deshabilitado.
                    var botonSiguiente = Array.from(document.querySelectorAll('[id^="next_"], .ui-icon-seek-next'))
                        .map(function(b) { return b.closest('td, a, button, li') || b; })
                        .some(function(b) { return vis(b) && !/disabled/i.test(b.className || ''); });
                    return siguiente || faltan || variasPaginas || botonSiguiente;
                }

                function controles(tr) {
                    var lista = [];
                    Array.from(tr.querySelectorAll(
                        'a, button, img, input[type=image], [onclick], i, span, svg'
                    )).forEach(function(e) {
                        if (!vis(e)) return;
                        var cursor = '';
                        try { cursor = getComputedStyle(e).cursor; } catch (_) {}
                        var sirve = e.tagName === 'A' || e.tagName === 'BUTTON' ||
                            e.tagName === 'IMG' || e.tagName === 'INPUT' ||
                            e.hasAttribute('onclick') || cursor === 'pointer';
                        if (!sirve) return;
                        var c = e.closest('a, button, [onclick]') || e;
                        if (lista.indexOf(c) < 0) lista.push(c);
                    });
                    return lista;
                }

                // Filas de órdenes: tienen un número de 6 a 9 dígitos y algún ícono.
                var filas = Array.from(document.querySelectorAll('tr')).filter(function(tr) {
                    var t = tr.innerText || '';
                    return vis(tr) && !tr.querySelector('th') &&
                        /\b\d{6,9}\b/.test(t) && !/DNI/i.test(t) &&
                        controles(tr).length > 0;
                });

                if (filas.length === 0) {
                    var hayEncabezado = /Orden/i.test(document.body ? document.body.innerText : '');
                    return JSON.stringify({estado: hayEncabezado ? 'SIN_ORDENES' : 'NO_LISTA'});
                }

                // Solo las órdenes derivadas desde el CEMA o un centro de salud
                // (sin importar mayúsculas, tildes ni saltos de línea).
                var todas = filas.length;
                function normal(tr) {
                    return (tr.innerText || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '')
                        .replace(/\s+/g, ' ').toUpperCase();
                }
                filas = filas.filter(function(tr) {
                    var t = normal(tr);
                    return /\bPLANTA\b/.test(t) && /\bDERIVACION\b/.test(t) &&
                        (/\bCEMA\b.*\bGRAL\b\.?\s*PUEYRREDON\b/.test(t) || /\bCENTRO\s+DE\s+SALUD\b/.test(t));
                });
                if (filas.length === 0) {
                    return JSON.stringify({estado: 'SIN_CEMA', todas: todas, masPaginas: quedanPaginas()});
                }

                // Estado de cada orden: FIN, VALIDADO o LIBERADO = terminada
                // (no cuenta si dice PARCIAL, NO VALIDADO o NO LIBERADO).
                function terminada(tr) {
                    var t = normal(tr);
                    if (/\bPARCIAL\b|\bNO\s+(VALIDAD[OA]|LIBERAD[OA])\b|\bSIN\s+(VALIDAR|LIBERAR)\b/.test(t)) return false;
                    return /\b(FIN|VALIDAD[OA]|LIBERAD[OA])\b/.test(t);
                }
                var terminadas = filas.filter(terminada).length;
                var hayMasPaginas = quedanPaginas();
                if (${if (soloCompletos) "true" else "false"} && (terminadas < filas.length || hayMasPaginas)) {
                    return JSON.stringify({estado: 'PENDIENTE', derivadas: filas.length, terminadas: terminadas, masPaginas: hayMasPaginas});
                }
                if (i >= filas.length) {
                    return JSON.stringify({estado: 'FIN', total: filas.length, terminadas: terminadas, masPaginas: hayMasPaginas});
                }

                var iconos = controles(filas[i]);
                var objetivo = iconos.find(function(e) {
                    var h = (e.outerHTML || '').slice(0, 500).toLowerCase();
                    return h.indexOf('pdf') >= 0 && h.indexOf('search') < 0 && h.indexOf('lupa') < 0;
                });
                // Si no lo reconoce por el nombre, usa el segundo ícono (el primero es la lupa).
                if (!objetivo) objetivo = iconos.length > 1 ? iconos[1] : iconos[0];

                objetivo.scrollIntoView({block: 'center'});
                objetivo.click();
                return JSON.stringify({estado: 'CLIC', total: filas.length, terminadas: terminadas, masPaginas: hayMasPaginas});
            } catch (e) {
                return JSON.stringify({estado: 'ERROR', mensaje: String(e)});
            }
        })($indice);
    """.trimIndent()

    /**
     * Toca el botón "PDF" de la ventana "Seleccionar Pruebas a Imprimir".
     * Lo busca también dentro de recuadros (iframes) y simula un toque completo.
     */
    const val TOCAR_PDF = """
        (function() {
            try {
                var docs = [];
                (function juntar(d, nivel) {
                    if (!d || nivel > 4) return;
                    docs.push(d);
                    Array.from(d.querySelectorAll('iframe, frame')).forEach(function(f) {
                        try { juntar(f.contentDocument, nivel + 1); } catch (_) {}
                    });
                })(document, 0);

                function vis(e) { return !!(e.getClientRects().length) && !e.disabled; }
                function texto(e) {
                    return (e.innerText || e.value || e.getAttribute('title') || '')
                        .trim().replace(/\s+/g, ' ').toUpperCase();
                }

                // El elemento más chico que diga exactamente "PDF".
                var objetivo = null;
                docs.some(function(d) {
                    var candidatos = Array.from(d.querySelectorAll(
                        'a, button, input[type=button], input[type=submit], [role="button"], [onclick], span, div'
                    )).filter(vis).filter(function(e) { return texto(e) === 'PDF'; });
                    candidatos.sort(function(a, b) {
                        return a.getElementsByTagName('*').length - b.getElementsByTagName('*').length;
                    });
                    objetivo = candidatos[0] || null;
                    return !!objetivo;
                });

                if (!objetivo) return JSON.stringify({estado: 'NO', documentos: docs.length});

                var boton = objetivo.closest('a, button, input, [role="button"], [onclick]') || objetivo;
                boton.scrollIntoView({block: 'center'});

                var vista = boton.ownerDocument.defaultView || window;
                ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(tipo) {
                    try {
                        boton.dispatchEvent(new vista.MouseEvent(tipo, {bubbles: true, cancelable: true, view: vista}));
                    } catch (_) {}
                });
                boton.click();

                return JSON.stringify({estado: 'CLIC', tag: boton.tagName});
            } catch (e) {
                return JSON.stringify({estado: 'ERROR', mensaje: String(e)});
            }
        })();
    """

    // ---------------------------------------------------------------------
    //  Diagnóstico (solo se usa si algo falla)
    // ---------------------------------------------------------------------

    /** Lista los botones visibles de la página, para entender por qué falló un paso. */
    const val DIAGNOSTICO = """
        (function() {
            var controles = Array.from(document.querySelectorAll(
                'tr, a, button, img, input, [onclick], [role="button"]'
            )).filter(function(e) { return !!(e.getClientRects().length); })
              .slice(0, 80)
              .map(function(e) {
                  return {
                      tag: e.tagName,
                      id: (e.id || '').slice(0, 40),
                      clase: (typeof e.className === 'string' ? e.className : '').slice(0, 60),
                      onclick: (e.getAttribute('onclick') || '').slice(0, 80),
                      href: (e.getAttribute('href') || '').slice(0, 80),
                      src: (e.getAttribute('src') || '').slice(-40),
                      texto: (e.tagName === 'TR' ? '' : (e.innerText || e.value || '')).trim().slice(0, 15)
                  };
              });
            var internos = [];
            Array.from(document.querySelectorAll('iframe, frame')).forEach(function(f) {
                try {
                    internos.push({
                        src: (f.getAttribute('src') || '').slice(0, 80),
                        botones: Array.from(f.contentDocument.querySelectorAll('a, button, input, [onclick]'))
                            .slice(0, 40)
                            .map(function(e) {
                                return e.tagName + ' | ' + (e.id || '') + ' | ' +
                                    (e.innerText || e.value || '').trim().slice(0, 15);
                            })
                    });
                } catch (err) {
                    internos.push({src: (f.getAttribute('src') || '').slice(0, 80), bloqueado: true});
                }
            });
            return JSON.stringify({iframes: internos, controles: controles});
        })();
    """
}
