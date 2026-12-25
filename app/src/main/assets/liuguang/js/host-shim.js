// Mineradio「流光」WebView 宿主环境 shim (376)。
// 这里只复刻原版全局状态与少量原版工具函数，不包含任何歌词视觉/动画实现；
// 视觉与动画 100% 来自原样拷贝的 16-folia-classic-lyrics.js / 03-lyrics-star-river.js / css/lyrics.css。
// 来源：ShaoZhige/Mineradio-paused (Tauri 分支)：
//   - clampRange / attachParticleDrawBudget: public/js/modules/00-state/12-particle-budget.js
//   - lyricThreeColor: public/js/modules/02-visual/07-lyrics-palette-text-utils.js:535
//   - makeDotTexture: public/js/modules/02-visual/00-pointer-cover-particles.js:203
//   - scene/camera: public/js/modules/01-scene/00-renderer-quality.js:2-4,
//                   public/js/modules/01-scene/01-orbit-free-camera.js:29-41,56
//   - lyricFontStackForKey: public/js/modules/02-visual/05-lyrics-fonts-texture.js:157
// 许可证：流光相关 AGPL-3.0（源自 Folia by chthollyphile），其余 GPL-3.0。
(function (global) {
  'use strict';

  function clampRange(value, lo, hi) {
    var n = Number(value);
    if (!isFinite(n)) n = lo;
    return Math.max(lo, Math.min(hi, n));
  }

  var state = {
    positionSec: 0,
    playing: false,
    trackDurationSec: 0,
    trackToken: 0,
    trackTitle: '',
    trackArtist: ''
  };

  // 381：Folia 前排主题（浮名 / 心象 / 群唱 / 云阶）通过 URL ?style= 选择；非法值回退 classic。
  var LYRIC_STYLE_WHITELIST = { classic: 1, fume: 1, cadenza: 1, cappella: 1, partita: 1 };
  var requestedLyricStyle = 'classic';
  try {
    var styleParams = new URLSearchParams(global.location && global.location.search || '');
    var styleParam = styleParams.get('style');
    if (styleParam && LYRIC_STYLE_WHITELIST[styleParam]) requestedLyricStyle = styleParam;
  } catch (_) { /* fallthrough */ }

  // 原版默认 fx 值（来自 16-folia-classic-lyrics.js / 03-lyrics-star-river.js 的读取点）
  var fx = {
    lyricStyle: requestedLyricStyle,
    particleLyrics: true,
    lyricGlow: true,
    lyricGlowLinked: true,
    lyricGlowColor: '',
    lyricGlowStrength: 0.28,
    lyricGlowBeat: false,
    lyricGlowParticles: true,
    lyricMotionStyle: 'float',
    lyricMotionSoftness: 0.72,
    lyricLetterSpacing: 0,
    lyricScale: 1,
    lyricOffsetX: 0,
    lyricOffsetY: 0,
    lyricTiltX: 0,
    lyricTiltY: 0,
    lyricFontScale: 1,
    lyricFont: '',
    preset: null
  };

  var stageLyrics = {
    group: null,
    starRiver: null,
    current: null,
    palette: {
      primary: '#eaf3ff',
      highlight: '#ffffff',
      secondary: '#a9d4ff',
      glowColor: '#a9d4ff'
    },
    starRiverWidth: 4.2,
    starRiverHeight: 0.58,
    highBloom: 0.3,
    beatGlow: 0
  };

  var lyricsLines = [];
  var trackSwitchToken = 0;
  var SKULL_PRESET_INDEX = -1;

  // 原版 00-renderer-quality.js:4 与 01-orbit-free-camera.js:29-41,56 的默认机位
  var scene = new THREE.Scene();
  scene.background = null;
  var camera = new THREE.PerspectiveCamera(45, global.innerWidth / global.innerHeight, 0.1, 100);
  camera.position.set(0, 6.6 * Math.sin(0.08), 6.6 * Math.cos(0.08));
  camera.lookAt(0, 0, 0);

  var uniforms = {
    uTime: { value: 0 },
    uPixel: { value: 1 },
    uBass: { value: 0 },
    uBeat: { value: 0 }
  };

  // 原版 00-pointer-cover-particles.js:203-216
  function makeDotTexture() {
    var cv = document.createElement('canvas');
    cv.width = cv.height = 64;
    var ctx = cv.getContext('2d');
    var g = ctx.createRadialGradient(32, 32, 0, 32, 32, 31);
    g.addColorStop(0.00, 'rgba(255,255,255,0.96)');
    g.addColorStop(0.42, 'rgba(255,255,255,0.78)');
    g.addColorStop(0.72, 'rgba(255,255,255,0.22)');
    g.addColorStop(1.00, 'rgba(255,255,255,0)');
    ctx.fillStyle = g;
    ctx.fillRect(0, 0, 64, 64);
    var tex = new THREE.CanvasTexture(cv);
    tex.minFilter = THREE.LinearFilter;
    tex.magFilter = THREE.LinearFilter;
    return tex;
  }
  var dotTexture = makeDotTexture();

  // 原版 07-lyrics-palette-text-utils.js:535-546
  function lyricThreeColor(css, fallback, minLum) {
    var c = new THREE.Color();
    try { c.set(css || fallback || '#d6f8ff'); }
    catch (e) {
      try { c.set(fallback || '#d6f8ff'); } catch (e2) { /* ignore */ }
    }
    var lum = c.r * 0.299 + c.g * 0.587 + c.b * 0.114;
    var floor = minLum == null ? 0.34 : minLum;
    if (lum < floor) {
      var lift = floor - lum;
      c.r = Math.min(1, c.r + lift);
      c.g = Math.min(1, c.g + lift);
      c.b = Math.min(1, c.b + lift);
    }
    return c;
  }

  // 按屏幕面积缩放粒子预算；380 提高星河密度（基准 1800 颗，竖屏下限 0.9 → 约 1620 颗）
  function particleBudgetHeadroom() {
    var area = global.innerWidth * global.innerHeight;
    return clampRange(area / (1080 * 1920), 0.9, 1.35);
  }

  // 原版 12-particle-budget.js:123-145,149-185 的简化（无运行时画质切换）
  function particleGeometryCount(geometry) {
    if (!geometry) return 0;
    if (geometry.userData && Number(geometry.userData.count) > 0) return Math.floor(Number(geometry.userData.count));
    var attrs = geometry.attributes || null;
    if (attrs) {
      for (var key in attrs) {
        if (attrs[key] && Number(attrs[key].count) > 0) return Math.floor(Number(attrs[key].count));
      }
    }
    return 0;
  }
  function attachParticleDrawBudget(points, baseCount) {
    if (!points || !points.geometry || typeof points.geometry.setDrawRange !== 'function') return points;
    var capacity = particleGeometryCount(points.geometry);
    var cap = Math.min(Math.round(Number(baseCount) || capacity), capacity);
    points.geometry.setDrawRange(0, Math.max(0, cap));
    points.detachParticleBudget = function () { /* no dynamic budget refreshers */ };
    return points;
  }

  // 16-folia-classic-lyrics.js 的全局取值器
  function getPlaybackCurrentSeconds() { return state.positionSec; }
  function getAdjustedLyricPlaybackTime(seconds) { return Number(seconds) || 0; }
  function stageLyricIndexForSeconds(now) {
    var idx = -1;
    for (var i = 0; i < lyricsLines.length; i++) {
      if (Number(lyricsLines[i].t) <= now) idx = i;
      else break;
    }
    return idx;
  }
  function lyricFontStackForKey() {
    return 'Inter,"Noto Sans SC","HarmonyOS Sans SC","PingFang SC","Noto Serif SC",Arial,sans-serif';
  }
  function lyricTranslationScaleValue() { return 1; }
  function lyricTranslationOpacityValue() { return 1; }
  function lyricTranslationGapValue() { return 1; }
  function lyricTranslationLayoutActive() { return true; }

  function applyPalette(p) {
    if (!p) return;
    stageLyrics.palette.primary = p.primary || stageLyrics.palette.primary;
    stageLyrics.palette.highlight = p.highlight || stageLyrics.palette.highlight;
    stageLyrics.palette.secondary = p.secondary || stageLyrics.palette.secondary;
    stageLyrics.palette.glowColor = p.glowColor || stageLyrics.palette.glowColor;
    fx.lyricGlowColor = stageLyrics.palette.glowColor;
  }

  global.__liuguangHost = {
    state: state,
    fx: fx,
    stageLyrics: stageLyrics,
    uniforms: uniforms,
    scene: scene,
    camera: camera,
    dotTexture: dotTexture,
    getLyrics: function () { return lyricsLines; },
    setLyrics: function (lines) {
      lyricsLines = Array.isArray(lines) ? lines : [];
      global.lyricsLines = lyricsLines;
      state.positionSec = 0;
      trackSwitchToken += 1;
      global.trackSwitchToken = trackSwitchToken;
      stageLyrics.current = null;
    },
    setTrackInfo: function (title, artist) {
      state.trackTitle = String(title || '');
      state.trackArtist = String(artist || '');
    },
    setPosition: function (seconds) {
      state.positionSec = Math.max(0, Number(seconds) || 0);
    },
    setPlaying: function (playing) { state.playing = !!playing; },
    setPalette: applyPalette,
    setFx: function (patch) {
      if (!patch || typeof patch !== 'object') return;
      Object.keys(patch).forEach(function (k) { fx[k] = patch[k]; });
    }
  };

  // 原版 16/03 模块在同全局作用域里直接引用这些标识符
  global.clampRange = clampRange;
  global.scene = scene;
  global.camera = camera;
  global.uniforms = uniforms;
  global.dotTexture = dotTexture;
  global.stageLyrics = stageLyrics;
  global.fx = fx;
  global.lyricsLines = lyricsLines;
  global.trackSwitchToken = trackSwitchToken;
  global.LYRIC_STYLE_WHITELIST = LYRIC_STYLE_WHITELIST;
  global.SKULL_PRESET_INDEX = SKULL_PRESET_INDEX;
  global.lyricThreeColor = lyricThreeColor;
  global.particleBudgetHeadroom = particleBudgetHeadroom;
  global.attachParticleDrawBudget = attachParticleDrawBudget;
  global.getPlaybackCurrentSeconds = getPlaybackCurrentSeconds;
  global.getAdjustedLyricPlaybackTime = getAdjustedLyricPlaybackTime;
  global.stageLyricIndexForSeconds = stageLyricIndexForSeconds;
  global.lyricFontStackForKey = lyricFontStackForKey;
  global.lyricTranslationScaleValue = lyricTranslationScaleValue;
  global.lyricTranslationOpacityValue = lyricTranslationOpacityValue;
  global.lyricTranslationGapValue = lyricTranslationGapValue;
  global.lyricTranslationLayoutActive = lyricTranslationLayoutActive;
})(window);
