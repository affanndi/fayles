/* Disuntikkan ke music.youtube.com (WebView tersembunyi). Mengendalikan pemutar resmi
   dan melaporkan status ke Fayles lewat YtBridge.state(json). */
(function () {
  if (window.__fy) return;
  var q = new URLSearchParams(location.search);
  var fy = window.__fy = { want: location.pathname === '/watch' ? q.get('v') : null, t0: Date.now(), ended: false };

  // Tetap memutar walau aplikasi di latar belakang.
  try {
    Object.defineProperty(document, 'hidden', { configurable: true, get: function () { return false; } });
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: function () { return 'visible'; } });
  } catch (e) {}
  var stop = function (e) { e.stopImmediatePropagation(); };
  document.addEventListener('visibilitychange', stop, true);
  window.addEventListener('visibilitychange', stop, true);
  window.addEventListener('pagehide', stop, true);
  window.addEventListener('blur', stop, true);

  function P() { return document.getElementById('movie_player'); }
  function V() { return document.querySelector('video'); }

  window.__fyLoad = function (id) {
    fy.want = id; fy.t0 = Date.now(); fy.ended = false;
    var p = P();
    if (p && typeof p.loadVideoById === 'function') {
      try { p.loadVideoById(id); return true; } catch (e) {}
    }
    return false;
  };

  window.__fyCmd = function (c, a) {
    var v = V(), p = P();
    try {
      if (c === 'play') { if (p && p.playVideo) p.playVideo(); else if (v) v.play(); }
      else if (c === 'pause') { if (p && p.pauseVideo) p.pauseVideo(); else if (v) v.pause(); }
      else if (c === 'seek') { if (p && p.seekTo) p.seekTo(a, true); else if (v) v.currentTime = a; }
    } catch (e) {}
  };

  setInterval(function () {
    try {
      var v = V(), p = P(), id = null, st = -2, ad = false;
      if (p) {
        try { var d = p.getVideoData && p.getVideoData(); id = d && d.video_id; } catch (e) {}
        try { st = p.getPlayerState ? p.getPlayerState() : -2; } catch (e) {}
        ad = p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting');
      }
      var you = document.querySelector('ytmusic-you-there-renderer button');
      if (you) you.click();
      var s = {
        t: v ? v.currentTime : 0,
        d: v && isFinite(v.duration) ? v.duration : 0,
        p: v ? !v.paused : false,
        ad: ad, id: id, want: fy.want, st: st
      };
      var er = document.querySelector('.ytp-error-content-wrap-reason, .ytp-error .ytp-error-content');
      if (er && er.offsetParent) s.err = (er.innerText || '').trim().slice(0, 140);
      if (fy.want && !fy.ended && !ad) {
        var moved = id && id !== fy.want && Date.now() - fy.t0 > 8000;
        if (st === 0 || moved || (v && v.ended && id === fy.want)) {
          fy.ended = true; s.ended = true; s.id = fy.want;
          if (moved && v) v.pause();
        }
      }
      if (window.YtBridge) YtBridge.state(JSON.stringify(s));
    } catch (e) {}
  }, 500);
})();
