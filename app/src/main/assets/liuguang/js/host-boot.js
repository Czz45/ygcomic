// Mineradio「流光」WebView 启动与 JS Bridge (376)。
// 只负责初始化原版 03-lyrics-star-river.js 所需的 WebGL 场景、逐帧推进 uniforms 与
// 把 YGComic 播放状态转发给原版 16-folia-classic-lyrics.js；不重写任何视觉效果。
(function () {
  'use strict';
  var host = window.__liuguangHost;
  var canvas = document.getElementById('gl-canvas');
  var renderer = null;
  var webglError = null;
  try {
    if (!canvas) throw new Error('missing #gl-canvas');
    if (typeof THREE === 'undefined' || !THREE.WebGLRenderer) throw new Error('three.js not loaded');
    renderer = new THREE.WebGLRenderer({
      canvas: canvas, alpha: true, antialias: false, powerPreference: 'high-performance'
    });
    var gl = renderer.getContext && renderer.getContext();
    if (!gl || (typeof gl.isContextLost === 'function' && gl.isContextLost())) {
      throw new Error('WebGL context unavailable');
    }
    // 380：粒子组字需要更清晰的字形采样，WebView 渲染倍率上限 1.35 → 2.0（只多 1.6k 个点，开销可忽略）。
    var dpr = Math.min(globalThis.devicePixelRatio || 1, 2.0);
    renderer.setPixelRatio(dpr);
    host.rendererPixelRatio = dpr;
    renderer.setSize(window.innerWidth, window.innerHeight, false);
    // 原版点径按桌面像素比调校；WebView 把 pixelRatio 限制到 1.35 后点只剩 1~2px，放大 2.1 倍保证可见。
    host.uniforms.uPixel.value = dpr * 2.1;
    createLyricsParticles();
    // 原版 03-lyrics-star-river.js:107 把星河挂在 stageLyrics.group 下，
    // 而 16-folia-classic-lyrics.js:706-718 逐帧隐藏该 group 以改用 DOM 逐词歌词；
    // Three.js 父节点 visible=false 会连带隐藏所有子节点，导致 420 颗粒子完全不可见。
    // 仅将星河节点重挂到 scene，保留原版 shader / 时序 / 透明度 / 位置逻辑不变。
    var river = host.stageLyrics.starRiver;
    if (river) host.scene.add(river);
  } catch (err) {
    renderer = null;
    webglError = 'webgl: ' + String(err && err.message || err);
    reportError(webglError);
  }
  if (canvas) {
    canvas.addEventListener('webglcontextlost', function (e) {
      e.preventDefault();
      renderer = null;
      reportError('webgl: context lost');
    });
  }

  window.addEventListener('resize', function () {
    var w = window.innerWidth, h = window.innerHeight;
    host.camera.aspect = w / h;
    host.camera.updateProjectionMatrix();
    if (renderer) {
      renderer.setSize(w, h, false);
      host.rendererPixelRatio = renderer.getPixelRatio();
      host.uniforms.uPixel.value = renderer.getPixelRatio() * 2.1;
    }
  });

  var last = performance.now();
  function loop(now) {
    if (!renderer) return;
    requestAnimationFrame(loop);
    var dt = Math.min(0.05, Math.max(0, (now - last) / 1000));
    last = now;
    var u = host.uniforms;
    u.uTime.value += dt;
    if (host.state.playing) {
      u.uBass.value = 0.22 + 0.10 * Math.sin(u.uTime.value * 2.4);
      u.uBeat.value = Math.pow(Math.max(0, Math.sin(u.uTime.value * 3.2)), 6) * 0.6;
    } else {
      u.uBass.value = 0;
      u.uBeat.value = 0;
    }
    host.stageLyrics.highBloom = 0.3 + u.uBeat.value * 0.2;
    host.stageLyrics.beatGlow = u.uBeat.value;
    var idx = stageLyricIndexForSeconds(host.state.positionSec);
    // 无歌词/未加载歌词时保留一个稳定基线尺寸，避免原版 03:131-134 把星河透明度衰减到 0。
    // 有歌词时仍由原版 updateLyricStarRiver 逐词发光跟随驱动。
    host.stageLyrics.current = idx >= 0
      ? { userData: { lyric: { textWorldW: 4.2, textWorldH: 0.58 } } }
      : { userData: { lyric: { textWorldW: 3.4, textWorldH: 0.58 } } };
    if (typeof updateLyricStarRiver === 'function') updateLyricStarRiver(dt);
    if (window.LiuguangParticleLyrics && typeof window.LiuguangParticleLyrics.update === 'function') {
      window.LiuguangParticleLyrics.update(dt);
    }
    if (window.LiuguangFoliaThemes && typeof window.LiuguangFoliaThemes.update === 'function') {
      window.LiuguangFoliaThemes.update(dt);
    }
    var river = host.stageLyrics.starRiver;
    if (river && river.material && river.material.uniforms && fx.lyricGlowParticles !== false
        && fx.preset !== SKULL_PRESET_INDEX) {
      var uOpacity = river.material.uniforms.uOpacity;
      // 原版桌面透明度在手机暗底上过淡（实测峰值 <20/255），保留逐词高光/节拍叠加的同时抬高可见下限。
      var minOpacity = idx >= 0 ? 0.82 : 0.86;
      if (uOpacity && uOpacity.value < minOpacity) uOpacity.value = minOpacity;
      river.visible = true;
    }
    if (renderer) renderer.render(host.scene, host.camera);
  }
  if (renderer) requestAnimationFrame(loop);

  function parse(json) {
    return typeof json === 'string' ? JSON.parse(json) : json;
  }

  window.LiuguangBridge = {
    setLyrics: function (json) {
      try { host.setLyrics(parse(json)); }
      catch (err) { reportError('setLyrics: ' + err); }
    },
    setPosition: function (seconds) {
      try { host.setPosition(Number(seconds)); }
      catch (err) { reportError('setPosition: ' + err); }
    },
    setPlaying: function (playing) { host.setPlaying(!!playing); },
    setPalette: function (json) {
      try { host.setPalette(parse(json)); }
      catch (err) { reportError('setPalette: ' + err); }
    },
    setFx: function (json) {
      try { host.setFx(parse(json)); }
      catch (err) { reportError('setFx: ' + err); }
    },
    setTrackInfo: function (title, artist) {
      try { host.setTrackInfo(title, artist); }
      catch (err) { reportError('setTrackInfo: ' + err); }
    },
    debugState: function () {
      return {
        lineCount: window.lyricsLines.length,
        position: host.state.positionSec,
        lyricStyle: fx.lyricStyle || 'classic',
        trackTitle: host.state.trackTitle || '',
        token: window.trackSwitchToken,
        error: webglError || window.__foliaLastError || '',
        hasStarRiver: !!host.stageLyrics.starRiver,
        starRiverInScene: !!(host.stageLyrics.starRiver && host.stageLyrics.starRiver.parent === host.scene),
        starRiverVisible: !!(host.stageLyrics.starRiver && host.stageLyrics.starRiver.visible),
        starRiverOpacity: host.stageLyrics.starRiver && host.stageLyrics.starRiver.material
          && host.stageLyrics.starRiver.material.uniforms
          ? host.stageLyrics.starRiver.material.uniforms.uOpacity.value : 0,
        starRiverDrawCount: host.stageLyrics.starRiver && host.stageLyrics.starRiver.geometry
          && host.stageLyrics.starRiver.geometry.drawRange
          ? host.stageLyrics.starRiver.geometry.drawRange.count : 0,
        starRiverRenderedPoints: renderer && renderer.info && renderer.info.render
          ? renderer.info.render.points : -1,
        particleLyrics: window.LiuguangParticleLyrics && window.LiuguangParticleLyrics.debugState
          ? window.LiuguangParticleLyrics.debugState() : null,
        foliaTheme: window.LiuguangFoliaThemes && window.LiuguangFoliaThemes.debugState
          ? window.LiuguangFoliaThemes.debugState() : null,
        words: typeof window.__mineradioFoliaWords === 'function' ? window.__mineradioFoliaWords() : []
      };
    }
  };

  function reportError(msg) {
    if (window.LiuguangNative && window.LiuguangNative.onError) window.LiuguangNative.onError(msg);
  }

  // WebGL 初始化失败时绝不报 ready，让原生侧显示可见降级提示而非空白舞台
  if (!webglError && renderer && window.LiuguangNative && window.LiuguangNative.onReady) {
    window.LiuguangNative.onReady();
  }
})();
