// YGComic 381 · Folia 前排主题（浮名 / 心象 / 群唱 / 云阶）
//
// 流光（classic）走 16-folia-classic-lyrics.js + 18-particle-lyrics.js 的原渲染链路；
// 这里用同一套 WebView 舞台、歌词数据与封面调色板，独立实现 Folia 的另外四个前排主题：
//   fume     浮名：歌词排成文章版面，镜头逐句推近当前段落，字随旋律浮沉；
//   cadenza  心象：散字如云，新句从朦胧四散处收拢清晰，旧句漂远淡出；
//   cappella 群唱：聊天气泡演唱，左右交替、头像、气泡弹出、逐词点亮；
//   partita  云阶：一行拆成阶梯式 chunk，左右引导线，弹簧横移入场，逐词高亮。
// 视觉语言参考 Folia（chthollyphile/folia-major, AGPL-3.0），DOM/CSS/动画为本项目独立编写。
(function () {
  'use strict';

  var host = window.__liuguangHost;
  if (!host) return;

  var STYLE = (host.fx && host.fx.lyricStyle) || 'classic';
  var SUPPORTED = { fume: 1, cadenza: 1, cappella: 1, partita: 1 };
  var THEME_LABEL = { fume: '浮名', cadenza: '心象', cappella: '群唱', partita: '云阶' };

  // ---------------------------------------------------------------------------
  // 通用工具
  // ---------------------------------------------------------------------------
  function clamp(v, lo, hi) {
    v = Number(v);
    if (!isFinite(v)) v = lo;
    return Math.max(lo, Math.min(hi, v));
  }
  function hashString(s) {
    var h = 2166136261 >>> 0;
    s = String(s || '');
    for (var i = 0; i < s.length; i++) {
      h ^= s.charCodeAt(i);
      h = Math.imul(h, 16777619) >>> 0;
    }
    return h >>> 0;
  }
  function mulberry32(seed) {
    var a = seed >>> 0;
    return function () {
      a = (a + 0x6D2B79F5) >>> 0;
      var t = a;
      t = Math.imul(t ^ (t >>> 15), t | 1);
      t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  }
  function pad2(n) { return (n < 10 ? '0' : '') + n; }
  function formatTime(sec) {
    sec = Math.max(0, Math.floor(Number(sec) || 0));
    return Math.floor(sec / 60) + ':' + pad2(sec % 60);
  }
  function els(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  }
  function splitGraphemes(s) {
    return Array.from ? Array.from(String(s == null ? '' : s)) : String(s == null ? '' : s).split('');
  }
  function parseCssColor(css, fallback) {
    var s = String(css || '').trim();
    var m = /^#([0-9a-f]{3})$/i.exec(s);
    if (m) {
      return { r: parseInt(m[1][0] + m[1][0], 16), g: parseInt(m[1][1] + m[1][1], 16), b: parseInt(m[1][2] + m[1][2], 16) };
    }
    m = /^#([0-9a-f]{6})$/i.exec(s);
    if (m) {
      return { r: parseInt(m[1].slice(0, 2), 16), g: parseInt(m[1].slice(2, 4), 16), b: parseInt(m[1].slice(4, 6), 16) };
    }
    m = /^rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/i.exec(s);
    if (m) return { r: clamp(+m[1], 0, 255), g: clamp(+m[2], 0, 255), b: clamp(+m[3], 0, 255) };
    return parseCssColor(fallback || '#eaf3ff', '#eaf3ff');
  }
  function luminance(c) {
    return (0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b) / 255;
  }
  function rgba(c, a) {
    return 'rgba(' + Math.round(c.r) + ',' + Math.round(c.g) + ',' + Math.round(c.b) + ',' + a + ')';
  }
  function mixColor(a, b, t) {
    return {
      r: Math.round(a.r + (b.r - a.r) * t),
      g: Math.round(a.g + (b.g - a.g) * t),
      b: Math.round(a.b + (b.b - a.b) * t)
    };
  }

  var palette = {
    key: '',
    primary: parseCssColor('#eaf3ff'),
    highlight: parseCssColor('#ffffff'),
    secondary: parseCssColor('#a9d4ff'),
    glow: parseCssColor('#9cffdf')
  };
  function C(name, alpha) { return rgba(palette[name], alpha); }
  function glowRgb() { var c = palette.glow; return Math.round(c.r) + ',' + Math.round(c.g) + ',' + Math.round(c.b); }
  function primaryRgb() { var c = palette.primary; return Math.round(c.r) + ',' + Math.round(c.g) + ',' + Math.round(c.b); }

  function refreshPalette(root) {
    var p = host.stageLyrics && host.stageLyrics.palette ? host.stageLyrics.palette : {};
    var key = [p.primary || '', p.highlight || '', p.secondary || '', p.glowColor || ''].join('|');
    if (key === palette.key) return;
    palette.key = key;
    palette.primary = parseCssColor(p.primary, '#eaf3ff');
    palette.highlight = parseCssColor(p.highlight, '#ffffff');
    palette.secondary = parseCssColor(p.secondary || p.glowColor, '#a9d4ff');
    palette.glow = parseCssColor(p.glowColor || p.secondary, '#9cffdf');
    root.style.setProperty('--ft-primary', p.primary || '#eaf3ff');
    root.style.setProperty('--ft-highlight', p.highlight || '#ffffff');
    root.style.setProperty('--ft-secondary', p.secondary || '#a9d4ff');
    root.style.setProperty('--ft-glow', p.glowColor || '#9cffdf');
    root.style.setProperty('--ft-primary-rgb', primaryRgb());
    root.style.setProperty('--ft-highlight-rgb', Math.round(palette.highlight.r) + ',' + Math.round(palette.highlight.g) + ',' + Math.round(palette.highlight.b));
    root.style.setProperty('--ft-secondary-rgb', Math.round(palette.secondary.r) + ',' + Math.round(palette.secondary.g) + ',' + Math.round(palette.secondary.b));
    root.style.setProperty('--ft-glow-rgb', glowRgb());
    var bubbleBg = mixColor(palette.highlight, palette.glow, 0.55);
    root.style.setProperty('--ft-bubble-ink', luminance(bubbleBg) > 0.52 ? '#071018' : '#f4f8ff');
    root.style.setProperty('--ft-ink', luminance(palette.primary) > 0.55 ? '#071018' : '#f4f8ff');
  }

  // ---------------------------------------------------------------------------
  // 歌词行 / 词 / 时间
  // ---------------------------------------------------------------------------
  // 与 16-folia-classic-lyrics.js 对齐：LRC 的下一行时间常常包含整段间奏，
  // 直接铺开会把一句歌拖成慢动作。超过正常吐字时长时按实测速度收束。
  var SUNG_SEC_PER_CHAR = 0.34;
  var SUNG_SEC_PER_LATIN = 0.35;
  var SUNG_TAIL_SEC = 0.9;
  var PUNCT_TIMING_RE = /[，。！？、：；"'）】》」』.,!?;:)]/;
  function sungSpanSeconds(text) {
    var raw = String(text || '');
    var weight = 0;
    for (var i = 0; i < raw.length; i++) {
      var ch = raw.charAt(i);
      if (/[\u3400-\u9fff\u3040-\u30ff\uac00-\ud7af]/.test(ch)) weight += 1;
      else if (/[A-Za-z0-9]/.test(ch)) weight += SUNG_SEC_PER_LATIN;
    }
    return weight > 0 ? weight * SUNG_SEC_PER_CHAR + SUNG_TAIL_SEC : 0;
  }
  function isSustainedVocalLine(text) {
    return /[~\uFF5E\u2026]|\.{3,}|[\u2014\u2015-]{3,}/.test(String(text || ''));
  }
  function lineEndFor(line, nextLine) {
    var start = Math.max(0, Number(line && line.t) || 0);
    var nextT = nextLine && Number(nextLine.t) > start ? Number(nextLine.t) : 0;
    var duration = nextT
      ? nextT - start
      : Math.max(0.6, Number(line && line.duration) || 5);
    var words = line && Array.isArray(line.words) ? line.words : null;
    var hasWords = !!(words && words.length);
    var sung = sungSpanSeconds(line && line.text);
    if (!hasWords && nextT && sung > 0 && !isSustainedVocalLine(line && line.text) && duration > sung + 0.3) {
      duration = sung;
    }
    var end = start + Math.max(0.5, Math.min(duration, 12));
    if (hasWords) {
      for (var i = 0; i < words.length; i++) {
        var wordEnd = Number(words[i] && words[i].t) + Math.max(0, Number(words[i] && words[i].d) || 0.24);
        if (isFinite(wordEnd)) end = Math.max(end, wordEnd);
      }
    }
    return end;
  }

  // 按字权重铺开（汉字 1、拉丁词 1+长度*0.15、标点 0），与 16 号原版流光的逐字节奏一致。
  function spreadWordTimes(parts, start, end) {
    var tokens = [];
    var i, g;
    for (i = 0; i < parts.length; i++) {
      var graphemes = splitGraphemes(parts[i]);
      for (g = 0; g < graphemes.length; g++) {
        var ch = graphemes[g];
        if (/\s/.test(ch)) continue;
        if (/[A-Za-z0-9]/.test(ch)) {
          var run = ch;
          while (g + 1 < graphemes.length && /[A-Za-z0-9]/.test(graphemes[g + 1])) run += graphemes[++g];
          tokens.push({ w: i, weight: 1 + run.length * 0.15 });
        } else if (PUNCT_TIMING_RE.test(ch)) {
          tokens.push({ w: i, weight: 0 });
        } else {
          tokens.push({ w: i, weight: 1 });
        }
      }
    }
    var span = Math.max(0.1, end - start);
    var out = [];
    if (!tokens.length) {
      for (i = 0; i < parts.length; i++) out.push({ text: parts[i], t: start, end: start + 0.05, dur: 0.05 });
      return out;
    }
    var total = 0;
    for (i = 0; i < tokens.length; i++) total += tokens[i].weight;
    if (total <= 0) total = 1;
    var perWeight = span * 0.9 / total;
    var cursor = start;
    var firstAt = [];
    var lastAt = [];
    for (i = 0; i < tokens.length; i++) {
      var tok = tokens[i];
      var rawDur = tok.weight > 0 ? tok.weight * perWeight : 0;
      var dur = Math.max(rawDur, 0.05);
      if (firstAt[tok.w] == null) firstAt[tok.w] = cursor;
      lastAt[tok.w] = cursor + dur;
      cursor += tok.weight > 0 ? rawDur : 0.05;
    }
    var lastEnd = 0;
    for (i = 0; i < parts.length; i++) if (lastAt[i] != null && lastAt[i] > lastEnd) lastEnd = lastAt[i];
    var scale = lastEnd > end ? span / Math.max(0.1, lastEnd - start) : 1;
    for (i = 0; i < parts.length; i++) {
      var t0 = firstAt[i] == null ? start : start + (firstAt[i] - start) * scale;
      var t1 = lastAt[i] == null ? t0 + 0.05 : start + (lastAt[i] - start) * scale;
      if (!(t1 > t0 + 0.05)) t1 = t0 + 0.05;
      out.push({ text: parts[i], t: t0, end: t1, dur: Math.max(0.08, t1 - t0) });
    }
    return out;
  }

  function getWords(line, nextLine) {
    if (!line) return [];
    var text = String(line.text || '').trim().replace(/\s+/g, ' ');
    if (!text) return [];
    var start = Math.max(0, Number(line.t) || 0);
    var end = lineEndFor(line, nextLine);
    var raw = Array.isArray(line.words) ? line.words.filter(function (w) { return w && String(w.text || '').trim(); }) : [];
    var out = [];
    if (raw.length) {
      for (var i = 0; i < raw.length; i++) {
        var w = raw[i];
        var wt = Math.max(start, isFinite(Number(w.t)) ? Number(w.t) : start);
        var nextWord = raw[i + 1];
        var nextStart = nextWord && Number(nextWord.t) > wt ? Number(nextWord.t) : 0;
        var wd = Number(w.d) > 0 ? Number(w.d) : (nextStart ? nextStart - wt : 0);
        if (!(wd > 0)) wd = 0.24;
        wd = Math.max(0.08, wd);
        out.push({ text: String(w.text), t: wt, end: wt + wd, dur: wd });
      }
      // 有些歌词源给了 words 但所有 t 都一样：按行时长重新铺开，避免整句同亮。
      var minStart = Infinity, maxStart = -Infinity;
      for (i = 0; i < out.length; i++) {
        minStart = Math.min(minStart, out[i].t);
        maxStart = Math.max(maxStart, out[i].t);
      }
      if (out.length > 1 && maxStart - minStart < 0.05) {
        var spreadRaw = spreadWordTimes(out.map(function (u) { return u.text.trim(); }), start, end);
        for (i = 0; i < out.length; i++) {
          out[i].t = spreadRaw[i].t;
          out[i].end = spreadRaw[i].end;
          out[i].dur = spreadRaw[i].dur;
        }
      }
    } else {
      var parts = [];
      if (window.cjkWordSegmenter && typeof window.cjkWordSegmenter.splitWords === 'function') {
        try { parts = window.cjkWordSegmenter.splitWords(text) || []; } catch (_) { parts = []; }
      }
      if (!parts.length) {
        var toks = text.split(' ');
        if (toks.length > 1) parts = toks;
        else {
          var cs = splitGraphemes(text);
          for (var k = 0; k < cs.length; k += 2) parts.push(cs.slice(k, k + 2).join(''));
        }
      }
      var clean = parts.map(function (p) { return typeof p === 'string' ? p : String(p && p.text || ''); }).filter(function (p) { return p.replace(/\s/g, '').length > 0; });
      if (!clean.length) clean = [text];
      out = spreadWordTimes(clean, start, end);
    }
    for (var j = 0; j < out.length; j++) {
      out[j].index = j;
      out[j].chars = splitGraphemes(out[j].text);
      if (!(out[j].end > out[j].t + 0.05)) out[j].end = out[j].t + 0.3;
    }
    return out;
  }

  function pickAccentWord(words) {
    var best = null, bestLen = -1;
    for (var i = 0; i < words.length; i++) {
      var len = words[i].text.replace(/\s/g, '').length;
      if (len > bestLen) { bestLen = len; best = words[i]; }
    }
    return bestLen >= 2 ? best : null;
  }

  function stateForWord(word, now) {
    if (now < word.t) return 'unsung';
    if (now >= word.end) return 'sung';
    return 'active';
  }
  function localForWord(word, now) {
    return clamp((now - word.t) / Math.max(0.12, word.end - word.t), 0, 1);
  }

  function buildWordSpans(words, wordCls, charCls, accentWord) {
    var frag = document.createDocumentFragment();
    var entries = [];
    for (var i = 0; i < words.length; i++) {
      var w = words[i];
      var ws = els('span', wordCls + ' unsung' + (w === accentWord ? ' accent' : ''));
      var chars = [];
      var len = Math.max(1, w.chars.length);
      for (var c = 0; c < w.chars.length; c++) {
        var ch = w.chars[c];
        var sp = els('span', charCls, ch);
        if (ch === ' ') sp.style.whiteSpace = 'pre';
        ws.appendChild(sp);
        chars.push({ el: sp, frac: (c + 1) / len, space: ch === ' ' });
      }
      frag.appendChild(ws);
      entries.push({ word: w, el: ws, chars: chars, globalIndex: i, accent: w === accentWord });
    }
    return { frag: frag, entries: entries };
  }

  function paintChars(entry, local) {
    for (var i = 0; i < entry.chars.length; i++) {
      var c = entry.chars[i];
      if (c.space) continue;
      var on = c.frac <= local + 0.001;
      if (on) c.el.classList.add('on'); else c.el.classList.remove('on');
    }
  }

  function setWordState(entry, st) {
    var cl = entry.el.classList;
    if (st === 'active') { cl.add('active'); cl.remove('sung'); cl.remove('unsung'); }
    else if (st === 'sung') { cl.add('sung'); cl.remove('active'); cl.remove('unsung'); }
    else { cl.add('unsung'); cl.remove('active'); cl.remove('sung'); }
  }

  function findActiveIndex(lines, now, lead) {
    lead = Number(lead) || 0;
    var idx = -1;
    for (var i = 0; i < lines.length; i++) {
      var t = Number(lines[i] && lines[i].t) || 0;
      if (t <= now + lead) idx = i; else break;
    }
    while (idx >= 0 && !String(lines[idx] && lines[idx].text || '').trim()) idx -= 1;
    return idx;
  }

  function setTranslation(el, line) {
    var txt = line && (line.translation || '') || '';
    if (el.textContent !== txt) el.textContent = txt;
    el.style.opacity = txt ? '.66' : '0';
  }

  // ===========================================================================
  // 浮名 Fume
  // ===========================================================================
  function createFume(root) {
    var world, translationEl, blocks = [], byIndex = {};
    var activeBlock = null, activeWords = [], activeWordIndex = -1;
    var lastIdx = -2, focused = false;
    var width = 0, height = 0;

    function mount() {
      root.innerHTML =
        '<div class="ft-scene ft-fume">' +
          '<div class="fume-backdrop">' +
            '<div class="fume-grid"></div>' +
            '<div class="fume-shape fume-shape-a"></div>' +
            '<div class="fume-shape fume-shape-b"></div>' +
            '<div class="fume-ring"></div>' +
            '<div class="fume-slash"></div>' +
          '</div>' +
          '<div class="fume-masthead"><span>FOLIA · FUME</span><span>浮名 / 文章歌词</span></div>' +
          '<div class="fume-world"></div>' +
          '<div class="fume-vignette"></div>' +
          '<div class="ft-translation"></div>' +
        '</div>';
      world = root.querySelector('.fume-world');
      translationEl = root.querySelector('.ft-translation');
      blocks = [];
      byIndex = {};
      activeBlock = null;
      activeWords = [];
      activeWordIndex = -1;
      lastIdx = -2;
      focused = false;
    }

    function resetBlockWords(block) {
      if (!block) return;
      for (var i = 0; i < block.words.length; i++) {
        var ent = block.words[i];
        setWordState(ent, 'unsung');
        paintChars(ent, 0);
        ent.el.style.transform = '';
      }
    }

    function rebuild(lines, info) {
      width = info.w;
      height = info.h;
      world.innerHTML = '';
      blocks = [];
      byIndex = {};
      activeBlock = null;
      activeWords = [];
      lastIdx = -2;
      focused = false;
      var wide = width > height;
      var bodyFp = clamp(width * (wide ? 0.032 : 0.052), 16, wide ? 28 : 24);
      var heroFp = clamp(width * (wide ? 0.06 : 0.094), 28, 44);
      var gap = Math.min(width, height) * 0.075;
      var y = gap * 0.55;
      var order = 0;
      for (var i = 0; i < lines.length; i++) {
        var line = lines[i];
        var text = String(line && line.text || '').trim().replace(/\s+/g, ' ');
        if (!text) continue;
        var words = getWords(line, lines[i + 1]);
        if (!words.length) continue;
        var chars = splitGraphemes(text.replace(/\s/g, ''));
        var count = chars.length;
        var isHero = count >= 4 && ((order % 3 === 0) || count >= 8);
        var fp = isHero ? heroFp : bodyFp;
        var bw = isHero ? width * 0.78 : (count <= 5 ? width * 0.5 : width * 0.62);
        var adv = 0;
        for (var c = 0; c < chars.length; c++) {
          var ch = chars[c];
          adv += /[\x00-\xff]/.test(ch) ? fp * 0.6 : fp * 1.0;
        }
        var maxTextW = Math.max(40, bw - 24);
        var estLines = Math.max(1, Math.ceil(adv / maxTextW));
        var blockH = estLines * fp * 1.3 + 36;
        var rnd = mulberry32(hashString(text) ^ (order * 7919));
        var align = isHero
          ? 0.5 + (rnd() - 0.5) * 0.14
          : (order % 2 === 0 ? 0.27 : 0.73) + (rnd() - 0.5) * 0.07;
        var cx = width * align;
        var x = cx - bw / 2;
        var el = els('div', 'fume-block ' + (isHero ? 'fume-block-hero' : 'fume-block-body'));
        el.style.left = x.toFixed(1) + 'px';
        el.style.top = y.toFixed(1) + 'px';
        el.style.width = bw.toFixed(1) + 'px';
        var meta = els('div', 'fume-block-meta');
        meta.appendChild(els('span', null, 'NO. ' + pad2(order + 1)));
        meta.appendChild(els('span', null, isHero ? 'HERO · 浮名' : 'FOLIA · FUME'));
        el.appendChild(meta);
        var textEl = els('div', 'fume-text');
        textEl.style.fontSize = fp.toFixed(1) + 'px';
        var accentWord = pickAccentWord(words);
        var built = buildWordSpans(words, 'fume-word', 'fume-char', accentWord);
        textEl.appendChild(built.frag);
        el.appendChild(textEl);
        world.appendChild(el);
        var block = {
          lineIndex: i,
          line: line,
          order: order,
          el: el,
          words: built.entries,
          accentWord: accentWord,
          cx: cx,
          cy: y + blockH / 2,
          width: bw,
          height: blockH,
          hero: isHero
        };
        blocks.push(block);
        byIndex[i] = block;
        y += blockH + gap;
        order += 1;
      }
      focusBlock(blocks[0] || null, true);
      activeBlock = null;
      setTranslation(translationEl, null);
    }

    function focusBlock(block, immediate) {
      if (!block) {
        world.style.transform = 'translate(' + (width * 0.5) + 'px,' + (height * 0.45) + 'px)';
        return;
      }
      var wide = width > height;
      var scale = block.hero ? (wide ? 1.0 : 1.06) : (wide ? 1.26 : 1.42);
      var tx = width * 0.5 - block.cx * scale;
      var ty = height * 0.45 - block.cy * scale;
      var tf = 'translate(' + tx.toFixed(2) + 'px,' + ty.toFixed(2) + 'px) scale(' + scale.toFixed(3) + ')';
      if (immediate) {
        world.style.transition = 'none';
        world.style.transform = tf;
        void world.offsetWidth;
        world.style.transition = '';
      } else {
        world.style.transform = tf;
      }
      for (var i = 0; i < blocks.length; i++) {
        var b = blocks[i];
        b.el.classList.toggle('is-active', b === block);
        b.el.classList.toggle('is-near', b !== block && Math.abs(b.order - block.order) <= 1);
      }
    }

    function update(ctx) {
      if (ctx.idx !== lastIdx) {
        var prevBlock = activeBlock;
        lastIdx = ctx.idx;
        activeBlock = ctx.idx >= 0 ? byIndex[ctx.idx] : null;
        if (activeBlock) {
          if (activeBlock !== prevBlock) resetBlockWords(activeBlock);
          activeWords = activeBlock.words;
          activeWordIndex = -1;
          focusBlock(activeBlock, !focused);
          focused = true;
        }
        setTranslation(translationEl, activeBlock ? ctx.line : null);
      }
      if (!activeBlock) return;
      var now = ctx.now, clock = ctx.clock;
      var active = -1;
      for (var i = 0; i < activeWords.length; i++) {
        var ent = activeWords[i];
        var w = ent.word;
        var st = stateForWord(w, now);
        setWordState(ent, st);
        if (st === 'active') {
          active = i;
          var local = localForWord(w, now);
          paintChars(ent, local);
          ent.el.style.transform = 'translateY(' + (-1.0 + Math.sin(clock * 2.15 + i * 1.1) * 1.25).toFixed(2) + 'px) scale(1.045)';
        } else if (st === 'sung') {
          paintChars(ent, 1);
          ent.el.style.transform = 'translateY(' + (Math.sin(clock * 0.85 + i * 1.3) * 1.5).toFixed(2) + 'px)';
        } else {
          paintChars(ent, 0);
          ent.el.style.transform = '';
        }
      }
      activeWordIndex = active;
    }

    function debug() {
      return {
        style: 'fume',
        label: THEME_LABEL.fume,
        lineIndex: lastIdx,
        text: activeBlock ? String(activeBlock.line.text || '') : '',
        blocks: blocks.length,
        activeWord: activeWordIndex,
        hero: activeBlock ? activeBlock.hero : false
      };
    }

    mount();
    return { mount: mount, rebuild: rebuild, update: update, debug: debug };
  }

  // ===========================================================================
  // 心象 Cadenza
  // ===========================================================================
  function createCadenza(root) {
    var cloudEl, translationEl;
    var currentEl = null, units = [], leaving = [];
    var lastIdx = -2, enterClock = 0, activeWordIndex = -1, currentWords = [], currentText = '';
    var width = 0, height = 0;

    function mount() {
      var marks = '';
      for (var i = 1; i <= 5; i++) marks += '<span class="cd-mark m' + i + '">' + (i % 2 ? '+' : '×') + '</span>';
      var dots = '';
      var dotPos = [[18, 28], [79, 34], [26, 70], [69, 72], [88, 55], [11, 48], [57, 18], [42, 82], [91, 82], [6, 66]];
      for (var d = 0; d < dotPos.length; d++) {
        dots += '<span class="cd-dot" style="left:' + dotPos[d][0] + 'vw;top:' + dotPos[d][1] + 'vh;animation-delay:-' + (d * 0.9) + 's"></span>';
      }
      root.innerHTML =
        '<div class="ft-scene ft-cadenza">' +
          '<div class="cd-bg">' +
            '<span class="cd-blob cd-blob-a"></span>' +
            '<span class="cd-blob cd-blob-b"></span>' +
            '<span class="cd-ring"></span>' + marks + dots +
          '</div>' +
          '<div class="cd-eyebrow">FOLIA · CADENZA · 心象</div>' +
          '<div class="cd-cloud"></div>' +
          '<div class="ft-translation"></div>' +
        '</div>';
      cloudEl = root.querySelector('.cd-cloud');
      translationEl = root.querySelector('.ft-translation');
      currentEl = null;
      units = [];
      leaving = [];
      lastIdx = -2;
      activeWordIndex = -1;
      currentWords = [];
    }

    function rebuild(lines, info) {
      width = info.w;
      height = info.h;
      cloudEl.innerHTML = '';
      currentEl = null;
      units = [];
      leaving = [];
      lastIdx = -2;
      currentText = '';
      activeWordIndex = -1;
      currentWords = [];
      setTranslation(translationEl, null);
    }

    function clearOldLeaving() {
      for (var i = 0; i < leaving.length; i++) {
        if (leaving[i].el && leaving[i].el.parentNode) leaving[i].el.parentNode.removeChild(leaving[i].el);
      }
      leaving = [];
    }

    function buildLine(line, nextLine, idx, clock) {
      if (currentEl) {
        clearOldLeaving();
        currentEl.classList.add('cd-line', 'cd-leaving');
        currentEl.style.left = '50%';
        currentEl.style.top = '43%';
        leaving.push({ el: currentEl, until: clock + 1.25 });
      }
      var words = getWords(line, nextLine);
      if (!words.length) { currentEl = null; units = []; currentText = ''; return; }
      currentWords = words;
      currentText = String(line.text || '');
      var accent = pickAccentWord(words);
      var rawUnits = [];
      for (var wi = 0; wi < words.length; wi++) {
        var w = words[wi];
        var isAsciiWord = /^[\x00-\x7F\s]+$/.test(w.text) && w.text.replace(/\s/g, '').length > 1;
        if (isAsciiWord) {
          rawUnits.push({ text: w.text, wi: wi, frac0: 0, frac1: 1, word: w });
        } else {
          var len = Math.max(1, w.chars.length);
          for (var ci = 0; ci < w.chars.length; ci++) {
            if (w.chars[ci] === ' ') continue;
            rawUnits.push({ text: w.chars[ci], wi: wi, frac0: ci / len, frac1: (ci + 1) / len, word: w });
          }
        }
      }
      if (!rawUnits.length) { currentEl = null; units = []; return; }
      var M = rawUnits.length;
      var wide = width > height;
      var fp = wide ? clamp(Math.min(width * 0.052, height * 0.1), 24, 40) : clamp(width * 0.086, 25, 40);
      if (M > 11) fp *= 0.86;
      else if (M <= 4) fp *= 1.12;
      var cols = M <= 5 ? Math.min(M, 3) : (M <= 8 ? 4 : 5);
      var rows = Math.max(1, Math.ceil(M / cols));
      var spacingX = Math.min(fp * 2.05, width * 0.76 / Math.max(1, cols - 1));
      var spacingY = fp * 2.15;
      var seed = hashString(String(line.text || '') + '|' + idx) & 0xffffff;
      var rnd = mulberry32(seed || 1);
      var lineEl = els('div', 'cd-line cd-current');
      cloudEl.appendChild(lineEl);
      var builtUnits = [];
      for (var j = 0; j < M; j++) {
        var u = rawUnits[j];
        var row = Math.floor(j / cols);
        var col = j % cols;
        var inRow = Math.min(cols, M - row * cols);
        var x = (col - (inRow - 1) / 2) * spacingX;
        x += (row % 2 ? 1 : -1) * fp * 0.62 + (rnd() - 0.5) * fp * 1.0;
        var yPos = (row - (rows - 1) / 2) * spacingY;
        yPos += Math.sin(j * 1.73 + seed * 0.013) * height * 0.038 + (rnd() - 0.5) * fp * 1.25;
        var rot = (rnd() - 0.5) * 34;
        var isHero = accent && u.word === accent;
        var scale = (isHero ? 1.27 : 1.0) * (0.9 + rnd() * 0.22);
        var ang = Math.atan2(yPos + 1, x + 0.001) + (rnd() - 0.5) * 1.15;
        var dist = fp * (1.8 + rnd() * 2.6);
        var sx = Math.cos(ang) * dist;
        var sy = Math.sin(ang) * dist * 0.82 + (yPos >= 0 ? fp * 0.5 : -fp * 0.5);
        var el = els('span', 'cd-char', u.text);
        el.style.fontSize = fp.toFixed(1) + 'px';
        el.style.transform = 'translate(-50%,-50%) translate(' + sx.toFixed(1) + 'px,' + sy.toFixed(1) + 'px) rotate(' + (rot + 35).toFixed(1) + 'deg) scale(' + (scale * 0.55).toFixed(3) + ')';
        el.style.opacity = '0';
        el.style.filter = 'blur(10px)';
        lineEl.appendChild(el);
        builtUnits.push({
          text: u.text, wi: u.wi, frac0: u.frac0, frac1: u.frac1, word: u.word,
          el: el, x: x, y: yPos, rot: rot, scale: scale, sx: sx, sy: sy,
          initRot: rot + 35, initScale: scale * 0.55,
          delay: j * 0.034 + rnd() * 0.035, seed: rnd(),
          hero: !!isHero
        });
      }
      currentEl = lineEl;
      units = builtUnits;
      enterClock = clock;
      activeWordIndex = -1;
      setTranslation(translationEl, line);
    }

    function update(ctx) {
      if (ctx.idx !== lastIdx) {
        lastIdx = ctx.idx;
        if (ctx.idx >= 0) buildLine(ctx.line, ctx.lines[ctx.idx + 1], ctx.idx, ctx.clock);
        else {
          if (currentEl) {
            clearOldLeaving();
            currentEl.classList.add('cd-leaving');
            leaving.push({ el: currentEl, until: ctx.clock + 1.25 });
            currentEl = null;
          }
          units = [];
          currentWords = [];
          setTranslation(translationEl, null);
        }
      }
      // 清理已离场的旧句
      for (var li = leaving.length - 1; li >= 0; li--) {
        if (leaving[li].until <= ctx.clock) {
          if (leaving[li].el && leaving[li].el.parentNode) leaving[li].el.parentNode.removeChild(leaving[li].el);
          leaving.splice(li, 1);
        }
      }
      if (!currentEl || !units.length) return;
      var since = ctx.clock - enterClock;
      var now = ctx.now, clock = ctx.clock;
      var active = -1;
      for (var i = 0; i < units.length; i++) {
        var u = units[i];
        var st = stateForWord(u.word, now);
        if (st === 'active') active = u.wi;
        var e = clamp((since - u.delay) / 0.78, 0, 1);
        var ease = 1 - Math.pow(1 - e, 3);
        var fx = Math.sin(clock * (0.32 + u.seed * 0.25) + u.seed * 9.0) * 3.6 * ease;
        var fy = Math.cos(clock * (0.36 + u.seed * 0.3) + u.seed * 13.0) * 4.6 * ease;
        var dx = u.x + u.sx * (1 - ease) + fx;
        var dy = u.y + u.sy * (1 - ease) + fy;
        var rot = u.initRot + (u.rot - u.initRot) * ease + Math.sin(clock * 0.45 + u.seed * 7.0) * 1.2 * ease;
        var sc = u.initScale + (u.scale - u.initScale) * ease;
        if (st === 'active') sc *= 1.06;
        else if (st === 'sung') sc *= 1.015;
        u.el.style.transform = 'translate(-50%,-50%) translate(' + dx.toFixed(2) + 'px,' + dy.toFixed(2) + 'px) rotate(' + rot.toFixed(2) + 'deg) scale(' + sc.toFixed(3) + ')';
        var blur = (1 - ease) * 10 + (st === 'unsung' ? 0.9 : 0) + (st === 'sung' ? 0.25 : 0);
        u.el.style.filter = blur > 0.15 ? 'blur(' + blur.toFixed(2) + 'px)' : 'none';
        var alpha = ease * (st === 'unsung' ? 0.46 : (st === 'active' ? 1 : 0.9));
        if (st === 'active') {
          var local = localForWord(u.word, now);
          if (local + 0.001 < u.frac0) alpha *= 0.55;
        }
        u.el.style.opacity = alpha.toFixed(3);
        if (st === 'unsung') {
          u.el.style.color = C('primary', 1);
          u.el.style.textShadow = 'none';
          u.el.style.fontWeight = '700';
        } else if (st === 'active') {
          u.el.style.color = C('highlight', 1);
          u.el.style.textShadow = '0 0 20px rgba(' + glowRgb() + ',.8), 0 0 44px rgba(' + glowRgb() + ',.38)';
          u.el.style.fontWeight = '800';
        } else {
          u.el.style.color = C('highlight', 0.92);
          u.el.style.textShadow = '0 0 10px rgba(' + glowRgb() + ',.24)';
          u.el.style.fontWeight = '700';
        }
      }
      activeWordIndex = active;
    }

    function debug() {
      return {
        style: 'cadenza',
        label: THEME_LABEL.cadenza,
        lineIndex: lastIdx,
        text: currentEl ? currentText : '',
        units: units.length,
        activeWord: activeWordIndex,
        leaving: leaving.length
      };
    }

    mount();
    return { mount: mount, rebuild: rebuild, update: update, debug: debug };
  }

  // ===========================================================================
  // 群唱 Cappella
  // ===========================================================================
  function createCappella(root) {
    var stackEl, headerEl, headerTitleEl;
    var activeRow = null, lastIdx = -2, rowsBuilt = 0, activeWordIndex = -1;
    var width = 0, height = 0, lastTitleText = '';

    function mount() {
      root.innerHTML =
        '<div class="ft-scene ft-cappella">' +
          '<div class="cap-bg"><span class="cap-glow-a"></span><span class="cap-glow-b"></span></div>' +
          '<div class="cap-header"><div class="cap-header-pill"><span class="cap-live-dot"></span><span class="cap-head-text">群唱</span></div></div>' +
          '<div class="cap-stack"></div>' +
        '</div>';
      stackEl = root.querySelector('.cap-stack');
      headerEl = root.querySelector('.cap-head-text');
      headerTitleEl = null;
      activeRow = null;
      lastIdx = -2;
      lastTitleText = '';
    }

    function rebuild(lines, info) {
      width = info.w;
      height = info.h;
      stackEl.innerHTML = '';
      activeRow = null;
      lastIdx = -2;
      rowsBuilt = 0;
      activeWordIndex = -1;
    }

    function updateHeader() {
      var st = host.state || {};
      var title = String(st.trackTitle || '').trim();
      var artist = String(st.trackArtist || '').trim();
      var txt = '群唱' + (title ? ' · ' + title : '');
      if (txt !== lastTitleText) {
        lastTitleText = txt;
        if (headerEl) headerEl.textContent = txt;
        var sysTitle = root.querySelector('.cap-sys strong');
        if (sysTitle) sysTitle.textContent = '「' + (title || '正在播放') + '」';
        var sysSub = root.querySelector('.cap-sys span');
        if (sysSub) sysSub.textContent = artist || 'FOLIA · 群唱';
      }
    }

    function addTitleRow(title, artist) {
      var sys = els('div', 'cap-sys');
      sys.appendChild(els('strong', null, '「' + (title || '正在播放') + '」'));
      sys.appendChild(els('span', null, artist || 'FOLIA · 群唱'));
      stackEl.appendChild(sys);
      return sys;
    }

    function buildRow(lines, i, active, maxRows) {
      var line = lines[i];
      var words = getWords(line, lines[i + 1]);
      if (!words.length) return null;
      var side = i % 2 === 0 ? 'right' : 'left';
      var row = els('div', 'cap-row cap-' + side);
      if (active) row.className += ' is-active cap-enter';
      else if (i === lastIdx - 1) row.className += ' is-prev';
      else row.className += ' is-past';
      var avatar = els('div', 'cap-avatar', side === 'right' ? '♬' : (i % 3 === 0 ? '♪' : (i % 3 === 1 ? '♫' : '♩')));
      var wrap = els('div', 'cap-wrap');
      wrap.appendChild(els('div', 'cap-ts', formatTime(line.t)));
      var bubble = els('div', 'cap-bubble');
      var textEl = els('div', 'cap-text');
      var accent = pickAccentWord(words);
      var built = buildWordSpans(words, 'cap-word', 'cap-ch', accent);
      textEl.appendChild(built.frag);
      bubble.appendChild(textEl);
      if (active && line.translation) {
        bubble.appendChild(els('div', 'cap-translation', line.translation));
      }
      wrap.appendChild(bubble);
      row.appendChild(avatar);
      row.appendChild(wrap);
      stackEl.appendChild(row);
      if (!active) {
        // 已唱过的消息直接按“唱完”状态绘制。
        for (var w = 0; w < built.entries.length; w++) {
          setWordState(built.entries[w], 'sung');
          paintChars(built.entries[w], 1);
        }
      }
      return { row: row, bubble: bubble, entries: built.entries, line: line, idx: i, side: side, words: words };
    }

    function onLineChanged(ctx) {
      stackEl.innerHTML = '';
      rowsBuilt = 0;
      activeRow = null;
      activeWordIndex = -1;
      var st = host.state || {};
      var title = String(st.trackTitle || '').trim();
      var artist = String(st.trackArtist || '').trim();
      lastTitleText = '';
      addTitleRow(title, artist);
      if (ctx.idx < 0) {
        var wait = els('div', 'cap-row cap-left is-past');
        var bubble = els('div', 'cap-bubble');
        bubble.appendChild(els('div', 'cap-text', '♪ ……'));
        var wrap = els('div', 'cap-wrap');
        wrap.appendChild(bubble);
        wait.appendChild(els('div', 'cap-avatar', '♪'));
        wait.appendChild(wrap);
        stackEl.appendChild(wait);
        rowsBuilt = 1;
        return;
      }
      var maxRows = height < 520 ? 3 : 5;
      var lines = ctx.lines;
      var start = Math.max(0, ctx.idx - maxRows + 1);
      var built = [];
      for (var i = start; i <= ctx.idx; i++) {
        if (!String(lines[i] && lines[i].text || '').trim()) continue;
        var r = buildRow(lines, i, i === ctx.idx, maxRows);
        if (r) built.push(r);
      }
      rowsBuilt = built.length;
      var last = built.length ? built[built.length - 1] : null;
      activeRow = last && last.idx === ctx.idx ? last : null;
      // 之前只放得下 maxRows，如果超出高度，CSS overflow 隐藏最上面的并加遮罩。
    }

    function update(ctx) {
      updateHeader();
      if (ctx.idx !== lastIdx) {
        lastIdx = ctx.idx;
        onLineChanged(ctx);
        updateHeader();
      }
      if (!activeRow) return;
      var now = ctx.now, active = -1;
      for (var i = 0; i < activeRow.entries.length; i++) {
        var ent = activeRow.entries[i];
        var wd = ent.word;
        var st = stateForWord(wd, now);
        setWordState(ent, st);
        if (st === 'active') {
          active = i;
          paintChars(ent, localForWord(wd, now));
        } else if (st === 'sung') {
          paintChars(ent, 1);
        } else {
          paintChars(ent, 0);
        }
      }
      activeWordIndex = active;
    }

    function debug() {
      return {
        style: 'cappella',
        label: THEME_LABEL.cappella,
        lineIndex: lastIdx,
        text: activeRow ? String(activeRow.line.text || '') : '',
        rows: rowsBuilt,
        side: activeRow ? activeRow.side : '',
        activeWord: activeWordIndex,
        bubbles: stackEl ? stackEl.querySelectorAll('.cap-bubble').length : 0
      };
    }

    mount();
    return { mount: mount, rebuild: rebuild, update: update, debug: debug };
  }

  // ===========================================================================
  // 云阶 Partita
  // ===========================================================================
  function createPartita(root) {
    var stageEl, translationEl;
    var currentEl = null, ghostEl = null;
    var chunks = [], wordEntries = [];
    var lastIdx = -2, enterClock = 0, activeWordIndex = -1, currentText = '';
    var width = 0, height = 0;

    function mount() {
      root.innerHTML =
        '<div class="ft-scene ft-partita">' +
          '<div class="pt-bg">' +
            '<span class="pt-arc"></span><span class="pt-arc pt-arc-b"></span>' +
            '<span class="pt-mark m1">+</span><span class="pt-mark m2">×</span><span class="pt-mark m3">+</span>' +
          '</div>' +
          '<div class="pt-spine"></div>' +
          '<div class="pt-eyebrow">FOLIA · PARTITA · 云阶</div>' +
          '<div class="pt-stage"></div>' +
          '<div class="ft-translation"></div>' +
        '</div>';
      stageEl = root.querySelector('.pt-stage');
      translationEl = root.querySelector('.ft-translation');
      currentEl = null;
      ghostEl = null;
      chunks = [];
      wordEntries = [];
      lastIdx = -2;
    }

    function rebuild(lines, info) {
      width = info.w;
      height = info.h;
      stageEl.innerHTML = '';
      currentEl = null;
      ghostEl = null;
      chunks = [];
      wordEntries = [];
      lastIdx = -2;
      setTranslation(translationEl, null);
    }

    function splitChunks(words, n) {
      if (n <= 1 || words.length <= 1) return [words];
      var counts = words.map(function (w) { return Math.max(1, w.chars.length); });
      var total = counts.reduce(function (a, b) { return a + b; }, 0);
      var groups = [];
      var cur = [];
      var acc = 0;
      var targetIdx = 1;
      for (var i = 0; i < words.length; i++) {
        cur.push(words[i]);
        acc += counts[i];
        if (targetIdx < n && acc >= total * (targetIdx / n) - 0.001) {
          groups.push(cur);
          cur = [];
          targetIdx += 1;
        }
      }
      if (cur.length) groups.push(cur);
      // 合并多余分组（极端长度分布时）并丢弃空组。
      while (groups.length > n) {
        var last = groups.pop();
        groups[groups.length - 1] = groups[groups.length - 1].concat(last);
      }
      return groups.filter(function (g) { return g.length > 0; });
    }

    function ghostifyCurrent() {
      if (!currentEl) return;
      if (ghostEl && ghostEl.parentNode) ghostEl.parentNode.removeChild(ghostEl);
      currentEl.classList.remove('pt-current');
      currentEl.classList.add('pt-ghost');
      for (var i = 0; i < wordEntries.length; i++) {
        var el = wordEntries[i].el;
        el.style.textShadow = 'none';
        el.style.color = C('highlight', 0.85);
      }
      ghostEl = currentEl;
      currentEl = null;
    }

    function buildLine(line, nextLine, idx, clock) {
      ghostifyCurrent();
      var words = getWords(line, nextLine);
      if (!words.length) {
        chunks = [];
        wordEntries = [];
        currentText = '';
        setTranslation(translationEl, null);
        return;
      }
      currentText = String(line.text || '');
      var wide = width > height;
      var totalChars = 0;
      for (var i = 0; i < words.length; i++) totalChars += Math.max(1, words[i].chars.length);
      var n = 1;
      if (words.length >= 2 && totalChars > 4) n = totalChars <= 8 ? 2 : 3;
      n = Math.min(n, words.length);
      var groups = splitChunks(words, n);
      var baseFp = wide
        ? clamp(Math.min(width * 0.05, height * 0.09), 19, 35)
        : clamp(Math.min(width * 0.078, height * 0.07), 19, 35);
      var stepY = baseFp * (wide ? 1.38 : 1.62);
      var accentWord = pickAccentWord(words);
      var seed = hashString(String(line.text || '') + '|' + idx) & 0xffffff;
      var rnd = mulberry32(seed || 1);
      var elLine = els('div', 'pt-line pt-current');
      var newChunks = [];
      var newWords = [];
      for (var k = 0; k < groups.length; k++) {
        var group = groups[k];
        var chars = 0;
        for (var ci = 0; ci < group.length; ci++) chars += Math.max(1, group[ci].chars.length);
        var fp = Math.min(baseFp, (width * (wide ? 0.4 : 0.46)) / Math.max(1, chars * 1.05));
        fp = Math.max(15, fp);
        var align = k % 2 === 0 ? 'left' : 'right';
        var dir = align === 'left' ? -1 : 1;
        var cx = dir * width * (wide ? 0.15 : 0.15) + (rnd() - 0.5) * width * 0.035;
        var cy = (k - (groups.length - 1) / 2) * stepY + (rnd() - 0.5) * 6;
        var rot = dir * (1.0 + rnd() * 1.9);
        var chEl = els('div', 'pt-chunk align-' + align);
        chEl.style.fontSize = fp.toFixed(1) + 'px';
        chEl.style.left = (width / 2 + cx).toFixed(1) + 'px';
        chEl.style.top = (height * 0.5 + cy).toFixed(1) + 'px';
        chEl.appendChild(els('span', 'pt-guide'));
        chEl.appendChild(els('span', 'pt-step-no', pad2(k + 1)));
        var textEl = els('div', 'pt-chunk-text');
        var built = buildWordSpans(group, 'pt-word', 'pt-char', accentWord);
        textEl.appendChild(built.frag);
        chEl.appendChild(textEl);
        elLine.appendChild(chEl);
        newChunks.push({
          el: chEl, textEl: textEl, x: cx, y: cy, rot: rot, align: align, dir: dir,
          delay: 0.05 + k * 0.1 + rnd() * 0.035,
          initDx: dir * (38 + rnd() * 20), initDy: 10,
          initRot: rot + dir * 5.2, initScale: 0.86,
          seed: rnd(), words: built.entries
        });
        for (var e = 0; e < built.entries.length; e++) {
          var ent = built.entries[e];
          ent.baseRot = (rnd() - 0.5) * 3.8;
          ent.passRot = 1.5 + rnd() * 3.5;
          ent.passDir = ent.accent ? 0 : 1;
          newWords.push(ent);
        }
      }
      stageEl.appendChild(elLine);
      currentEl = elLine;
      chunks = newChunks;
      wordEntries = newWords;
      enterClock = clock;
      activeWordIndex = -1;
      setTranslation(translationEl, line);
    }

    function update(ctx) {
      if (ctx.idx !== lastIdx) {
        lastIdx = ctx.idx;
        if (ctx.idx >= 0) buildLine(ctx.line, ctx.lines[ctx.idx + 1], ctx.idx, ctx.clock);
        else {
          ghostifyCurrent();
          chunks = [];
          wordEntries = [];
          currentText = '';
          setTranslation(translationEl, null);
        }
      }
      if (!currentEl) return;
      var since = ctx.clock - enterClock;
      var now = ctx.now, clock = ctx.clock;
      for (var k = 0; k < chunks.length; k++) {
        var ch = chunks[k];
        var t = clamp((since - ch.delay) / 0.72, 0, 1);
        var e = 1 - Math.pow(1 - t, 3);
        var floatY = Math.sin(clock * (0.5 + ch.seed * 0.2) + k * 1.7) * 2.2 * e;
        var dx = ch.initDx * (1 - e);
        var dy = ch.initDy * (1 - e) + floatY;
        var rot = ch.initRot + (ch.rot - ch.initRot) * e;
        var sc = ch.initScale + (1 - ch.initScale) * e;
        ch.el.style.opacity = Math.min(1, t * 1.4).toFixed(3);
        ch.el.style.filter = e < 0.985 ? 'blur(' + ((1 - e) * 6).toFixed(2) + 'px)' : 'none';
        ch.el.style.transform = 'translate(-50%,-50%) translate(' + dx.toFixed(2) + 'px,' + dy.toFixed(2) + 'px) rotate(' + rot.toFixed(2) + 'deg) scale(' + sc.toFixed(3) + ')';
      }
      var active = -1;
      for (var i = 0; i < wordEntries.length; i++) {
        var ent = wordEntries[i];
        var wd = ent.word;
        var st = stateForWord(wd, now);
        var y = 0, r = ent.baseRot, s = 1;
        var color, opacity, shadow;
        if (st === 'active') {
          active = i;
          var local = localForWord(wd, now);
          paintChars(ent, local);
          y = -1.5 + Math.sin(clock * 2.4 + i * 1.1) * 1.1;
          r = ent.baseRot - 1.2;
          s = 1.12;
          color = ent.accent ? C('glow', 1) : C('highlight', 1);
          opacity = 1;
          shadow = '0 0 22px rgba(' + glowRgb() + ',.82), 0 0 44px rgba(' + glowRgb() + ',.32)';
        } else if (st === 'sung') {
          paintChars(ent, 1);
          var passed = clamp((now - wd.end) / 1.8, 0, 1);
          y = -2 - passed * 3 + Math.sin(clock * 0.9 + i * 1.2) * 1.0;
          r = ent.baseRot + passed * ent.passRot * (ent.passDir || 1);
          s = 1;
          color = ent.accent ? C('glow', 0.95) : C('highlight', 0.9);
          opacity = 0.9;
          shadow = '0 0 12px rgba(' + glowRgb() + ',.22)';
        } else {
          paintChars(ent, 0);
          y = 0; r = ent.baseRot; s = 1;
          color = ent.accent ? C('glow', 0.9) : C('primary', 1);
          opacity = ent.accent ? 0.56 : 0.36;
          shadow = 'none';
        }
        ent.el.style.transform = 'translateY(' + y.toFixed(2) + 'px) rotate(' + r.toFixed(2) + 'deg) scale(' + s.toFixed(3) + ')';
        ent.el.style.color = color;
        ent.el.style.opacity = opacity.toFixed(2);
        ent.el.style.textShadow = shadow;
      }
      activeWordIndex = active;
    }

    function debug() {
      return {
        style: 'partita',
        label: THEME_LABEL.partita,
        lineIndex: lastIdx,
        text: currentText,
        chunks: chunks.length,
        words: wordEntries.length,
        activeWord: activeWordIndex,
        ghost: !!ghostEl
      };
    }

    mount();
    return { mount: mount, rebuild: rebuild, update: update, debug: debug };
  }

  // ===========================================================================
  // 控制器
  // ===========================================================================
  var root = null;
  var current = null;
  var state = {
    clock: 0,
    lastRealMs: 0,
    width: 0,
    height: 0,
    lastToken: null,
    lastLinesRef: null,
    lastLinesLen: -1,
    activeIdx: -2,
    error: ''
  };

  if (SUPPORTED[STYLE]) {
    root = document.createElement('div');
    root.id = 'folia-theme-layer';
    root.className = 'ft-root ft-style-' + STYLE;
    document.body.appendChild(root);
    var factories = { fume: createFume, cadenza: createCadenza, cappella: createCappella, partita: createPartita };
    current = factories[STYLE](root);
  }

  function update(dt) {
    if (!current) return;
    try {
      dt = clamp(dt, 0, 0.12);
      // 主题入场/浮动按真实时间推进；低帧率设备（或 SwiftShader 验证）下不会被 dt 上限拖成慢动作。
      var nowPerf = (window.performance && typeof performance.now === 'function') ? performance.now() : Date.now();
      var realDt = state.lastRealMs ? (nowPerf - state.lastRealMs) / 1000 : dt;
      state.lastRealMs = nowPerf;
      realDt = clamp(realDt, 0, 0.5);
      state.clock += realDt;
      refreshPalette(root);
      var lines = Array.isArray(window.lyricsLines) ? window.lyricsLines : [];
      var token = typeof window.trackSwitchToken !== 'undefined' ? window.trackSwitchToken : 0;
      var w = window.innerWidth || 1;
      var h = window.innerHeight || 1;
      var needRebuild = token !== state.lastToken || lines !== state.lastLinesRef
        || lines.length !== state.lastLinesLen || w !== state.width || h !== state.height;
      if (needRebuild) {
        state.lastToken = token;
        state.lastLinesRef = lines;
        state.lastLinesLen = lines.length;
        state.width = w;
        state.height = h;
        state.activeIdx = -2;
        current.rebuild(lines, { w: w, h: h, clock: state.clock });
      }
      var now = host.state ? Number(host.state.positionSec) || 0 : 0;
      // 与原版流光一致：严格按行时间戳切句，不再提前 0.28s。
      var idx = findActiveIndex(lines, now);
      if (idx !== state.activeIdx) state.activeIdx = idx;
      var line = idx >= 0 ? lines[idx] : null;
      current.update({
        now: now, clock: state.clock, dt: dt, lines: lines, idx: idx, line: line,
        playing: !!(host.state && host.state.playing), w: state.width, h: state.height
      });
      state.error = '';
    } catch (err) {
      state.error = String(err && err.stack || err);
    }
  }

  window.LiuguangFoliaThemes = {
    update: update,
    debugState: function () {
      var base = { style: STYLE, enabled: !!current, clock: state.clock, error: state.error };
      if (!current) return base;
      var d = current.debug ? current.debug() : {};
      for (var k in d) if (Object.prototype.hasOwnProperty.call(d, k)) base[k] = d[k];
      return base;
    }
  };
})();