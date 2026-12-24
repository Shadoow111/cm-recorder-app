"use strict";
/* Markdown du cours -> page HTML prête à imprimer. Aucun accès réseau. */
(function () {
  function formule(tex, bloc) {
    try {
      return katex.renderToString(tex, { displayMode: bloc, throwOnError: true, strict: "ignore", output: "html", trust: false });
    } catch (e) {
      return "<code>" + ech(tex) + "</code>";   // formule invalide : source lisible plutôt qu'une erreur
    }
  }
  function ech(s) { return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;"); }

  function maths(md) {
    // règles de pandoc : $ ouvrant suivi d'un caractère non blanc, $ fermant précédé d'un non blanc et sans chiffre après
    md.inline.ruler.before("escape", "maths", function (st, silent) {
      var s = st.src, p = st.pos, open, close;
      if (s.startsWith("\\(", p)) { open = "\\("; close = "\\)"; }
      else if (s.startsWith("\\[", p)) { open = "\\["; close = "\\]"; }
      else if (s.startsWith("$$", p)) { open = "$$"; close = "$$"; }
      else if (s[p] === "$") { open = close = "$"; }
      else return false;
      var deb = p + open.length, fin = deb;
      if (open === "$" && /\s/.test(s[deb] || " ")) return false;
      while ((fin = s.indexOf(close, fin)) !== -1) {
        var ok = s[fin - 1] !== "\\" || close[0] === "\\";
        if (open === "$") ok = ok && !/\s/.test(s[fin - 1]) && !/\d/.test(s[fin + 1] || "") && fin > deb;
        if (ok) break;
        fin++;
      }
      if (fin === -1 || !s.slice(deb, fin).trim()) return false;
      if (!silent) {
        var t = st.push("maths", "", 0);
        t.content = s.slice(deb, fin); t.meta = { bloc: open === "$$" || open === "\\[" };
      }
      st.pos = fin + close.length;
      return true;
    });
    md.block.ruler.before("fence", "maths_bloc", function (st, l0, lmax, silent) {
      var ligne = function (n) { return st.src.slice(st.bMarks[n] + st.tShift[n], st.eMarks[n]); };
      var a = ligne(l0).trim(), ferm = a.startsWith("$$") ? "$$" : a.startsWith("\\[") ? "\\]" : null;
      if (!ferm) return false;
      var reste = a.slice(2), l = l0, corps = [];
      for (;;) {
        var i = reste.indexOf(ferm);
        if (i !== -1) {
          if (reste.slice(i + 2).trim()) return false;   // texte après la formule : traité en ligne
          corps.push(reste.slice(0, i)); break;
        }
        corps.push(reste);
        if (++l >= lmax) return false;
        reste = ligne(l);
      }
      if (silent) return true;
      var t = st.push("maths", "", 0);
      t.block = true; t.content = corps.join("\n").trim(); t.meta = { bloc: true }; t.map = [l0, l + 1];
      st.line = l + 1;
      return true;
    }, { alt: ["paragraph", "blockquote", "list"] });
    md.renderer.rules.maths = function (ts, i) {
      var h = formule(ts[i].content, ts[i].meta.bloc);
      return ts[i].meta.bloc ? (ts[i].block ? '<div class="formule">' + h + "</div>" : '<span class="formule" style="display:block">' + h + "</span>") : h;
    };
  }

  function encadres(md) {
    md.block.ruler.before("fence", "encadre", function (st, l0, lmax, silent) {
      var ligne = function (n) { return st.src.slice(st.bMarks[n] + st.tShift[n], st.eMarks[n]).trim(); };
      var m = /^:{3,}\s*\{?\.?([\wÀ-ÿ-]+)\}?\s*:*$/.exec(ligne(l0));
      if (!m) return false;
      if (silent) return true;
      var l = l0 + 1, dansCode = false;
      for (; l < lmax; l++) {
        if (/^(```|~~~)/.test(ligne(l))) dansCode = !dansCode;
        if (!dansCode && /^:{3,}$/.test(ligne(l))) break;
      }
      var o = st.push("encadre_open", "div", 1);
      o.block = true; o.attrs = [["class", m[1].toLowerCase() === "retenir" ? "retenir" : "note"]];
      var vm = st.lineMax, vp = st.parentType;
      st.lineMax = l; st.md.block.tokenize(st, l0 + 1, l); st.lineMax = vm; st.parentType = vp;
      st.push("encadre_close", "div", -1).block = true;
      st.line = Math.min(l + 1, lmax);
      return true;
    }, { alt: ["paragraph", "list"] });
  }

  var PLAN = { fr: "Plan", en: "Contents", zh: "目录", ja: "目次", ko: "목차", hi: "विषय-सूची", bn: "সূচিপত্র", es: "Índice", pt: "Sumário", it: "Indice",
    de: "Inhalt", nl: "Inhoud", pl: "Spis treści", ru: "Содержание", uk: "Зміст", ar: "المحتويات", fa: "فهرست", ur: "فہرست", tr: "İçindekiler",
    id: "Daftar isi", vi: "Mục lục", ro: "Cuprins" };
  var RTL = ["ar", "fa", "ur", "he"];

  /* Couleur de la matière assombrie pour rester lisible sur du blanc, avec ses deux teintes claires. */
  function teintes(hex) {
    var v = [1, 3, 5].map(function (i) { return parseInt(hex.substr(i, 2), 16); });
    var lum = function (c) { return (0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2]) / 255; };
    while (lum(v) > 0.36) v = v.map(function (x) { return x * 0.94; });
    var clair = function (k) { return "rgb(" + v.map(function (x) { return Math.round(255 - (255 - x) * k); }) + ")"; };
    var st = document.documentElement.style;
    st.setProperty("--a", clair(1)); st.setProperty("--l", clair(0.28)); st.setProperty("--t", clair(0.08));
  }

  window.rendre = function (titre, date, corps, lang, style, marge, couleur) {
    window.pret = false;
    var html = document.documentElement;
    html.lang = lang; html.dir = RTL.indexOf(lang) >= 0 ? "rtl" : "ltr";
    document.body.className = "s-" + style;
    teintes(style === "sobre" ? "#000000" : couleur || "#1f3a5f");
    var pg = document.createElement("style");
    pg.textContent = "@page{size:A4;margin:" + marge + "cm}#doc{max-width:" + (21 - 2 * marge) + "cm}";
    document.head.appendChild(pg);
    var md = markdownit({ html: false, linkify: false, typographer: false });
    md.disable("image");
    maths(md); encadres(md);
    var doc = document.getElementById("doc");
    doc.innerHTML = "";
    var t = document.createElement("div"); t.className = "titre";
    var h = document.createElement("h1"); h.innerHTML = md.renderInline(titre); t.appendChild(h);
    if (date) { var p = document.createElement("p"); p.textContent = date; t.appendChild(p); }
    doc.appendChild(t);
    var s = document.createElement("section"); s.className = "corps";
    s.innerHTML = md.render(corps);

    // niveaux ramenés à 1, numérotation et plan
    var hs = Array.from(s.querySelectorAll("h1,h2,h3,h4,h5,h6"));
    var min = Math.min.apply(null, hs.map(function (e) { return +e.tagName[1]; }).concat([6]));
    var c = [0, 0], plan = document.createElement("nav"); plan.className = "plan";
    var tp = document.createElement("h2"); tp.textContent = PLAN[lang] || PLAN.en; plan.appendChild(tp);
    hs.forEach(function (e, i) {
      var n = +e.tagName[1] - min + 1, x = document.createElement("h" + n);
      x.innerHTML = e.innerHTML.replace(/^\s*\d+(\.\d+)*[.)]?\s+/, ""); x.id = "s" + i; e.replaceWith(x);
      if (n > 2) return;
      if (n === 1) { c[0]++; c[1] = 0; } else c[1]++;
      var num = document.createElement("span"); num.className = "num"; num.textContent = n === 1 ? c[0] : c[0] + "." + c[1];
      var a = document.createElement("a"); a.href = "#s" + i; a.className = "n" + n; a.innerHTML = x.innerHTML;
      a.prepend(num.cloneNode(true)); x.prepend(num); plan.appendChild(a);
    });
    if (hs.length) doc.appendChild(plan);
    doc.appendChild(s);

    // Polices chargées une à une : dans une page jamais affichée à l'écran, document.fonts.ready peut ne jamais aboutir.
    window.pret = false;
    var polices = []; document.fonts.forEach(function (f) { polices.push(f.load().catch(function () {})); });
    Promise.all(polices).then(function () {
      // une formule plus large que la page est réduite, jamais coupée
      doc.querySelectorAll(".formule").forEach(function (f) {
        var k = f.querySelector(".katex-html"); if (!k) return;
        k.style.display = "inline-block"; k.style.whiteSpace = "nowrap";
        var r = f.clientWidth / k.getBoundingClientRect().width;
        if (r < 1) f.style.fontSize = Math.max(0.4, r * 0.98) + "em";
      });
    }).then(function () { window.pret = true; });
    return true;
  };
})();
