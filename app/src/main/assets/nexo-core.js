(function () {
  'use strict';

  var S = {
    seq: 0,
    logs: [],
    logTags: [],
    logFilter: { level: 'all', tag: 'all', q: '', pause: false, auto: true, debug: true },
    cfg: {},
    catalog: { hosts: {}, models: {} },
    stats: {},
    tiktok: [],
    tiktokAccount: null,
    seedream: { tasks: [], active: 0, credits: {} },
    youtube: { analyzing: false, analysisError: '', analysis: null, tasks: [] },
    tab: 'home',
    setSub: 'geral',
    permission: true,
    pollMs: 1000,
    polling: false,
    pollTimer: null,
    sig: {},
    thumbCache: new Map(),
    fileLists: {},
    prompts: [],
    promptsShown: false,
    refs: [],
    srHost: 'kie',
    srModel: '',
    srParams: {},
    ttCheckUser: '',
    ttCheckLines: [],
    ttHistoryItems: [],
    ytMode: 'nexo',
    ytAudioOnly: false,
    ytVideoId: '',
    ytAudioId: '',
    ytHeight: 1080,
    ytTrimStart: '',
    ytTrimEnd: '',
    ytRenderedAnalysisId: '',
    ytSig: '',
    toastTimer: null,
    remoteThumbTried: {}
  };

  var NX = {
    S: S,
    $: function (id) { return document.getElementById(id); }
  };
  var App = window.App = {};

  function esc(s) {
    if (s === null || s === undefined) return '';
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }
  function arg(s) {
    return esc(encodeURIComponent(String(s === null || s === undefined ? '' : s)).replace(/'/g, '%27'));
  }
  function fmtSize(b) {
    b = Number(b) || 0;
    if (b < 1024) return b + ' B';
    if (b < 1024 * 1024) return (b / 1024).toFixed(b < 10240 ? 1 : 0) + ' KB';
    if (b < 1024 * 1024 * 1024) return (b / (1024 * 1024)).toFixed(1) + ' MB';
    return (b / (1024 * 1024 * 1024)).toFixed(2) + ' GB';
  }
  function fmtDur(sec) {
    sec = Math.max(0, Math.floor(Number(sec) || 0));
    var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60;
    function p(n) { return n < 10 ? '0' + n : '' + n; }
    return h > 0 ? (h + ':' + p(m) + ':' + p(s)) : (m + ':' + p(s));
  }
  function fmtElapsed(ms) {
    ms = Math.max(0, Number(ms) || 0);
    var sec = Math.floor(ms / 1000), h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60;
    if (h > 0) return h + 'h ' + (m < 10 ? '0' + m : m) + 'm';
    if (m > 0) return m + 'm ' + (s < 10 ? '0' + s : s) + 's';
    return s + 's';
  }
  function fmtSpeed(bps) {
    bps = Number(bps) || 0;
    if (bps <= 0) return '';
    return fmtSize(bps) + '/s';
  }
  function cleanUser(raw) {
    var s = String(raw || '').trim();
    while (s.charAt(0) === '@') s = s.substring(1);
    s = s.replace(/^https?:\/\/(www\.)?tiktok\.com\/@?/i, '');
    s = s.replace(/[\/?#].*$/, '');
    s = s.replace(/[^A-Za-z0-9._-]/g, '');
    return s;
  }
  function toast(msg) {
    var el = NX.$('toast');
    if (!el) return;
    el.textContent = String(msg === null || msg === undefined ? '' : msg);
    el.classList.add('show');
    if (S.toastTimer) clearTimeout(S.toastTimer);
    S.toastTimer = setTimeout(function () { el.classList.remove('show'); }, 2400);
  }
  function paint(id, html) {
    if (S.sig[id] === html) return false;
    S.sig[id] = html;
    var el = document.getElementById(id);
    if (el) el.innerHTML = html;
    return true;
  }
  function parseJson(raw) {
    try { return JSON.parse(raw); } catch (e) { return null; }
  }
  function act(name, payload) {
    var raw = Nexo.action(name, JSON.stringify(payload || {}));
    var res = parseJson(raw);
    if (!res) throw new Error('resposta inválida do app');
    if (res.ok === false) throw new Error(res.error || 'falhou');
    return res;
  }
  function refreshCfg() {
    try {
      var cfg = parseJson(Nexo.getConfig());
      if (cfg) {
        S.cfg = cfg;
        S.pollMs = Math.max(400, Math.min(10000, Number(cfg.dev_poll_ms) || 1000));
      }
    } catch (e) { }
  }
  function renderTtCheck() {
    var el = NX.$('tt-check-result');
    if (!el) return;
    if (!S.ttCheckUser) return;
    if (!S.ttCheckLines.length) {
      el.innerHTML = 'Consultando @' + esc(S.ttCheckUser) + '…';
      return;
    }
    el.innerHTML = S.ttCheckLines.map(function (x) { return esc(x); }).join('<br>');
  }

  NX.esc = esc; NX.arg = arg; NX.fmtSize = fmtSize; NX.fmtDur = fmtDur; NX.fmtElapsed = fmtElapsed;
  NX.fmtSpeed = fmtSpeed; NX.cleanUser = cleanUser; NX.toast = toast; NX.paint = paint; NX.act = act;
  NX.parseJson = parseJson; NX.refreshCfg = refreshCfg; NX.renderTtCheck = renderTtCheck;
  NX.clamp = function (v, a, b) { v = Number(v); if (!isFinite(v)) v = a; return Math.max(a, Math.min(b, v)); };
  NX.safe = function (fn, fallback) { try { var r = fn(); return r === undefined ? fallback : r; } catch (e) { return fallback; } };
  NX.getCfg = function (k, d) { var v = S.cfg ? S.cfg[k] : undefined; return v === undefined || v === null ? d : v; };
  NX.boolCfg = function (k, d) {
    var v = S.cfg ? S.cfg[k] : undefined;
    if (v === undefined || v === null) return d;
    if (typeof v === 'boolean') return v;
    var s = String(v).trim().toLowerCase();
    return s === 'true' || s === '1' || s === 'yes' || s === 'on' || s === 'sim';
  };
  NX.statCard = function (k, v, s, cls) {
    return '<div class="stat ' + (cls || '') + '"><div class="k">' + esc(k) + '</div><div class="v">' + esc(v) +
      '</div>' + (s ? '<div class="s">' + esc(s) + '</div>' : '') + '</div>';
  };
  NX.btn = function (label, onclick, cls) {
    return '<button class="btn ' + (cls || 'sm') + '" onclick="' + onclick + '">' + esc(label) + '</button>';
  };

  // ------------------------------------------------------------------ thumbs

  NX.getThumb = function (path, size) {
    if (!path) return '';
    var key = size + ':' + path;
    if (S.thumbCache.has(key)) return S.thumbCache.get(key);
    var url = '';
    try { url = Nexo.getThumb(path, size) || ''; } catch (e) { url = ''; }
    S.thumbCache.set(key, url);
    if (S.thumbCache.size > 140) {
      var firstKey = S.thumbCache.keys().next().value;
      S.thumbCache.delete(firstKey);
    }
    return url;
  };

  // Loads local/thumb lazily for elements with [data-thumb] inside root.
  NX.hydrateThumbs = function (root, limit) {
    if (!root) return;
    var els = root.querySelectorAll('[data-thumb]:not([data-loaded])');
    var n = 0;
    for (var i = 0; i < els.length && n < (limit || 12); i++) {
      var el = els[i];
      el.setAttribute('data-loaded', '1');
      n++;
      var path = el.getAttribute('data-thumb');
      var size = parseInt(el.getAttribute('data-tsize') || '280', 10);
      var url = NX.getThumb(path, size);
      if (url) {
        if (el.tagName === 'IMG') el.src = url;
        else {
          var img = document.createElement('img');
          img.alt = '';
          img.src = url;
          el.insertBefore(img, el.firstChild);
        }
      } else if (el.tagName !== 'IMG') {
        el.textContent = el.getAttribute('data-icon') || '▣';
      }
    }
  };

  // Remote thumbnails (YouTube) fetched through Java so there is no mixed/referrer issue.
  NX.hydrateRemoteThumbs = function (root) {
    if (!root) return;
    var els = root.querySelectorAll('img[data-rthumb]:not([data-loaded])');
    for (var i = 0; i < els.length; i++) {
      (function (img) {
        img.setAttribute('data-loaded', '1');
        var key = 'r:' + img.getAttribute('data-rthumb');
        if (S.remoteThumbTried[key]) return;
        S.remoteThumbTried[key] = true;
        // remote thumbnails are optional: try direct URL in WebView first
        var u = img.getAttribute('data-rthumb');
        img.onerror = function () { img.style.display = 'none'; };
        img.src = u;
      })(els[i]);
    }
  };

  // ------------------------------------------------------------------ polling

  function poll() {
    if (S.polling) return;
    S.polling = true;
    var next = S.pollMs;
    try {
      var d = parseJson(Nexo.poll(S.seq || 0));
      if (d) {
        if (d.logs && d.logs.length) {
          ingestLogs(d.logs);
          var last = d.logs[d.logs.length - 1];
          if (d.logs.length >= 300) { S.seq = last.seq || S.seq; next = 60; }
          else S.seq = Math.max(S.seq, Number(d.seq) || 0, Number(last.seq) || 0);
        } else if (d.seq !== undefined) {
          S.seq = Math.max(S.seq, Number(d.seq) || 0);
        }
        if (d.tiktok) S.tiktok = d.tiktok;
        if (d.tiktokAccount) S.tiktokAccount = d.tiktokAccount;
        if (d.seedream) S.seedream = d.seedream;
        if (d.youtube) S.youtube = d.youtube;
        if (d.stats) {
          S.stats = d.stats;
          S.permission = !!d.stats.allFiles;
        }
        var active = S.tab;
        if (active === 'home') { updateHome(); }
        else if (active === 'tiktok') { App.updateTikTok && App.updateTikTok(); }
        else if (active === 'seedream') { App.updateSeedream && App.updateSeedream(); }
        else if (active === 'youtube') { App.updateYoutube && App.updateYoutube(); }
        else if (active === 'settings' && S.setSub === 'dev') { App.updateDevStats && App.updateDevStats(); }
        if (S.tab === 'settings' && S.setSub !== 'dev' && false) { /* noop */ }
      }
    } catch (e) {
      if (window.console && console.warn) console.warn('poll', e);
    } finally {
      S.polling = false;
      S.pollTimer = setTimeout(poll, next);
    }
  }

  function ingestLogs(logs) {
    var added = [];
    for (var i = 0; i < logs.length; i++) {
      var l = logs[i];
      if (!l) continue;
      S.logs.push(l);
      added.push(l);
      if (App.onNewLog) NX.safe(function () { App.onNewLog(l); });
    }
    if (S.logs.length > 2600) S.logs.splice(0, S.logs.length - 2600);
    if (isDevVisible()) appendConsole(added);
    if (S.tab === 'home') updateHomeLogs();
  }

  // ------------------------------------------------------------------ logs UI

  function isDevVisible() {
    return S.tab === 'settings' && S.setSub === 'dev';
  }

  function ensureLogTags(newLogs) {
    var changed = false;
    for (var i = 0; i < newLogs.length; i++) {
      var t = newLogs[i].tag || '';
      if (S.logTags.indexOf(t) < 0) { S.logTags.push(t); changed = true; }
    }
    if (changed) {
      S.logTags.sort();
      var sel = NX.$('log-tag');
      if (sel) {
        var cur = S.logFilter.tag;
        var html = '<option value="all">todas as tags</option>';
        for (var j = 0; j < S.logTags.length; j++) {
          var tag = S.logTags[j];
          html += '<option value="' + esc(tag) + '"' + (tag === cur ? ' selected' : '') + '>' + esc(tag || '(sem tag)') + '</option>';
        }
        sel.innerHTML = html;
        if (S.logTags.indexOf(cur) < 0 && cur !== 'all') {
          S.logFilter.tag = 'all';
          sel.value = 'all';
        } else sel.value = cur;
      }
    }
  }

  function logPass(l) {
    var f = S.logFilter;
    var lvl = l.lvl || 'info';
    if (!f.debug && lvl === 'debug') return false;
    if (f.level !== 'all' && lvl !== f.level) return false;
    if (f.tag !== 'all' && (l.tag || '') !== f.tag) return false;
    if (f.q) {
      var hay = ((l.msg || '') + ' ' + (l.tag || '')).toLowerCase();
      if (hay.indexOf(f.q) < 0) return false;
    }
    return true;
  }

  function lineEl(l) {
    var div = document.createElement('div');
    var lvl = l.lvl || 'info';
    div.className = 'log-line ' + lvl;
    var t = document.createElement('span'); t.className = 'lt'; t.textContent = l.t || '';
    var tag = document.createElement('span'); tag.className = 'ltag'; tag.textContent = l.tag || '-';
    var msg = document.createElement('span'); msg.className = 'lmsg'; msg.textContent = l.msg || '';
    div.appendChild(t); div.appendChild(tag); div.appendChild(msg);
    return div;
  }

  function setLogCount(txt) {
    var c = NX.$('log-count');
    if (c) c.textContent = txt;
  }

  function appendConsole(added) {
    var f = S.logFilter;
    ensureLogTags(added);
    if (f.pause) return;
    var box = NX.$('log-console');
    if (!box) return;
    var frag = document.createDocumentFragment();
    var count = 0;
    for (var i = 0; i < added.length; i++) {
      if (!logPass(added[i])) continue;
      frag.appendChild(lineEl(added[i]));
      count++;
    }
    if (!count) {
      setLogCount(box.children.length + ' / ' + S.logs.length);
      return;
    }
    box.appendChild(frag);
    while (box.children.length > 1600) box.removeChild(box.firstChild);
    setLogCount(box.children.length + ' / ' + S.logs.length);
    if (f.auto) box.scrollTop = box.scrollHeight;
  }

  function renderConsole() {
    ensureLogTags(S.logs);
    var box = NX.$('log-console');
    if (!box) return;
    var start = Math.max(0, S.logs.length - 1600);
    var frag = document.createDocumentFragment();
    var count = 0;
    for (var i = start; i < S.logs.length; i++) {
      if (!logPass(S.logs[i])) continue;
      frag.appendChild(lineEl(S.logs[i]));
      count++;
    }
    box.textContent = '';
    box.appendChild(frag);
    setLogCount(count + ' / ' + S.logs.length);
    if (S.logFilter.auto) box.scrollTop = box.scrollHeight;
  }

  function readLogFilter() {
    var lvl = NX.$('log-level'), tag = NX.$('log-tag'), q = NX.$('log-q');
    var pause = NX.$('log-pause'), auto = NX.$('log-auto'), dbg = NX.$('log-debug');
    S.logFilter.level = lvl ? lvl.value : 'all';
    S.logFilter.tag = tag ? tag.value : 'all';
    S.logFilter.q = q ? q.value.trim().toLowerCase() : '';
    S.logFilter.pause = pause ? !!pause.checked : false;
    S.logFilter.auto = auto ? !!auto.checked : true;
    S.logFilter.debug = dbg ? !!dbg.checked : true;
  }

  NX.renderConsole = renderConsole;
  NX.resetLogsView = function () {
    S.logs = [];
    S.logTags = [];
    S.logFilter.tag = 'all';
    var sel = NX.$('log-tag');
    if (sel) sel.innerHTML = '<option value="all">todas as tags</option>';
    renderConsole();
  };

  // ------------------------------------------------------------------ home

  function statsFullHtml(st) {
    var cfg = S.cfg || {};
    var activeTt = 0, activeSr = (S.seedream && S.seedream.active) || 0, activeYt = 0;
    (S.tiktok || []).forEach(function (x) { if (x.active) activeTt++; });
    (S.youtube.tasks || []).forEach(function (t) { if (t.status === 'running' || t.status === 'queued') activeYt++; });
    var memPct = st.memMaxMb ? Math.round(st.memUsedMb * 100 / st.memMaxMb) : 0;
    var freeCls = st.storageFreeMb < 500 ? 'bad' : (st.storageFreeMb < 2000 ? 'warn' : 'ok');
    var html = '';
    html += NX.statCard('Memória', (st.memUsedMb || 0) + ' MB', 'limite ' + (st.memMaxMb || 0) + ' MB • ' + memPct + '%', memPct > 85 ? 'warn' : '');
    html += NX.statCard('Armazenamento livre', st.storageFreeText || (st.storageFreeMb + ' MB'),
      (st.storageFreeMb || 0) + ' MB de ' + (st.storageTotalMb || 0) + ' MB', freeCls);
    html += NX.statCard('Tarefas ativas', st.activeTasks || 0,
      activeTt + ' TikTok • ' + activeSr + ' Seedream • ' + activeYt + ' YouTube', (st.activeTasks || 0) > 0 ? 'accent' : '');
    html += NX.statCard('FFmpeg', st.ffmpeg ? 'pronto' : 'ausente', st.ffmpegVersion || 'sem versão', st.ffmpeg ? 'ok' : 'bad');
    html += NX.statCard('Acesso a arquivos', st.allFiles ? 'total' : 'limitado',
      st.allFiles ? (st.publicDir || cfg.out_tiktok_dir || '') : (st.fallbackDir || 'pasta do app'), st.allFiles ? 'ok' : 'warn');
    html += NX.statCard('App', 'v' + (st.version || '1.0.0'), 'aberto há ' + fmtElapsed(st.uptimeMs || 0));
    return html;
  }
  NX.statsFullHtml = statsFullHtml;

  function updateHomeLogs() {
    var el = NX.$('home-logs');
    if (!el) return;
    var lines = [];
    var start = Math.max(0, S.logs.length - 9);
    for (var i = start; i < S.logs.length; i++) {
      var l = S.logs[i];
      var lvl = l.lvl || 'info';
      var mark = lvl === 'error' ? '✕' : lvl === 'warn' ? '!' : lvl === 'debug' ? '·' : '›';
      lines.push((l.t || '--:--:--') + ' ' + mark + ' [' + (l.tag || '-') + '] ' + (l.msg || ''));
    }
    var text = lines.length ? lines.join('\n') : 'sem linhas de log ainda';
    if (S.sig['home-logs'] !== text) {
      S.sig['home-logs'] = text;
      el.textContent = text;
    }
  }

  function activeItemHtml(dot, title, badge, sub) {
    return '<div class="item"><div class="item-h"><div class="item-title"><span class="dot ' + dot + '"></span> ' + esc(title) +
      '</div><span class="badge">' + esc(badge) + '</span></div><div class="item-sub">' + esc(sub) + '</div></div>';
  }

  function updateHome() {
    var st = S.stats || {};
    paint('home-stats', statsFullHtml(st));
    var items = [];
    (S.tiktok || []).forEach(function (s) {
      if (!s.active) return;
      items.push(activeItemHtml(s.recording ? 'rec' : (s.live ? 'on' : 'wait'), 'TikTok @' + s.user,
        s.recording ? 'gravando' : (s.live ? 'ao vivo' : 'aguardando'),
        s.phase + (s.sessionBytes ? ' • ' + fmtSize(s.sessionBytes) : '') + (s.loop ? ' • plantão' : '')));
    });
    (S.seedream.tasks || []).forEach(function (t) {
      if (t.status !== 'running' && t.status !== 'queued') return;
      items.push(activeItemHtml('on', 'Seedream • ' + (t.modelLabel || t.modelKey || ''),
        t.status === 'running' ? ((t.progress || 0) + '%') : 'fila', (t.phase || '') + (t.host ? ' • ' + t.host : '')));
    });
    (S.youtube.tasks || []).forEach(function (t) {
      if (t.status !== 'running' && t.status !== 'queued') return;
      items.push(activeItemHtml('on', 'YouTube • ' + (t.title || 'download'),
        t.progress > 0 ? (Math.min(100, t.progress) + '%') : 'rodando', (t.phase || '') + ' • ' + (t.qualityLabel || t.mode || '')));
    });
    var html = items.length ? items.join('') : '<div class="empty">Nada rodando agora.</div>';
    paint('home-active', html);
    var ac = NX.$('home-active-count');
    if (ac) ac.textContent = items.length ? (items.length + ' em execução') : '';
    var banner = NX.$('perm-banner');
    if (banner) banner.classList.toggle('hidden', !!S.permission);
    var top = NX.$('topstat');
    if (top && st.version) {
      var ttN = 0; (S.tiktok || []).forEach(function (x) { if (x.active) ttN++; });
      top.textContent = 'v' + st.version + ' • ' + (st.activeTasks || 0) + ' ativa(s) • ' + (st.storageFreeMb || 0) + ' MB livres';
    }
    updateHomeLogs();
  }

  // ------------------------------------------------------------------ output files

  function outputPrefix(which) {
    return which === 'tiktok' ? 'tiktok' : which === 'youtube' ? 'youtube' : 'seedream';
  }

  function fileIcon(kind) {
    return kind === 'video' ? '▶' : kind === 'image' ? '▣' : kind === 'audio' ? '♪' : '▤';
  }

  App.refreshOutput = function (which, silent) {
    try {
      var res = act('list_output', { which: which, sub: '' });
      S.fileLists[which] = { files: res.files || [], dir: res.dir || '', ts: Date.now() };
      renderFiles(which);
      if (!silent) toast(((res.files || []).length) + ' arquivo(s)');
    } catch (e) {
      if (!silent) toast('Não consegui listar: ' + (e.message || e));
    }
  };

  function renderFiles(which) {
    var pre = outputPrefix(which);
    var data = S.fileLists[which];
    var dirEl = NX.$(pre + '-out-dir');
    var box = NX.$(pre + '-out');
    if (!box) return;
    if (!data) { paint(pre + '-out', '<div class="empty">Toque em “atualizar” para listar os arquivos.</div>'); if (dirEl) dirEl.textContent = ''; return; }
    if (dirEl) dirEl.textContent = data.dir || '';
    if (!data.files.length) { paint(pre + '-out', '<div class="empty">Nenhum arquivo salvo nessa pasta ainda.</div>'); return; }
    var html = '';
    data.files.forEach(function (f) {
      var thumb = '';
      if (f.kind === 'image') {
        thumb = '<span class="fic" data-fthumb="' + esc(f.path) + '" data-icon="▣"></span>';
      } else {
        thumb = '<span class="fic">' + fileIcon(f.kind) + '</span>';
      }
      html += '<div class="file">' + thumb +
        '<div class="finfo"><div class="fname">' + esc(f.name) + '</div><div class="fsub">' + fmtSize(f.size) +
        ' • ' + esc(f.rel || '') + '</div></div>' +
        '<div class="fact">' +
        '<button class="btn xs" onclick="App.openFile(decodeURIComponent(\'' + arg(f.path) + '\'))">Abrir</button>' +
        '<button class="btn xs danger" onclick="App.deleteFile(\'' + esc(which) + '\',decodeURIComponent(\'' + arg(f.path) + '\'))">Excluir</button>' +
        '</div></div>';
    });
    if (paint(pre + '-out', html)) {
      // small local image thumbs for file rows
      var els = box.querySelectorAll('[data-fthumb]');
      for (var i = 0; i < els.length && i < 60; i++) {
        (function (el) {
          var path = el.getAttribute('data-fthumb');
          var url = NX.getThumb(path, 128);
          if (url) {
            var img = document.createElement('img'); img.src = url; img.alt = '';
            el.textContent = ''; el.appendChild(img);
          } else el.textContent = '▣';
        })(els[i]);
      }
    }
  }

  App.deleteFile = function (which, path) {
    if (!window.confirm('Excluir este arquivo?\n' + path)) return;
    try {
      act('delete_file', { path: path });
      toast('Arquivo excluído');
      App.refreshOutput(which, true);
    } catch (e) { toast('Não consegui excluir: ' + (e.message || e)); }
  };

  // ------------------------------------------------------------------ navigation / bridge callbacks

  function applySetSub() {
    var chips = document.querySelectorAll('#set-tabs .chip');
    for (var i = 0; i < chips.length; i++) chips[i].classList.toggle('on', chips[i].getAttribute('data-sub') === S.setSub);
    var panels = ['geral', 'tiktok', 'seedream', 'youtube', 'dev', 'json'];
    for (var j = 0; j < panels.length; j++) {
      var el = NX.$('set-' + panels[j]);
      if (el) el.classList.toggle('hidden', panels[j] !== S.setSub);
    }
  }

  App.go = function (tab, sub) {
    if (tab === 'settings' && sub) S.setSub = sub;
    S.tab = tab;
    var tabs = document.querySelectorAll('.tab');
    for (var i = 0; i < tabs.length; i++) tabs[i].classList.toggle('active', tabs[i].id === 'tab-' + tab);
    var navs = document.querySelectorAll('#nav button');
    for (var j = 0; j < navs.length; j++) navs[j].classList.toggle('on', navs[j].getAttribute('data-tab') === tab);
    if (tab === 'settings') {
      applySetSub();
      if (S.setSub === 'json' && App.loadJsonEditor) App.loadJsonEditor();
      if (S.setSub === 'dev') { renderConsole(); if (App.updateDevStats) App.updateDevStats(); }
    } else if (tab === 'home') {
      updateHome();
    } else if (tab === 'tiktok') {
      if (App.updateTikTok) App.updateTikTok();
      maybeRefreshOutput('tiktok');
    } else if (tab === 'seedream') {
      if (App.updateSeedream) App.updateSeedream();
      maybeRefreshOutput('seedream');
    } else if (tab === 'youtube') {
      if (App.updateYoutube) App.updateYoutube();
      maybeRefreshOutput('youtube');
    }
    window.scrollTo(0, 0);
  };

  function maybeRefreshOutput(which) {
    var d = S.fileLists[which];
    if (!d || Date.now() - d.ts > 8000) App.refreshOutput(which, true);
  }
  NX.maybeRefreshOutput = maybeRefreshOutput;

  App.openStorageSettings = function () { NX.safe(function () { Nexo.requestStoragePermission(); }); };
  App.openFile = function (path) { if (!path) return; NX.safe(function () { act('open_file', { path: path }); }); };
  App.openUrl = function (url) { if (!url) return; NX.safe(function () { act('open_url', { url: url }); }); };
  App.copy = function (text, label) {
    try { Nexo.copyText(String(text === null || text === undefined ? '' : text)); toast(label || 'Copiado'); }
    catch (e) { toast('Não consegui copiar'); }
  };
  App.share = function (text) { NX.safe(function () { act('share_text', { text: String(text || '') }); }); };

  App.onLogFilter = function () {
    readLogFilter();
    renderConsole();
    if (S.logFilter.pause) toast('Log pausado');
  };
  App.clearLogView = function () {
    S.logs = [];
    renderConsole();
    toast('Tela do log limpa');
  };
  App.pollNow = function (delay) {
    if (S.pollTimer) clearTimeout(S.pollTimer);
    var t = delay === undefined ? 80 : delay;
    S.pollTimer = setTimeout(poll, t);
  };

  window.__onPermission = function (all) {
    S.permission = !!all;
    var banner = NX.$('perm-banner');
    if (banner) banner.classList.toggle('hidden', S.permission);
    if (S.tab === 'home') updateHome();
  };
  window.__toast = toast;
  window.__onFilesPicked = function (paths) {
    if (App.onFilesPicked) App.onFilesPicked(paths || []);
  };
  window.__onBackPressed = function () {
    if (S.tab !== 'home') { App.go('home'); return true; }
    return false;
  };

  // ------------------------------------------------------------------ boot

  App.init = function () {
    refreshCfg();
    try {
      var cat = parseJson(Nexo.getCatalog());
      if (cat) S.catalog = cat;
    } catch (e) { }
    if (App.renderSettings) App.renderSettings();
    if (App.initSeedream) App.initSeedream();
    if (App.loadPrompts) App.loadPrompts();
    NX.safe(function () { act('tiktok_account_check', { log: true }); });
    var navs = document.querySelectorAll('#nav button');
    for (var i = 0; i < navs.length; i++) {
      (function (b) {
        b.addEventListener('click', function () { App.go(b.getAttribute('data-tab')); });
      })(navs[i]);
    }
    var chips = document.querySelectorAll('#set-tabs .chip');
    for (var j = 0; j < chips.length; j++) {
      (function (c) {
        c.addEventListener('click', function () { App.go('settings', c.getAttribute('data-sub')); });
      })(chips[j]);
    }
    var q = NX.$('log-q');
    if (q) q.addEventListener('input', function () { App.onLogFilter(); });
    readLogFilter();
    applySetSub();
    updateHome();
    poll();
  };

  window.NX = NX;
})();
