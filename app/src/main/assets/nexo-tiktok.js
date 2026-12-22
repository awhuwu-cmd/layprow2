(function () {
  'use strict';
  var NX = window.NX, S = NX.S, App = window.App, esc = NX.esc, arg = NX.arg, toast = NX.toast;

  function parseUsers(text) {
    var out = [], seen = {};
    var tokens = String(text || '').split(/[\s,;]+/);
    tokens.forEach(function (t) {
      var u = NX.cleanUser(t);
      if (!u || seen[u.toLowerCase()]) return;
      seen[u.toLowerCase()] = true;
      out.push(u);
    });
    return out;
  }

  function setStartHint(html, cls) {
    var el = NX.$('tt-start-hint');
    if (!el) return;
    el.className = 'hint' + (cls ? ' ' + cls : '');
    el.innerHTML = html || '';
  }

  App.ttStart = function () {
    var ta = NX.$('tt-users');
    var users = parseUsers(ta ? ta.value : '');
    if (!users.length) { toast('Digite pelo menos um usuário do TikTok'); return; }
    var loop = !!(NX.$('tt-loop') && NX.$('tt-loop').checked);
    var ok = 0, errs = [];
    for (var i = 0; i < users.length; i++) {
      try {
        NX.act('tiktok_start', { user: users[i], loop: loop });
        ok++;
      } catch (e) {
        errs.push('@' + users[i] + ': ' + (e.message || e));
      }
    }
    if (ok > 0) toast(ok + ' sessão(ões) iniciada(s)' + (loop ? ' em plantão' : ''));
    if (errs.length) {
      setStartHint(esc(ok + ' iniciada(s), ' + errs.length + ' com erro: ' + errs.join(' | ')), 'err');
      toast(errs[0]);
    } else {
      setStartHint(esc(ok + ' sessão(ões) iniciada(s). Acompanhe abaixo e no log.'), 'ok');
    }
    App.updateTikTok();
    App.pollNow(300);
  };

  App.ttStop = function (user) {
    try { NX.act('tiktok_stop', { user: user }); } catch (e) { toast(e.message || String(e)); }
    App.pollNow(250);
  };

  App.ttStopAll = function () {
    try { NX.act('tiktok_stop_all', {}); toast('Parando todas as sessões…'); } catch (e) { toast(e.message || String(e)); }
    App.pollNow(250);
  };

  App.ttTestAccounts = function () {
    try { NX.act('tiktok_test', {}); toast('Testando contas… veja o log'); }
    catch (e) { toast(e.message || String(e)); }
  };

  App.ttCheckAccount = function () {
    try {
      NX.act('tiktok_account_check', { log: true });
      S.tiktokAccount = { state: 'checking', detail: 'verificando conta pelos cookies…' };
      App.updateTikTok();
      toast('Verificando conta TikTok pelos cookies…');
      App.pollNow(700);
    } catch (e) { toast(e.message || String(e)); }
  };

  App.updateTikTokAccount = function () {
    var el = NX.$('tt-account');
    if (!el) return;
    var a = S.tiktokAccount;
    var html = '';
    if (!a) {
      html = '<span class="badge info">verificando</span> verificando conta pelos cookies…';
    } else if (a.state === 'ok' || a.ok) {
      html = '<span class="badge ok">logado</span> Conta nos cookies: <b>@' + esc(a.username || '?') + '</b><br>' +
        'O TikTok confirmou a sessão. Os cookies estão válidos para consultar lives.';
    } else if (a.state === 'no_sessionid') {
      html = '<span class="badge warn">sem sessionid</span> ' + esc(a.detail || "SEM 'sessionid' — exportado deslogado.") +
        '<br>Dá para gravar mesmo assim, mas a detecção de lives pode falhar mais.';
    } else if (a.state === 'no_cookies') {
      html = '<span class="badge warn">sem cookies</span> ' + esc(a.detail || 'cookies do TikTok não configurados — rodando sem sessão') +
        '<br>Opcional, mas recomendado para detecção confiável.';
    } else if (a.state === 'unconfirmed') {
      html = '<span class="badge err">não confirmada</span> ' + esc(a.detail || 'sessão expirada ou endpoint mudou');
    } else if (a.state === 'error') {
      html = '<span class="badge err">erro</span> ' + esc(a.detail || 'não consegui confirmar a conta');
    } else if (a.state === 'checking' || a.state === 'pending') {
      html = '<span class="badge info">verificando</span> ' + esc(a.detail || 'verificando conta pelos cookies…');
    } else {
      html = '<span class="badge warn">' + esc(a.state || '?') + '</span> ' + esc(a.detail || '');
    }
    if (a && a.checkedAt) {
      try {
        var d = new Date(a.checkedAt);
        var hh = ('0' + d.getHours()).slice(-2), mm = ('0' + d.getMinutes()).slice(-2), ss = ('0' + d.getSeconds()).slice(-2);
        html += '<br><span class="muted">verificado às ' + hh + ':' + mm + ':' + ss + '</span>';
      } catch (e) { }
    }
    el.innerHTML = html;
  };

  App.ttCheck = function () {
    var input = NX.$('tt-check-user');
    var user = NX.cleanUser(input ? input.value : '');
    if (!user) { toast('Digite um @usuário'); return; }
    S.ttCheckUser = user;
    S.ttCheckLines = [];
    NX.renderTtCheck();
    try { NX.act('tiktok_check', { user: user }); }
    catch (e) { S.ttCheckUser = ''; var el = NX.$('tt-check-result'); if (el) el.textContent = 'Erro: ' + (e.message || e); toast(e.message || String(e)); }
  };

  App.onNewLog = function (l) {
    if (!S.ttCheckUser || !l || l.tag !== 'TikTok') return;
    var m = l.msg || '';
    var u = S.ttCheckUser;
    var relevant = m.indexOf('@' + u) >= 0 || /^\s*opção /.test(m) || m.indexOf('stream encontradas') >= 0;
    if (!relevant) return;
    if (m.indexOf('[TESTE] verificando contas') >= 0) return;
    S.ttCheckLines.push(m);
    if (S.ttCheckLines.length > 18) S.ttCheckLines.shift();
    NX.renderTtCheck();
  };

  App.ttHistory = function () {
    var input = NX.$('tt-hist-user');
    var user = NX.cleanUser(input ? input.value : '');
    var hint = NX.$('tt-hist-hint');
    if (!user) { toast('Digite um @usuário para ver o histórico'); return; }
    try {
      var res = NX.act('tiktok_history', { user: user, limit: 100 });
      S.ttHistoryItems = res.items || [];
      renderHistory(user);
      if (hint) hint.textContent = S.ttHistoryItems.length + ' envio(s) no histórico de @' + user + '.';
    } catch (e) {
      if (hint) { hint.textContent = 'Erro: ' + (e.message || e); hint.className = 'hint err'; }
      toast(e.message || String(e));
    }
  };

  function renderHistory(user) {
    var items = S.ttHistoryItems || [];
    var html = '';
    if (!items.length) {
      html = '<div class="empty">Nenhum envio registrado para @' + esc(user) + ' ainda.</div>';
    } else {
      items.forEach(function (r, idx) {
        var copies = Array.isArray(r.copies) ? r.copies : [];
        var linksHtml = '';
        copies.forEach(function (c, ci) {
          if (!c || !c.link) return;
          var label = (c.provider || 'link') + (c.account ? ' • ' + c.account : '');
          linksHtml += '<button class="btn xs" onclick="App.openUrl(decodeURIComponent(\'' + arg(c.link) + '\'))">' + esc(label) + '</button>';
        });
        if (!linksHtml && r.download_page) {
          linksHtml = '<button class="btn xs" onclick="App.openUrl(decodeURIComponent(\'' + arg(r.download_page) + '\'))">abrir link</button>';
        }
        html += '<div class="item">' +
          '<div class="item-h"><div class="item-title">' + esc(r.filename || ('parte ' + (idx + 1))) + '</div>' +
          '<span class="badge ok">' + NX.fmtSize(r.size || 0) + '</span></div>' +
          '<div class="item-sub">' + esc((r.ts || '').replace('T', ' ').replace(/\.\d+Z?$/, '')) + ' • principal: ' + esc(r.provider || '?') + '</div>' +
          (linksHtml ? '<div class="item-actions">' + linksHtml + '</div>' : '') +
          '</div>';
      });
    }
    NX.paint('tt-history', html);
  }

  App.ttLinks = function () {
    var input = NX.$('tt-hist-user');
    var user = NX.cleanUser(input ? input.value : '');
    if (!user) { toast('Digite um @usuário para ver os links'); return; }
    var pre = NX.$('tt-links');
    var hint = NX.$('tt-hist-hint');
    try {
      var res = NX.act('tiktok_links', { user: user });
      if (pre) {
        pre.classList.remove('hidden');
        pre.textContent = (res.text && res.text.trim()) ? res.text : '(nenhum link salvo ainda para @' + user + ')';
      }
      if (hint) {
        hint.className = 'hint';
        hint.innerHTML = 'Arquivo: ' + esc(res.path || '') +
          ' <button class="link" onclick="App.copy(decodeURIComponent(\'' + arg(res.text || '') + '\'),\'Links copiados\')">copiar tudo</button>';
      }
    } catch (e) {
      if (hint) { hint.className = 'hint err'; hint.textContent = 'Erro: ' + (e.message || e); }
      toast(e.message || String(e));
    }
  };

  App.ttDownloadSent = function () {
    var input = NX.$('tt-hist-user');
    var user = NX.cleanUser(input ? input.value : '');
    if (!user) { toast('Digite um @usuário'); return; }
    var hint = NX.$('tt-hist-hint');
    try {
      NX.act('tiktok_download_sent', { user: user });
      if (hint) {
        hint.className = 'hint';
        hint.textContent = 'Baixando os arquivos já enviados de @' + user + '… acompanhe o log. Eles vão para a pasta TikTok/baixados/@' + user + '.';
      }
      toast('Download iniciado');
      setTimeout(function () { if (S.tab === 'tiktok') App.refreshOutput('tiktok', true); }, 2500);
    } catch (e) { toast(e.message || String(e)); }
  };

  App.updateTikTok = function () {
    var list = S.tiktok || [];
    var active = 0;
    var html = '';
    list.forEach(function (s) {
      if (s.active) active++;
      var dot = !s.active ? '' : (s.recording ? 'rec' : (s.live ? 'on' : 'wait'));
      var badges = '';
      if (!s.active) badges += '<span class="badge">parada</span>';
      else if (s.recording) badges += '<span class="badge live">gravando</span>';
      else if (s.live) badges += '<span class="badge ok">ao vivo</span>';
      else badges += '<span class="badge warn">aguardando</span>';
      if (s.loop) badges += ' <span class="badge info">plantão</span>';
      var sub = [];
      sub.push('Fase: ' + (s.phase || '—'));
      if (s.quality) sub.push('Qualidade: ' + s.quality);
      if (s.recording && s.segment) sub.push('Segmento: ' + s.segment + (s.segBytes ? ' (' + NX.fmtSize(s.segBytes) + ')' : ''));
      sub.push('Sessão: ' + NX.fmtSize(s.sessionBytes || 0) + ' • enviados: ' + (s.uploaded || 0) + ' • lives: ' + (s.lives || 0) + ' • erros: ' + (s.errors || 0));
      sub.push('Tempo: ' + NX.fmtElapsed(s.elapsed || 0));
      var actions = '';
      if (s.active) actions += '<button class="btn xs danger" onclick="App.ttStop(\'' + esc(s.user) + '\')">Parar</button>';
      actions += '<button class="btn xs" onclick="App.ttHistFor(decodeURIComponent(\'' + arg(s.user) + '\'))">Histórico</button>';
      html += '<div class="item">' +
        '<div class="item-h"><div class="item-title"><span class="dot ' + dot + '"></span> @' + esc(s.user) + '</div><div>' + badges + '</div></div>' +
        '<div class="item-sub">' + sub.map(esc).join('<br>') + '</div>' +
        (s.lastError ? '<div class="item-sub" style="color:var(--err)">Último erro: ' + esc(s.lastError) + '</div>' : '') +
        '<div class="item-actions">' + actions + '</div></div>';
    });
    if (!list.length) html = '<div class="empty">Nenhuma sessão ainda. Digite um ou mais usuários acima e toque em Iniciar gravação.</div>';
    NX.paint('tt-sessions', html);
    var ac = NX.$('tt-active-count');
    if (ac) ac.textContent = active ? (active + ' ativa(s) • ' + list.length + ' no total') : (list.length ? 'nenhuma ativa' : '');
    var fh = NX.$('tt-ffmpeg-hint');
    if (fh) {
      if (S.stats && S.stats.ffmpeg === false) fh.innerHTML = '<span style="color:var(--err)">FFmpeg ausente — a gravação não vai funcionar.</span>';
      else fh.textContent = '';
    }
    App.updateTikTokAccount();
  };

  App.ttHistFor = function (user) {
    var input = NX.$('tt-hist-user');
    if (input) input.value = '@' + user;
    App.ttHistory();
    var el = NX.$('tt-history');
    if (el && el.scrollIntoView) el.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  };
})();
