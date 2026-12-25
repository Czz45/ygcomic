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
    var dpr = Math.min(globalThis.devicePixelRatio || 1, 1.35);
    renderer.setPixelRatio(dpr);
    renderer.setSize(window.innerWidth, window.innerHeight, false);
    host.uniforms.uPixel.value = dpr;
    createLyricsParticles();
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
      host.uniforms.uPixel.value = renderer.getPixelRatio();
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
    host.stageLyrics.current = idx >= 0
      ? { userData: { lyric: { textWorldW: 4.2, textWorldH: 0.58 } } }
      : null;
    if (typeof updateLyricStarRiver === 'function') updateLyricStarRiver(dt);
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
    debugState: function () {
      return {
        lineCount: window.lyricsLines.length,
        position: host.state.positionSec,
        token: window.trackSwitchToken,
        error: webglError || window.__foliaLastError || '',
        hasStarRiver: !!host.stageLyrics.starRiver,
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
