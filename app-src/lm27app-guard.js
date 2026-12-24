// [앱 전용] 오프라인 모드: 라이브 서버(lm27.party · workers.dev)와 Supabase에 절대 접속하지 않는다
//   index.html <head>의 beta.js 바로 뒤에 들어간다. 안드로이드 앱(Capacitor) 안에서만 켜진다
(() => {
  const C = window.Capacitor;
  if (!(C && C.isNativePlatform && C.isNativePlatform())) return;
  window.LM_APP = 1;
  // 정식 사이트(lm27.party)와 같은 빌드로: 판타지 모드 · v3 경기 엔진 · 'BETA' 표시 없음 (js/beta.js가 lm27.party에서 켜는 것과 같은 값)
  //   이 파일은 beta.js 바로 뒤라 다른 스크립트가 읽기 전에 켜진다. 저장소 키는 바꾸지 않는다 (beta.js도 lm27.party에서는 그대로 둠)
  window.LM_BETA = true; window.LM_SITE = true;
  const BAD = /(^|\.)lm27\.party$|\.workers\.dev$|\.supabase\.co$|\.supabase\.in$/i;
  const bad = u => { try { return BAD.test(new URL(String(u), location.href).hostname); } catch (e) { return false; } };
  const no = u => { console.info('[앱 오프라인] 접속 막음:', String(u)); };
  const WS = window.WebSocket;
  function SafeWS(u, p) { if (bad(u)) { no(u); throw new Error('offline app'); } return p === undefined ? new WS(u) : new WS(u, p); }
  SafeWS.prototype = WS.prototype; ['CONNECTING', 'OPEN', 'CLOSING', 'CLOSED'].forEach(k => { SafeWS[k] = WS[k]; });
  window.WebSocket = SafeWS;
  const f = window.fetch.bind(window);
  window.fetch = (i, o) => { const u = typeof i === 'string' || i instanceof URL ? i : i && i.url; if (bad(u)) { no(u); return Promise.reject(new TypeError('offline app')); } return f(i, o); };
  const open = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function (m, u, ...r) { if (bad(u)) { no(u); throw new Error('offline app'); } return open.call(this, m, u, ...r); };
  if (navigator.sendBeacon) { const sb = navigator.sendBeacon.bind(navigator); navigator.sendBeacon = (u, d) => bad(u) ? (no(u), false) : sb(u, d); }
  try { localStorage.removeItem('lm27.oserver'); } catch (e) {}
})();
