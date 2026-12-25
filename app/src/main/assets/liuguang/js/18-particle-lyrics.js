// YGComic 380 · 粒子组字歌词（流光舞台）
//
// 从当前歌词行的字形像素里采样几千个粒子，粒子先散开、旋转飞入并汇聚成完整歌词，
// 已唱部分高亮、未唱部分冷色微亮，换行时旧字散开、新字重新聚拢。
// 纯 WebGL Points + ShaderMaterial，复用 03-lyrics-star-river.js 的同一套相机/渲染器。
(function () {
  'use strict';

  var host = window.__liuguangHost;
  if (!host || typeof THREE === 'undefined' || !host.scene || !host.camera) return;

  var rootGroup = new THREE.Group();
  rootGroup.name = 'particleLyrics';
  rootGroup.position.set(0, 0.26, 1.62);
  host.scene.add(rootGroup);

  var active = null;
  var dying = [];
  var lastToken = null;
  var lastBuildKey = '';
  var lastLineIndex = -1;
  var lastLineText = '';
  var forceRebuild = true;
  var debug = {
    points: 0,
    drawCount: 0,
    line: '',
    lineIndex: -1,
    gather: 0,
    entries: 0,
    built: 0,
    error: ''
  };

  var colorCache = {
    key: '',
    unsung: new THREE.Color('#9fd8ff'),
    sung: new THREE.Color('#fff8e6'),
    flare: new THREE.Color('#9cffdf')
  };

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

  function fontStack() {
    if (typeof lyricFontStackForKey === 'function') {
      try { return lyricFontStackForKey(host.fx && host.fx.lyricFont); } catch (_) { /* fallthrough */ }
    }
    return 'Inter,"Noto Sans SC","HarmonyOS Sans SC","PingFang SC","Microsoft YaHei",sans-serif';
  }

  function viewAt(z) {
    var aspect = (host.camera && host.camera.aspect) ? host.camera.aspect : (window.innerWidth / Math.max(1, window.innerHeight));
    if (!isFinite(aspect) || aspect <= 0.01) aspect = 1;
    var fov = (host.camera && host.camera.fov) ? host.camera.fov : 45;
    var camZ = (host.camera && host.camera.position) ? host.camera.position.z : 6.6;
    var camY = (host.camera && host.camera.position) ? host.camera.position.y : 0.52;
    var dist = Math.sqrt(camZ * camZ + camY * camY) && Math.max(0.8, camZ - z);
    var h = 2 * Math.tan(fov * Math.PI / 360) * dist;
    return { w: h * aspect, h: h };
  }

  function paletteKey() {
    var p = host.stageLyrics && host.stageLyrics.palette ? host.stageLyrics.palette : {};
    return [p.primary || '', p.highlight || '', p.glowColor || '', p.secondary || ''].join('|');
  }

  function refreshColors() {
    var key = paletteKey();
    if (key === colorCache.key) return;
    colorCache.key = key;
    var p = host.stageLyrics && host.stageLyrics.palette ? host.stageLyrics.palette : {};
    var fn = typeof lyricThreeColor === 'function'
      ? lyricThreeColor
      : function (css, fb) { var c = new THREE.Color(); try { c.set(css || fb || '#ffffff'); } catch (_) { c.set(fb || '#ffffff'); } return c; };
    colorCache.unsung.copy(fn(p.secondary || p.glowColor || p.primary || '#9cffdf', '#9cffdf', 0.38));
    colorCache.sung.copy(fn(p.highlight || '#ffffff', '#fff8e6', 0.78));
    colorCache.flare.copy(fn(p.glowColor || p.secondary || '#9cffdf', '#9cffdf', 0.52));
    applyColors(active);
    for (var i = 0; i < dying.length; i++) applyColors(dying[i]);
  }

  function applyColors(entry) {
    if (!entry || !entry.mat || !entry.mat.uniforms) return;
    entry.mat.uniforms.uUnsungColor.value.copy(colorCache.unsung);
    entry.mat.uniforms.uSungColor.value.copy(colorCache.sung);
    entry.mat.uniforms.uFlareColor.value.copy(colorCache.flare);
  }

  /** 380：把一行歌词折成 1–3 行，避免 8 个字挤在手机屏一条线里变成糊点。 */
  function splitLyricLines(text) {
    var trimmed = String(text || '').trim().replace(/\s+/g, ' ');
    var chars = Array.from ? Array.from(trimmed) : trimmed.split('');
    if (chars.length <= 5) return [trimmed];
    var tokens = trimmed.split(' ');
    if (tokens.length > 1) {
      var bestIdx = 1;
      var bestDiff = Infinity;
      for (var i = 1; i < tokens.length; i++) {
        var left = tokens.slice(0, i).join(' ');
        var right = tokens.slice(i).join(' ');
        var diff = Math.abs(left.length - right.length);
        if (diff < bestDiff) { bestDiff = diff; bestIdx = i; }
      }
      return [tokens.slice(0, bestIdx).join(' '), tokens.slice(bestIdx).join(' ')];
    }
    var maxLines = chars.length > 10 ? 3 : 2;
    var per = Math.ceil(chars.length / maxLines);
    var out = [];
    for (var k = 0; k < chars.length; k += per) out.push(chars.slice(k, k + per).join(''));
    return out;
  }

  function sampleGlyphs(text, seedBase) {
    var layoutLines = splitLyricLines(text);
    var fontSize = 128;
    var font = '700 ' + fontSize + 'px ' + fontStack();
    var measureCanvas = document.createElement('canvas');
    var measureCtx = measureCanvas.getContext('2d', { willReadFrequently: true });
    measureCtx.font = font;
    var lineWidths = [];
    var maxLineW = 1;
    for (var li0 = 0; li0 < layoutLines.length; li0++) {
      var lw0 = measureCtx.measureText(layoutLines[li0]).width;
      lineWidths.push(lw0);
      if (lw0 > maxLineW) maxLineW = lw0;
    }
    var padX = Math.ceil(fontSize * 0.24);
    var canvasW = Math.max(8, Math.ceil(maxLineW + padX * 2));
    var lineH = Math.ceil(fontSize * 1.34);
    var padY = Math.ceil(fontSize * 0.16);
    var canvasH = Math.ceil(lineH * layoutLines.length + padY * 2);
    var canvas = document.createElement('canvas');
    canvas.width = canvasW;
    canvas.height = canvasH;
    var ctx = canvas.getContext('2d', { willReadFrequently: true });
    ctx.clearRect(0, 0, canvasW, canvasH);
    ctx.font = font;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillStyle = '#ffffff';

    var charBoxes = [];
    var totalChars = 0;
    var spaceRe = /^\s$/;
    for (var li = 0; li < layoutLines.length; li++) {
      var lineText = layoutLines[li];
      var lineW = lineWidths[li];
      var centerY = padY + lineH * (li + 0.5);
      ctx.fillText(lineText, canvasW / 2, centerY);
      var curX = canvasW / 2 - lineW / 2;
      var lineChars = Array.from ? Array.from(lineText) : lineText.split('');
      var boxes = [];
      for (var ci = 0; ci < lineChars.length; ci++) {
        var ch = lineChars[ci];
        var cw = measureCtx.measureText(ch).width;
        if (!spaceRe.test(ch)) {
          boxes.push({ start: curX, end: curX + cw, order: totalChars });
          totalChars += 1;
        }
        curX += cw;
      }
      charBoxes.push({ top: padY + lineH * li, bottom: padY + lineH * (li + 1), boxes: boxes });
    }
    if (totalChars <= 0) return null;

    var data = ctx.getImageData(0, 0, canvasW, canvasH).data;
    var candidates = [];
    for (var y = 1; y < canvasH - 1; y++) {
      var lineIdx = -1;
      for (var lr = 0; lr < charBoxes.length; lr++) {
        if (y >= charBoxes[lr].top && y < charBoxes[lr].bottom) { lineIdx = lr; break; }
      }
      if (lineIdx < 0) continue;
      var boxesForRow = charBoxes[lineIdx].boxes;
      for (var x = 1; x < canvasW - 1; x++) {
        var a = data[(y * canvasW + x) * 4 + 3];
        if (a < 110) continue;
        var box = null;
        for (var bi = 0; bi < boxesForRow.length; bi++) {
          if (x >= boxesForRow[bi].start - 0.5 && x <= boxesForRow[bi].end + 0.5) { box = boxesForRow[bi]; break; }
        }
        if (!box) continue;
        var localX = clamp((x - box.start) / Math.max(1, box.end - box.start), 0, 1);
        var order = clamp((box.order + localX) / totalChars, 0, 1);
        candidates.push([x + 0.5, y + 0.5, order, a / 255]);
      }
    }
    if (!candidates.length) return null;

    var targetCount = clamp(Math.round(540 * totalChars), 1900, 5200);
    var count = Math.min(targetCount, candidates.length);
    var rnd = mulberry32(hashString(text) ^ (seedBase * 2654435761));
    // Partial Fisher-Yates：均匀随机挑 count 个填充像素，粒子沿真实字形分布。
    for (var i = 0; i < count; i++) {
      var j = i + Math.floor(rnd() * (candidates.length - i));
      var tmp = candidates[i];
      candidates[i] = candidates[j];
      candidates[j] = tmp;
    }

    var view = viewAt(rootGroup.position.z);
    var maxW = Math.max(1.0, view.w * 0.92);
    var worldW = Math.min(maxW, canvasW * 0.00415);
    var scale = worldW / canvasW;
    var worldH = canvasH * scale;
    var position = new Float32Array(count * 3);
    var scatter = new Float32Array(count * 3);
    var seeds = new Float32Array(count);
    var normX = new Float32Array(count);
    var sizes = new Float32Array(count);
    var spreadX = Math.max(2.2, view.w * 1.35);
    var spreadY = Math.max(1.5, view.h * 0.88);

    for (var k = 0; k < count; k++) {
      var p = candidates[k];
      var wx = (p[0] - canvasW / 2) * scale;
      var wy = -(p[1] - canvasH / 2) * scale;
      position[k * 3] = wx;
      position[k * 3 + 1] = wy;
      position[k * 3 + 2] = 0;

      var rr = Math.pow(rnd(), 0.62);
      var ang = rnd() * Math.PI * 2;
      scatter[k * 3] = Math.cos(ang) * spreadX * rr;
      scatter[k * 3 + 1] = Math.sin(ang) * spreadY * rr;
      scatter[k * 3 + 2] = (rnd() - 0.5) * 0.8;

      seeds[k] = rnd();
      normX[k] = p[2];
      sizes[k] = 0.72 + rnd() * 0.62 + p[3] * 0.18;
    }

    return {
      position: position,
      scatter: scatter,
      seeds: seeds,
      normX: normX,
      sizes: sizes,
      count: count,
      worldW: worldW,
      worldH: worldH
    };
  }

  var VERTEX = [
    'precision highp float;',
    'attribute vec3 aScatter;',
    'attribute float aSeed;',
    'attribute float aNormX;',
    'attribute float aSize;',
    'uniform float uTime,uGather,uDisperse,uProgress,uPixel;',
    'varying float vFill,vFade,vAlpha,vSeed;',
    'void main(){',
    '  float g = clamp(uGather, 0.0, 1.0);',
    '  float eg = 1.0 - pow(1.0 - g, 3.0);',
    '  float disp = clamp(uDisperse, 0.0, 1.0);',
    '  float ed = disp * disp * (3.0 - 2.0 * disp);',
    '  float rot = (1.0 - eg) * (0.75 + aSeed * 1.35) + ed * 1.55;',
    '  float c = cos(rot), s = sin(rot);',
    '  vec2 sc = mat2(c, -s, s, c) * aScatter.xy;',
    '  vec3 target = position;',
    '  target.z += (aSeed - 0.5) * 0.055;',
    '  vec3 pos = mix(vec3(sc, target.z), target, eg);',
    '  pos = mix(pos, vec3(sc, target.z + 0.14), ed);',
    '  float flight = sin(clamp(eg, 0.0, 1.0) * 3.14159265) * (1.0 - ed);',
    '  pos.x += cos(aSeed * 6.2831853 + uTime * 1.55) * flight * 0.075;',
    '  pos.y += sin(aSeed * 6.2831853 + uTime * 1.55) * flight * 0.075;',
    '  pos.y += ed * (0.06 + aSeed * 0.20);',
    '  float settle = eg * (1.0 - ed);',
    '  pos.x += sin(uTime * (0.35 + aSeed * 0.55) + aSeed * 17.0) * 0.004 * settle;',
    '  pos.y += sin(uTime * (0.55 + aSeed * 0.80) + aSeed * 11.0) * 0.005 * settle;',
    '  float tw = 0.84 + 0.16 * sin(uTime * (1.25 + aSeed * 0.9) + aSeed * 23.0);',
    '  float fill = 1.0 - smoothstep(uProgress - 0.05, uProgress + 0.065, aNormX);',
    '  float flare = (1.0 - smoothstep(0.0, 0.075, abs(aNormX - uProgress))) * step(0.001, uProgress);',
    '  vSeed = aSeed;',
    '  vFade = (1.0 - ed) * tw;',
    '  vFill = clamp(fill + flare * 0.55, 0.0, 1.0);',
    '  vAlpha = mix(0.48, 1.0, fill) + flare * 0.40;',
    '  vec4 mv = modelViewMatrix * vec4(pos, 1.0);',
    '  float dist = max(0.8, -mv.z);',
    '  float sizeBase = (0.95 + aSize * 0.85) * (1.0 + vFill * 0.30 + flare * 0.26);',
    '  gl_PointSize = clamp(sizeBase * uPixel * (5.0 / dist), 0.8, 6.5);',
    '  gl_Position = projectionMatrix * mv;',
    '}'
  ].join('\n');

  var FRAGMENT = [
    'precision highp float;',
    'uniform vec3 uUnsungColor,uSungColor,uFlareColor;',
    'uniform float uOpacity;',
    'varying float vFill,vFade,vAlpha,vSeed;',
    'void main(){',
    '  vec2 p = gl_PointCoord - 0.5;',
    '  float d = length(p);',
    '  if (d > 0.5) discard;',
    '  float core = smoothstep(0.5, 0.14, d);',
    '  float halo = smoothstep(0.5, 0.24, d);',
    '  vec3 col = mix(uUnsungColor, uSungColor, vFill);',
    '  col = mix(col, uFlareColor, vFill * vFill * 0.28);',
    '  float a = (core * 0.68 + halo * 0.14) * vAlpha * vFade * uOpacity;',
    '  gl_FragColor = vec4(col * (0.72 + vFill * 0.34 + core * 0.18), a);',
    '}'
  ].join('\n');

  function makeMaterial() {
    return new THREE.ShaderMaterial({
      uniforms: {
        uTime: host.uniforms.uTime,
        uGather: { value: 0 },
        uDisperse: { value: 0 },
        uProgress: { value: 0 },
        uOpacity: { value: 1 },
        uPixel: { value: 1.25 },
        uUnsungColor: { value: colorCache.unsung.clone() },
        uSungColor: { value: colorCache.sung.clone() },
        uFlareColor: { value: colorCache.flare.clone() }
      },
      vertexShader: VERTEX,
      fragmentShader: FRAGMENT,
      transparent: true,
      depthWrite: false,
      depthTest: false,
      blending: THREE.AdditiveBlending
    });
  }

  function disposeEntry(entry) {
    if (!entry) return;
    if (entry.points && entry.points.parent) entry.points.parent.remove(entry.points);
    if (entry.geometry && typeof entry.geometry.dispose === 'function') entry.geometry.dispose();
    if (entry.mat && typeof entry.mat.dispose === 'function') entry.mat.dispose();
    entry.points = null;
    entry.mat = null;
    entry.geometry = null;
  }

  function buildEntry(line, lineIndex, gatherStart) {
    var text = String(line && line.text || '').trim();
    if (!text) return null;
    var sampled = sampleGlyphs(text, lineIndex + 1);
    if (!sampled) return null;
    var geometry = new THREE.BufferGeometry();
    geometry.setAttribute('position', new THREE.BufferAttribute(sampled.position, 3));
    geometry.setAttribute('aScatter', new THREE.BufferAttribute(sampled.scatter, 3));
    geometry.setAttribute('aSeed', new THREE.BufferAttribute(sampled.seeds, 1));
    geometry.setAttribute('aNormX', new THREE.BufferAttribute(sampled.normX, 1));
    geometry.setAttribute('aSize', new THREE.BufferAttribute(sampled.sizes, 1));
    var mat = makeMaterial();
    applyColors({ mat: mat });
    var points = new THREE.Points(geometry, mat);
    points.frustumCulled = false;
    points.renderOrder = 52;
    rootGroup.add(points);
    debug.built += 1;
    return {
      line: line,
      lineIndex: lineIndex,
      text: text,
      points: points,
      geometry: geometry,
      mat: mat,
      count: sampled.count,
      gather: gatherStart ? 1 : 0,
      disperse: 0,
      dying: false
    };
  }

  function lineEndFor(line, nextLine) {
    var start = Math.max(0, Number(line && line.t) || 0);
    var dur = Math.max(0, Number(line && line.duration) || 0);
    var end = start + dur;
    var nextStart = nextLine ? Number(nextLine.t) : NaN;
    if (isFinite(nextStart) && nextStart > start) {
      if (!(end > start + 0.25) || nextStart < end) end = nextStart;
    }
    if (!(end > start + 0.2)) end = start + 4.5;
    return end;
  }

  function progressForLine(line, nextLine, now) {
    var start = Math.max(0, Number(line && line.t) || 0);
    var words = line && Array.isArray(line.words) ? line.words : null;
    if (words && words.length) {
      var total = 0;
      var charCounts = [];
      for (var i = 0; i < words.length; i++) {
        var wtxt = String(words[i].text || '');
        var c = Array.from ? Array.from(wtxt).length : wtxt.length;
        c = Math.max(1, c);
        charCounts.push(c);
        total += c;
      }
      var acc = 0;
      for (var w = 0; w < words.length; w++) {
        var wt = Number(words[w].t) || 0;
        var wd = Math.max(0.08, Number(words[w].d) || 0.35);
        var fracW = charCounts[w] / Math.max(1, total);
        if (now >= wt + wd) {
          acc += fracW;
          continue;
        }
        if (now >= wt) {
          acc += fracW * clamp((now - wt) / wd, 0, 1);
        }
        break;
      }
      return clamp(acc, 0, 1);
    }
    var end = lineEndFor(line, nextLine);
    return clamp((now - start) / Math.max(0.2, end - start), 0, 1);
  }

  function clearAll() {
    if (active) disposeEntry(active);
    active = null;
    for (var i = 0; i < dying.length; i++) disposeEntry(dying[i]);
    dying = [];
    lastBuildKey = '';
    lastLineIndex = -1;
    lastLineText = '';
  }

  function update(dt) {
    try {
      dt = clamp(dt, 0, 0.12);
      var lines = Array.isArray(window.lyricsLines) ? window.lyricsLines : [];
      var token = typeof window.trackSwitchToken !== 'undefined' ? window.trackSwitchToken : 0;
      if (token !== lastToken) {
        lastToken = token;
        clearAll();
        forceRebuild = true;
      }
      refreshColors();

      var now = host.state ? Number(host.state.positionSec) || 0 : 0;
      var idx = -1;
      for (var i = 0; i < lines.length; i++) {
        var t = Number(lines[i] && lines[i].t) || 0;
        if (t <= now + 0.28) idx = i; else break;
      }
      var line = idx >= 0 ? lines[idx] : null;
      var nextLine = idx >= 0 ? lines[idx + 1] : null;
      if (line && !String(line.text || '').trim()) line = null;
      if (line) {
        var end = lineEndFor(line, nextLine);
        if (now > end + 0.9) line = null;
      }

      if (forceRebuild) {
        forceRebuild = false;
        if (active) {
          disposeEntry(active);
          active = null;
        }
        lastBuildKey = '';
      }

      if (line) {
        var text = String(line.text || '').trim();
        var buildKey = idx + '|' + text + '|' + window.innerWidth + 'x' + window.innerHeight;
        if (buildKey !== lastBuildKey) {
          if (active) {
            active.dying = true;
            active.disperse = 0;
            dying.push(active);
            active = null;
          }
          active = buildEntry(line, idx, false);
          lastBuildKey = buildKey;
          lastLineIndex = idx;
          lastLineText = text;
        }
      } else if (active) {
        active.dying = true;
        active.disperse = 0;
        dying.push(active);
        active = null;
        lastBuildKey = '';
      }

      var dprApprox = host.rendererPixelRatio
        || (host.uniforms && host.uniforms.uPixel ? Math.max(0.8, host.uniforms.uPixel.value / 2.1) : 1);
      var particlePixel = dprApprox * 1.0;
      var totalPoints = 0;
      var totalDraw = 0;

      if (active) {
        active.gather = Math.min(1, active.gather + dt / 0.46);
        active.mat.uniforms.uGather.value = active.gather;
        active.mat.uniforms.uDisperse.value = 0;
        active.mat.uniforms.uProgress.value = progressForLine(active.line, nextLine, now);
        active.mat.uniforms.uPixel.value = particlePixel;
        active.mat.uniforms.uOpacity.value = 1;
        totalPoints += active.count;
        totalDraw += active.geometry ? active.geometry.attributes.position.count : 0;
      }

      for (var d = dying.length - 1; d >= 0; d--) {
        var e = dying[d];
        e.disperse = Math.min(1, e.disperse + dt / 0.34);
        e.gather = 1;
        if (e.mat && e.mat.uniforms) {
          e.mat.uniforms.uGather.value = 1;
          e.mat.uniforms.uDisperse.value = e.disperse;
          e.mat.uniforms.uProgress.value = 0;
          e.mat.uniforms.uPixel.value = particlePixel;
          e.mat.uniforms.uOpacity.value = 1;
        }
        totalPoints += e.count;
        totalDraw += e.geometry ? e.geometry.attributes.position.count : 0;
        if (e.disperse >= 1) {
          disposeEntry(e);
          dying.splice(d, 1);
        }
      }

      debug.points = totalPoints;
      debug.drawCount = totalDraw;
      debug.line = active ? active.text : '';
      debug.lineIndex = active ? active.lineIndex : -1;
      debug.gather = active ? active.gather : 0;
      debug.entries = (active ? 1 : 0) + dying.length;
      debug.error = '';
      if (document.documentElement) {
        if (active) document.documentElement.classList.add('pl-particle-on');
        else document.documentElement.classList.remove('pl-particle-on');
      }
      return debug;
    } catch (err) {
      debug.error = String(err && err.stack || err);
      if (document.documentElement) document.documentElement.classList.remove('pl-particle-on');
      return debug;
    }
  }

  window.addEventListener('resize', function () {
    forceRebuild = true;
  });

  window.LiuguangParticleLyrics = {
    update: update,
    debugState: function () {
      return {
        points: debug.points,
        drawCount: debug.drawCount,
        line: debug.line,
        lineIndex: debug.lineIndex,
        gather: debug.gather,
        entries: debug.entries,
        built: debug.built,
        error: debug.error,
        domHidden: !!(document.documentElement && document.documentElement.classList.contains('pl-particle-on'))
      };
    }
  };
})();