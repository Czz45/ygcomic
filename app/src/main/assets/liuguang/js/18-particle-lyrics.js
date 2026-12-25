// YGComic 381 · 粒子组字歌词（流光舞台）
//
// 和 380 的「旧句散开销毁 + 新句另起一团」不同：这里只有固定的一池粒子。
// 换句时同一批粒子从旧句字形位置被甩出去（旋涡 + 噪声云），再收拢到新句字形目标点，
// 所以整首歌会连续出现「字 → 打散 → 重组 → 打散 → 重组」。
// 纯 WebGL Points + ShaderMaterial，复用 03-lyrics-star-river.js 的相机与渲染器。
(function () {
  'use strict';

  var host = window.__liuguangHost;
  if (!host || typeof THREE === 'undefined' || !host.scene || !host.camera) return;

  // 381：粒子池比 380 的常规行更密，保证同一批粒子多次打散重组后字形仍然清晰。
  var POOL_SIZE = 6400;
  var MORPH_DURATION = 1.22;
  // 粒子重组需要一点预热时间，但歌词高亮本身不能提前；两句状态分开计算。
  var PARTICLE_LEAD = 0.28;

  var rootGroup = new THREE.Group();
  rootGroup.name = 'particleLyrics';
  rootGroup.position.set(0, 0.26, 1.62);
  host.scene.add(rootGroup);

  var geometry = null;
  var material = null;
  var points = null;
  var started = false;

  var arrays = {
    from: new Float32Array(POOL_SIZE * 3),
    to: new Float32Array(POOL_SIZE * 3),
    burst: new Float32Array(POOL_SIZE * 3),
    seeds: new Float32Array(POOL_SIZE),
    normX: new Float32Array(POOL_SIZE),
    prevNormX: new Float32Array(POOL_SIZE),
    sizes: new Float32Array(POOL_SIZE)
  };

  var active = {
    line: null,
    lineIndex: -1,
    text: '',
    nextLine: null,
    lineEnd: 0,
    progress: 0,
    prevProgress: 0,
    morph: 1,
    hasLine: false
  };

  var lastToken = null;
  var lastBuildKey = '';
  var lastLineIndex = -1;
  var lastLineText = '';
  var morphCycle = 0;
  var builtCount = 0;
  var forceRebuild = false;
  var styleChecked = false;

  var debug = {
    points: 0,
    drawCount: 0,
    line: '',
    lineIndex: -1,
    morph: 1,
    gather: 1,
    cycle: 0,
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

  function styleOn() {
    return !host.fx || host.fx.lyricStyle === 'classic';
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
    if (material && material.uniforms) {
      material.uniforms.uUnsungColor.value.copy(colorCache.unsung);
      material.uniforms.uSungColor.value.copy(colorCache.sung);
      material.uniforms.uFlareColor.value.copy(colorCache.flare);
    }
  }

  function setDomHidden(on) {
    if (!document.documentElement) return;
    if (on) document.documentElement.classList.add('pl-particle-on');
    else document.documentElement.classList.remove('pl-particle-on');
  }

  /** 把一行歌词折成 1–4 行，每行最多 4 字：字够大、每字分的粒子够多，字形才不会糊成一团。 */
  function splitLyricLines(text) {
    var trimmed = String(text || '').trim().replace(/\s+/g, ' ');
    if (!trimmed) return [''];
    if (/^[\x00-\x7F]+$/.test(trimmed)) {
      // 纯英文行按词均分两行，避免把单词截断。
      var tokens = trimmed.split(' ');
      if (tokens.length <= 1) return [trimmed];
      var bestIdx = 1, bestDiff = Infinity;
      for (var i = 1; i < tokens.length; i++) {
        var left = tokens.slice(0, i).join(' ');
        var right = tokens.slice(i).join(' ');
        var diff = Math.abs(left.length - right.length);
        if (diff < bestDiff) { bestDiff = diff; bestIdx = i; }
      }
      return [tokens.slice(0, bestIdx).join(' '), tokens.slice(bestIdx).join(' ')];
    }
    var chars = Array.from(trimmed.replace(/ /g, ''));
    if (chars.length <= 4) return [trimmed];
    var lineCount = Math.min(4, Math.ceil(chars.length / 4));
    var per = Math.ceil(chars.length / lineCount);
    var out = [];
    for (var k = 0; k < chars.length; k += per) out.push(chars.slice(k, k + per).join(''));
    return out;
  }

  /** 采样当前行字形，固定输出 POOL_SIZE 个点，保证换句时粒子索引一一对应。 */
  function sampleGlyphs(text, seedBase) {
    var layoutLines = splitLyricLines(text);
    var fontSize = 128;
    var font = '600 ' + fontSize + 'px ' + fontStack();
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
    function alphaAt(x, y) { return data[(y * canvasW + x) * 4 + 3]; }
    function boxAt(lineIdx, x) {
      var boxesForRow = charBoxes[lineIdx].boxes;
      for (var bi = 0; bi < boxesForRow.length; bi++) {
        if (x >= boxesForRow[bi].start - 0.5 && x <= boxesForRow[bi].end + 0.5) return boxesForRow[bi];
      }
      return null;
    }
    function rowLineAt(y) {
      for (var lr = 0; lr < charBoxes.length; lr++) {
        if (y >= charBoxes[lr].top && y < charBoxes[lr].bottom) return lr;
      }
      return -1;
    }
    // 先用原始像素统计字形面积，再按等距网格取样：点阵均匀铺在笔画上，字才立得起来。
    var inkPixels = 0;
    for (var y0 = 1; y0 < canvasH - 1; y0 += 2) {
      var lr0 = rowLineAt(y0);
      if (lr0 < 0) continue;
      for (var x0 = 1; x0 < canvasW - 1; x0 += 2) {
        if (alphaAt(x0, y0) >= 110 && boxAt(lr0, x0)) inkPixels += 4;
      }
    }
    if (inkPixels <= 0) return null;
    var gridStep = Math.max(1.15, Math.sqrt(inkPixels / POOL_SIZE) * 0.94);
    var candidates = [];
    var gridOffset = gridStep * 0.5;
    var jrnd = mulberry32(hashString(text) ^ 0x45D9F3B ^ (seedBase * 97));
    for (var gy = gridOffset; gy < canvasH - 1; gy += gridStep) {
      var y = Math.floor(gy);
      var lineIdx = rowLineAt(y);
      if (lineIdx < 0) continue;
      for (var gx = gridOffset; gx < canvasW - 1; gx += gridStep) {
        var x = Math.floor(gx);
        if (alphaAt(x, y) < 110) continue;
        var box = boxAt(lineIdx, x);
        if (!box) continue;
        var localX = clamp((x - box.start) / Math.max(1, box.end - box.start), 0, 1);
        var order = clamp((box.order + localX) / totalChars, 0, 1);
        var jx = (jrnd() - 0.5) * gridStep * 0.42;
        var jy = (jrnd() - 0.5) * gridStep * 0.42;
        candidates.push([x + 0.5 + jx, y + 0.5 + jy, order, alphaAt(x, y) / 255, gridStep]);
      }
    }
    if (!candidates.length) return null;

    var rnd = mulberry32(hashString(text) ^ (seedBase * 2654435761));
    if (candidates.length > POOL_SIZE) {
      // Partial Fisher-Yates：网格点仍均匀，只随机挑出粒子池需要的数量。
      for (var si = 0; si < POOL_SIZE; si++) {
        var sj = si + Math.floor(rnd() * (candidates.length - si));
        var stmp = candidates[si];
        candidates[si] = candidates[sj];
        candidates[sj] = stmp;
      }
    }

    var view = viewAt(rootGroup.position.z);
    var maxW = Math.max(1.0, view.w * 0.88);
    var worldW = Math.min(maxW, canvasW * 0.00415);
    var scale = worldW / canvasW;
    var position = new Float32Array(POOL_SIZE * 3);
    var normX = new Float32Array(POOL_SIZE);
    var sizes = new Float32Array(POOL_SIZE);

    for (var k = 0; k < POOL_SIZE; k++) {
      var pick = candidates[k % candidates.length];
      var px = pick[0];
      var py = pick[1];
      if (k >= candidates.length) {
        // 采样点略少于池子时，在原点附近做小抖动复用，保持字形轮廓不膨胀。
        px += (rnd() - 0.5) * pick[4] * 0.55;
        py += (rnd() - 0.5) * pick[4] * 0.55;
      }
      position[k * 3] = (px - canvasW / 2) * scale;
      position[k * 3 + 1] = -(py - canvasH / 2) * scale;
      position[k * 3 + 2] = (rnd() - 0.5) * 0.045;
      normX[k] = pick[2];
      sizes[k] = 0.78 + rnd() * 0.42 + pick[3] * 0.12;
    }

    return { position: position, normX: normX, sizes: sizes, worldW: worldW };
  }

  var VERTEX = [
    'precision highp float;',
    'attribute vec3 aTo;',
    'attribute vec3 aBurst;',
    'attribute float aSeed;',
    'attribute float aNormX;',
    'attribute float aPrevNormX;',
    'attribute float aSize;',
    'uniform float uTime,uMorph,uProgress,uPrevProgress,uPixel;',
    'varying float vFill,vFade,vAlpha,vSeed,vSpark;',
    'void main(){',
    '  float delay = aSeed * 0.16;',
    '  float t = clamp((uMorph - delay) / max(0.001, 1.0 - delay), 0.0, 1.0);',
    '  float s = t * t * (3.0 - 2.0 * t);',
    '  float env = sin(3.14159265 * clamp(t / 0.92, 0.0, 1.0));',
    '  env = pow(max(env, 0.0), 1.15);',
    // 只在飞行途中旋转；t=1 必须精确回到 aTo 字形，不能再带旋转偏移。
    '  float swirl = (aSeed - 0.5) * 2.8 * sin(3.14159265 * t);',
    '  float c = cos(swirl), sn = sin(swirl);',
    '  vec2 base = mix(position.xy, aTo.xy, s);',
    '  vec2 rot = mat2(c, -sn, sn, c) * base;',
    '  vec3 pos = vec3(rot.x, rot.y, mix(position.z, aTo.z, s));',
    '  pos += aBurst * env;',
    '  pos.x += sin(uTime * 2.1 + aSeed * 6.2831) * 0.045 * env;',
    '  pos.y += cos(uTime * 1.7 + aSeed * 9.13) * 0.045 * env;',
    '  pos.z += (aSeed - 0.5) * 0.22 * env;',
    '  float settled = smoothstep(0.9, 1.0, uMorph);',
    '  pos.x += sin(uTime * (0.35 + aSeed * 0.55) + aSeed * 17.0) * 0.0055 * settled;',
    '  pos.y += cos(uTime * (0.5 + aSeed * 0.8) + aSeed * 11.0) * 0.0065 * settled;',
    '  float oldFill = 1.0 - smoothstep(uPrevProgress - 0.05, uPrevProgress + 0.065, aPrevNormX);',
    '  float newFill = 1.0 - smoothstep(uProgress - 0.05, uProgress + 0.065, aNormX);',
    '  float blendFill = smoothstep(0.52, 0.9, uMorph);',
    '  float fill = mix(oldFill, newFill, blendFill);',
    '  float flare = (1.0 - smoothstep(0.0, 0.075, abs(aNormX - uProgress))) * step(0.001, uProgress) * blendFill;',
    '  float tw = 0.84 + 0.16 * sin(uTime * (1.25 + aSeed * 0.9) + aSeed * 23.0);',
    '  vSpark = env;',
    '  vSeed = aSeed;',
    '  vFade = tw;',
    '  vFill = clamp(fill + flare * 0.5 + env * 0.42, 0.0, 1.0);',
    '  vAlpha = mix(0.60, 1.0, fill) + flare * 0.30 + env * 0.34;',
    '  vec4 mv = modelViewMatrix * vec4(pos, 1.0);',
    '  float dist = max(0.8, -mv.z);',
    '  float sizeBase = (1.02 + aSize * 0.88) * (1.0 + vFill * 0.26 + flare * 0.24 + env * 0.2);',
    '  gl_PointSize = clamp(sizeBase * uPixel * (5.0 / dist), 0.8, 7.2);',
    '  gl_Position = projectionMatrix * mv;',
    '}'
  ].join('\n');

  var FRAGMENT = [
    'precision highp float;',
    'uniform vec3 uUnsungColor,uSungColor,uFlareColor;',
    'uniform float uOpacity;',
    'varying float vFill,vFade,vAlpha,vSeed,vSpark;',
    'void main(){',
    '  vec2 p = gl_PointCoord - 0.5;',
    '  float d = length(p);',
    '  if (d > 0.5) discard;',
    '  float core = smoothstep(0.5, 0.14, d);',
    '  float halo = smoothstep(0.5, 0.24, d);',
    '  vec3 col = mix(uUnsungColor, uSungColor, vFill);',
    '  col = mix(col, uFlareColor, vFill * vFill * 0.26 + vSpark * 0.35);',
    '  float a = (core * 0.76 + halo * 0.08) * vAlpha * vFade * uOpacity;',
    '  gl_FragColor = vec4(col * (0.72 + vFill * 0.34 + core * 0.18), a);',
    '}'
  ].join('\n');

  function ensurePool() {
    if (started) return;
    geometry = new THREE.BufferGeometry();
    geometry.setAttribute('position', new THREE.BufferAttribute(arrays.from, 3));
    geometry.setAttribute('aTo', new THREE.BufferAttribute(arrays.to, 3));
    geometry.setAttribute('aBurst', new THREE.BufferAttribute(arrays.burst, 3));
    geometry.setAttribute('aSeed', new THREE.BufferAttribute(arrays.seeds, 1));
    geometry.setAttribute('aNormX', new THREE.BufferAttribute(arrays.normX, 1));
    geometry.setAttribute('aPrevNormX', new THREE.BufferAttribute(arrays.prevNormX, 1));
    geometry.setAttribute('aSize', new THREE.BufferAttribute(arrays.sizes, 1));
    geometry.setDrawRange(0, POOL_SIZE);
    material = new THREE.ShaderMaterial({
      uniforms: {
        uTime: host.uniforms.uTime,
        uMorph: { value: 1 },
        uProgress: { value: 0 },
        uPrevProgress: { value: 0 },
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
    points = new THREE.Points(geometry, material);
    points.frustumCulled = false;
    points.renderOrder = 53;
    rootGroup.add(points);
    started = true;
    debug.points = POOL_SIZE;
    debug.drawCount = POOL_SIZE;
    debug.entries = 1;
  }

  function writeScatterCloud(target, seed) {
    var view = viewAt(rootGroup.position.z);
    var spreadX = Math.max(2.0, view.w * 1.15);
    var spreadY = Math.max(1.4, view.h * 0.92);
    var rnd = mulberry32(seed ^ 0x51ED270B);
    for (var i = 0; i < POOL_SIZE; i++) {
      var rr = Math.pow(rnd(), 0.58);
      var ang = rnd() * Math.PI * 2;
      target[i * 3] = Math.cos(ang) * spreadX * rr;
      target[i * 3 + 1] = Math.sin(ang) * spreadY * rr;
      target[i * 3 + 2] = (rnd() - 0.5) * 0.9;
    }
  }

  function writeBurst(seed) {
    var view = viewAt(rootGroup.position.z);
    var spreadX = Math.max(1.35, view.w * 0.78);
    var spreadY = Math.max(1.1, view.h * 0.64);
    var rnd = mulberry32(seed ^ 0x9E3779B9);
    for (var i = 0; i < POOL_SIZE; i++) {
      var ang = rnd() * Math.PI * 2;
      var rr = 0.34 + Math.pow(rnd(), 0.72) * 0.9;
      arrays.burst[i * 3] = Math.cos(ang) * spreadX * rr;
      arrays.burst[i * 3 + 1] = Math.sin(ang) * spreadY * rr * 0.86;
      arrays.burst[i * 3 + 2] = (rnd() - 0.5) * 1.1;
    }
  }

  function ensureSeeds(seed) {
    var rnd = mulberry32(seed ^ 0x1B873593);
    for (var i = 0; i < POOL_SIZE; i++) arrays.seeds[i] = rnd();
  }

  function rebuildForLine(line, lineIndex, nextLine, now, resetCloud) {
    ensurePool();
    var text = String(line && line.text || '').trim();
    var seed = hashString(text + '|' + lineIndex + '|' + window.innerWidth + 'x' + window.innerHeight);
    var sampled = sampleGlyphs(text, lineIndex + 1);
    if (!sampled) return false;

    var hadLine = active.hasLine && !resetCloud;
    if (resetCloud || !hadLine) {
      writeScatterCloud(arrays.from, seed);
      arrays.prevNormX.fill(1.0);
      active.prevProgress = 0;
    } else {
      // 同一批粒子：上一句字形位置 → 新句目标位置；同时保存上一句逐字进度用于颜色渐变。
      arrays.from.set(arrays.to);
      arrays.prevNormX.set(arrays.normX);
      active.prevProgress = active.progress;
    }
    arrays.to.set(sampled.position);
    arrays.normX.set(sampled.normX);
    arrays.sizes.set(sampled.sizes);
    ensureSeeds(seed);
    writeBurst(seed);

    geometry.attributes.position.needsUpdate = true;
    geometry.attributes.aTo.needsUpdate = true;
    geometry.attributes.aBurst.needsUpdate = true;
    geometry.attributes.aSeed.needsUpdate = true;
    geometry.attributes.aNormX.needsUpdate = true;
    geometry.attributes.aPrevNormX.needsUpdate = true;
    geometry.attributes.aSize.needsUpdate = true;

    active.line = line;
    active.lineIndex = lineIndex;
    active.text = text;
    active.nextLine = nextLine;
    active.lineEnd = lineEndFor(line, nextLine);
    active.morph = 0;
    active.progress = 0;
    active.hasLine = true;
    morphCycle += 1;
    builtCount += 1;
    return true;
  }

  // 与 16 号原版流光对齐：普通 LRC 的下一行时间包含间奏，超过正常吐字时长时收束到实际演唱时长。
  var SUNG_SEC_PER_CHAR = 0.34;
  var SUNG_SEC_PER_LATIN = 0.35;
  var SUNG_TAIL_SEC = 0.9;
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

  function progressForLine(line, nextLine, now) {
    var start = Math.max(0, Number(line && line.t) || 0);
    var words = line && Array.isArray(line.words) ? line.words : null;
    if (words && words.length) {
      var units = [];
      var i;
      for (i = 0; i < words.length; i++) {
        var wtxt = String(words[i] && words[i].text || '').trim();
        if (!wtxt) continue;
        var wt = Math.max(start, isFinite(Number(words[i].t)) ? Number(words[i].t) : start);
        var nextW = words[i + 1];
        var nextStart = nextW && Number(nextW.t) > wt ? Number(nextW.t) : 0;
        var wd = Number(words[i].d) > 0 ? Number(words[i].d) : (nextStart ? nextStart - wt : 0);
        if (!(wd > 0)) wd = 0.24;
        wd = Math.max(0.08, wd);
        var count = Array.from ? Array.from(wtxt).length : wtxt.length;
        units.push({ t: wt, d: wd, c: Math.max(1, count) });
      }
      if (units.length) {
        var minT = Infinity, maxT = -Infinity, total = 0;
        for (i = 0; i < units.length; i++) {
          minT = Math.min(minT, units[i].t);
          maxT = Math.max(maxT, units[i].t);
          total += units[i].c;
        }
        // 部分歌词源所有词的 t 相同：按行时长（已按演唱速度收束）重新铺开，避免整行同亮。
        if (units.length > 1 && maxT - minT < 0.05) {
          var sungEnd = lineEndFor(line, nextLine);
          var span = Math.max(0.3, sungEnd - start) * 0.9;
          var accT = 0;
          var cursor = start;
          for (i = 0; i < units.length; i++) {
            var part = units[i].c / Math.max(1, total);
            var partDur = span * part;
            if (now >= cursor + partDur) { accT += part; cursor += partDur; continue; }
            if (now >= cursor) accT += part * clamp((now - cursor) / Math.max(0.01, partDur), 0, 1);
            break;
          }
          return clamp(accT, 0, 1);
        }
        var acc = 0;
        for (var w = 0; w < units.length; w++) {
          var fracW = units[w].c / Math.max(1, total);
          if (now >= units[w].t + units[w].d) { acc += fracW; continue; }
          if (now >= units[w].t) acc += fracW * clamp((now - units[w].t) / units[w].d, 0, 1);
          break;
        }
        return clamp(acc, 0, 1);
      }
    }
    var end = lineEndFor(line, nextLine);
    return clamp((now - start) / Math.max(0.2, end - start), 0, 1);
  }

  function resetAll() {
    lastBuildKey = '';
    lastLineIndex = -1;
    lastLineText = '';
    active.hasLine = false;
    active.line = null;
    active.lineIndex = -1;
    active.text = '';
    active.morph = 1;
    active.progress = 0;
    active.prevProgress = 0;
    setDomHidden(false);
  }

  function update(dt) {
    try {
      styleChecked = true;
      if (!styleOn()) {
        if (points) points.visible = false;
        setDomHidden(false);
        debug.line = '';
        debug.lineIndex = -1;
        debug.morph = 1;
        debug.gather = 1;
        debug.entries = 0;
        debug.built = 0;
        return debug;
      }

      dt = clamp(dt, 0, 0.12);
      var lines = Array.isArray(window.lyricsLines) ? window.lyricsLines : [];
      var token = typeof window.trackSwitchToken !== 'undefined' ? window.trackSwitchToken : 0;
      var tokenChanged = token !== lastToken;
      if (tokenChanged) {
        lastToken = token;
        resetAll();
        forceRebuild = true;
      }

      refreshColors();
      ensurePool();
      points.visible = true;

      var now = host.state ? Number(host.state.positionSec) || 0 : 0;
      // 高亮与逐字进度严格跟随行时间戳（与原版 stageLyricIndexForSeconds 一致）。
      var activeIdx = -1;
      for (var ai = 0; ai < lines.length; ai++) {
        var at = Number(lines[ai] && lines[ai].t) || 0;
        if (at <= now) activeIdx = ai; else break;
      }
      // 粒子变形动画仅提前 0.28s 起步，此时新句进度仍为 0，不会提前高亮。
      var idx = -1;
      for (var i = 0; i < lines.length; i++) {
        var t = Number(lines[i] && lines[i].t) || 0;
        if (t <= now + PARTICLE_LEAD) idx = i; else break;
      }
      var line = idx >= 0 ? lines[idx] : null;
      var nextLine = idx >= 0 ? lines[idx + 1] : null;
      if (line && !String(line.text || '').trim()) line = null;

      if (forceRebuild) {
        forceRebuild = false;
        if (line) {
          resetAll();
          var resetText = String(line.text || '').trim();
          rebuildForLine(line, idx, nextLine, now, true);
          lastBuildKey = idx + '|' + resetText + '|' + window.innerWidth + 'x' + window.innerHeight;
          lastLineIndex = idx;
          lastLineText = resetText;
        } else {
          // 没歌词：保留隐藏状态。
          points.visible = false;
        }
      }

      if (line) {
        var text = String(line.text || '').trim();
        var buildKey = idx + '|' + text + '|' + window.innerWidth + 'x' + window.innerHeight;
        if (buildKey !== lastBuildKey) {
          rebuildForLine(line, idx, nextLine, now, tokenChanged || !active.hasLine);
          lastBuildKey = buildKey;
          lastLineIndex = idx;
          lastLineText = text;
        }
        active.nextLine = nextLine;
        active.lineEnd = lineEndFor(line, nextLine);
        // 预热下一句的粒子时 activeIdx 还停留在上一句，此时新句进度保持 0；到点才开始扫光。
        active.progress = activeIdx === idx ? progressForLine(line, nextLine, now) : 0;
      } else if (active.hasLine) {
        // 间奏：不销毁粒子，只让当前字慢慢淡出；下一句进来时同一批粒子再从原位打散重组。
        active.progress = active.progress;
        active.nextLine = null;
      }

      // 粒子字沿用 380 的像素尺度再收一点（dpr * 0.84）：host.uniforms.uPixel 是星河专用的
      // dpr * 2.1，直接拿来会把组字点画成 2 倍大，字会糊成光团。
      var particlePixel = (Number(host.rendererPixelRatio) || Number(window.devicePixelRatio) || 1.0) * 0.84;

      if (active.hasLine) {
        active.morph = Math.min(1, active.morph + dt / MORPH_DURATION);
      }
      var opacity = 1;
      if (active.hasLine && !line && now > active.lineEnd + 0.6) {
        opacity = clamp(1 - (now - active.lineEnd - 0.6) / 0.5, 0, 1);
      }
      if (!active.hasLine) opacity = 0;

      material.uniforms.uMorph.value = active.morph;
      material.uniforms.uProgress.value = active.progress;
      material.uniforms.uPrevProgress.value = active.prevProgress;
      material.uniforms.uPixel.value = particlePixel;
      material.uniforms.uOpacity.value = opacity;
      points.visible = active.hasLine && opacity > 0.01;

      var domShouldHide = active.hasLine && opacity > 0.02;
      setDomHidden(domShouldHide);

      debug.line = active.hasLine ? active.text : '';
      debug.lineIndex = active.hasLine ? active.lineIndex : -1;
      debug.morph = active.morph;
      debug.gather = active.morph;
      debug.cycle = morphCycle;
      debug.built = builtCount;
      debug.entries = active.hasLine ? 1 : 0;
      debug.error = '';
      return debug;
    } catch (err) {
      debug.error = String(err && err.stack || err);
      setDomHidden(false);
      if (points) points.visible = false;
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
        style: host.fx && host.fx.lyricStyle || 'classic',
        points: debug.points,
        drawCount: debug.drawCount,
        line: debug.line,
        lineIndex: debug.lineIndex,
        morph: debug.morph,
        gather: debug.gather,
        progress: active.progress,
        cycle: debug.cycle,
        entries: debug.entries,
        built: debug.built,
        error: debug.error,
        domHidden: !!(document.documentElement && document.documentElement.classList.contains('pl-particle-on'))
      };
    }
  };
})();