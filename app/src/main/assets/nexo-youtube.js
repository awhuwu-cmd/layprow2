(function () {
  'use strict';
  var NX = window.NX, S = NX.S, App = window.App, esc = NX.esc, arg = NX.arg, toast = NX.toast;

  function findStream(a, id) {
    if (!a || !id) return null;
    var groups = [a.video || [], a.muxed || [], a.audio || []];
    for (var g = 0; g < groups.length; g++) {
      for (var i = 0; i < groups[g].length; i++) if (groups[g][i].id === id) return groups[g][i];
    }
    return null;
  }

  function ensureDefaults(a) {
    S.ytMode = a.nexoEnabled !== false ? 'nexo' : (a.fallbackEnabled !== false ? 'fallback' : 'nexo');
    S.ytVideoId = a.defaultVideoId || '';
    S.ytAudioId = a.defaultAudioId || '';
    S.ytAudioOnly = !!a.defaultAudioOnly && (a.audio && a.audio.length > 0);
    S.ytHeight = Number(a.defaultHeight) || 1080;
    S.ytTrimStart = String(NX.getCfg('youtube_default_trim_start', '') || '');
    S.ytTrimEnd = String(NX.getCfg('youtube_default_trim_end', '') || '');
    S.ytSig = '';
  }

  function ytQualityHint(a) {
    if (S.ytMode === 'fallback') {
      var names = [];
      if (NX.boolCfg('youtube_enable_cobalt', true)) names.push('Cobalt');
      if (NX.boolCfg('youtube_enable_loader', true)) names.push('loader.to');
      if (NX.boolCfg('youtube_enable_y2down', true)) names.push('y2down');
      return names.length ? ('Tenta nesta ordem: ' + names.join(' → ') + '. O link final vem do servidor de fallback.') : 'Nenhum fallback está habilitado em Ajustes → YouTube.';
    }
    if (S.ytAudioOnly) return 'Somente áudio: baixa o stream de áudio escolhido, sem vídeo.';
    var v = findStream(a, S.ytVideoId);
    if (!v) return '';
    if (v.kind === 'muxed') return 'Stream pronto com vídeo + áudio (' + (v.codec || '?') + '). Não precisa juntar.';
    return 'Vídeo sem áudio (' + (v.codec || '?') + '): o FFmpeg junta com o áudio escolhido sem recodificar.';
  }

  function buildYtHtml(a, err) {
    var errHtml = err ? '<div class="yt-card"><div class="hint err">Falha na análise: ' + esc(err) + '</div></div>' : '';
    if (!a) {
      if (err) return errHtml;
      return '<div class="yt-card"><div class="hint">Cole o link de um vídeo do YouTube e toque em Analisar.</div></div>';
    }
    var nexoOk = a.nexoEnabled !== false;
    var fbOk = a.fallbackEnabled !== false;
    if (S.ytMode === 'nexo' && !nexoOk && fbOk) S.ytMode = 'fallback';
    if (S.ytMode === 'fallback' && !fbOk && nexoOk) S.ytMode = 'nexo';
    var videos = a.video || [], muxed = a.muxed || [], audios = a.audio || [];
    if (!S.ytAudioOnly) {
      if (!findStream(a, S.ytVideoId) || (findStream(a, S.ytVideoId) && findStream(a, S.ytVideoId).kind === 'audio')) {
        S.ytVideoId = a.defaultVideoId || (muxed[0] && muxed[0].id) || (videos[0] && videos[0].id) || '';
      }
    }
    if (!S.ytAudioOnly) {
      if (!S.ytAudioId || !findStream(a, S.ytAudioId) || findStream(a, S.ytAudioId).kind !== 'audio') {
        S.ytAudioId = a.defaultAudioId || (audios[0] && audios[0].id) || '';
      }
    } else if (!S.ytAudioId || !findStream(a, S.ytAudioId) || findStream(a, S.ytAudioId).kind !== 'audio') {
      S.ytAudioId = a.defaultAudioId || (audios[0] && audios[0].id) || '';
    }

    var h = errHtml;
    h += '<div class="yt-card">';
    if (a.thumb) h += '<img class="yt-thumb" data-rthumb="' + esc(a.thumb) + '" alt="">';
    h += '<div class="yt-title">' + esc(a.title || 'Vídeo') + '</div>';
    h += '<div class="yt-meta">' + esc(a.uploader || '') + (a.uploader ? ' • ' : '') + NX.fmtDur(a.duration || 0) +
      ' • ' + videos.length + ' vídeo(s) sem áudio, ' + muxed.length + ' pronto(s), ' + audios.length + ' áudio(s)</div>';

    h += '<div class="seg">' +
      '<button class="' + (S.ytMode === 'nexo' ? 'on' : '') + '" ' + (nexoOk ? '' : 'disabled') + ' onclick="App.ytSetMode(\'nexo\')">Nexo direto</button>' +
      '<button class="' + (S.ytMode === 'fallback' ? 'on' : '') + '" ' + (fbOk ? '' : 'disabled') + ' onclick="App.ytSetMode(\'fallback\')">Fallback</button>' +
      '</div>';

    if (S.ytMode === 'nexo') {
      var canAudio = audios.length > 0;
      h += '<label class="chk"><input type="checkbox" ' + (S.ytAudioOnly ? 'checked' : '') + (canAudio ? '' : ' disabled') +
        ' onchange="App.ytSetAudioOnly(this.checked)"><span>Só áudio' + (canAudio ? '' : ' (nenhum stream de áudio separado)') + '</span></label>';
      h += '<div class="yt-controls">';
      if (!S.ytAudioOnly) {
        h += '<div class="col"><label class="lbl">Vídeo</label><select id="yt-video-sel" onchange="App.ytSetVideo(this.value)">';
        if (videos.length) {
          h += '<optgroup label="Vídeo sem áudio (melhor qualidade)">';
          videos.forEach(function (s) {
            h += '<option value="' + esc(s.id) + '"' + (s.id === S.ytVideoId ? ' selected' : '') + '>' + esc(s.label || s.id) + '</option>';
          });
          h += '</optgroup>';
        }
        if (muxed.length) {
          h += '<optgroup label="Vídeo + áudio prontos">';
          muxed.forEach(function (s) {
            h += '<option value="' + esc(s.id) + '"' + (s.id === S.ytVideoId ? ' selected' : '') + '>' + esc(s.label || s.id) + '</option>';
          });
          h += '</optgroup>';
        }
        h += '</select></div>';
      }
      h += '<div class="col' + (S.ytAudioOnly ? ' full' : '') + '"><label class="lbl">Áudio</label><select id="yt-audio-sel" onchange="App.ytSetAudio(this.value)"' + (canAudio ? '' : ' disabled') + '>';
      if (!audios.length) h += '<option value="">sem stream de áudio separado</option>';
      else audios.forEach(function (s) {
        h += '<option value="' + esc(s.id) + '"' + (s.id === S.ytAudioId ? ' selected' : '') + '>' + esc(s.label || s.id) + '</option>';
      });
      h += '</select></div></div>';
      h += '<div class="hint">' + esc(ytQualityHint(a)) + '</div>';
    } else {
      var heights = [2160, 1440, 1080, 720, 480, 360, 240, 144];
      var curH = Number(S.ytHeight) || Number(a.defaultHeight) || 1080;
      h += '<div class="yt-controls"><div class="col"><label class="lbl">Qualidade desejada (fallback)</label><select id="yt-height-sel" onchange="App.ytSetHeight(this.value)">';
      heights.forEach(function (x) {
        h += '<option value="' + x + '"' + (x === curH ? ' selected' : '') + '>' + x + 'p</option>';
      });
      h += '</select></div></div>';
      h += '<div class="hint">' + esc(ytQualityHint(a)) + '</div>';
    }

    h += '<label class="lbl" style="margin-top:10px">Recorte opcional</label>' +
      '<div class="row"><input id="yt-trim-start" placeholder="início (ex.: 0:12)" value="' + esc(S.ytTrimStart) + '" oninput="App.ytSetTrim(\'start\',this.value)" autocomplete="off">' +
      '<span class="muted">até</span>' +
      '<input id="yt-trim-end" placeholder="fim (ex.: 1:30)" value="' + esc(S.ytTrimEnd) + '" oninput="App.ytSetTrim(\'end\',this.value)" autocomplete="off"></div>' +
      '<div class="hint">Deixe vazio para baixar o vídeo inteiro. Aceita segundos (12.5), mm:ss ou hh:mm:ss.</div>';

    h += '<div class="row wrap" style="margin-top:10px">' +
      '<button class="btn primary" onclick="App.ytDownload()">Baixar' + (S.ytMode === 'fallback' ? ' (fallback)' : '') + '</button>' +
      '<button class="btn" onclick="App.copy(decodeURIComponent(\'' + arg(a.url || '') + '\'),\'Link copiado\')">Copiar link</button>' +
      '<button class="btn" onclick="App.openUrl(decodeURIComponent(\'' + arg(a.url || '') + '\'))">Abrir no navegador</button>' +
      '</div>';
    h += '</div>';
    return h;
  }

  App.updateYoutube = function () {
    var yt = S.youtube || {};
    var a = yt.analysis || null;
    var err = yt.analysisError || '';
    var box = NX.$('yt-analysis');
    if (yt.analyzing) {
      if (box && S.ytSig !== '__analyzing__') {
        S.ytSig = '__analyzing__';
        box.innerHTML = '<div class="yt-card"><div class="hint">Analisando o link… aguarde alguns segundos.</div></div>';
      }
    } else {
      if (a && a.id !== S.ytRenderedAnalysisId) {
        S.ytRenderedAnalysisId = a.id;
        ensureDefaults(a);
      }
      var modeNow = S.ytMode;
      var video = findStream(a, S.ytVideoId), audio = findStream(a, S.ytAudioId);
      var sig = JSON.stringify([a ? a.id : '', err, modeNow, S.ytAudioOnly, S.ytVideoId, S.ytAudioId, S.ytHeight,
        a ? a.nexoEnabled : null, a ? a.fallbackEnabled : null,
        NX.boolCfg('youtube_enable_cobalt', true), NX.boolCfg('youtube_enable_loader', true), NX.boolCfg('youtube_enable_y2down', true),
        video ? video.kind : '', video ? video.codec : '', audio ? audio.id : '', S.cfg.youtube_default_trim_start || '', S.cfg.youtube_default_trim_end || '']);
      if (sig !== S.ytSig) {
        S.ytSig = sig;
        if (box) box.innerHTML = buildYtHtml(a, err);
        NX.hydrateRemoteThumbs(box);
      }
    }
    var tasks = yt.tasks || [];
    var html = '';
    if (!tasks.length) html = '<div class="empty">Nenhum download iniciado ainda.</div>';
    else tasks.forEach(function (t) {
      var status = t.status || 'queued';
      var badgeCls = status === 'done' ? 'ok' : status === 'running' ? 'info' : status === 'error' ? 'err' : status === 'cancelled' ? '' : 'warn';
      var badgeTxt = status === 'done' ? 'concluído' : status === 'running' ? 'baixando' : status === 'error' ? 'erro' : status === 'cancelled' ? 'cancelado' : 'na fila';
      var pct = Number(t.progress);
      var indet = status === 'running' && (!isFinite(pct) || pct < 0);
      var safePct = indet ? 35 : Math.max(0, Math.min(100, isFinite(pct) ? pct : 0));
      var barCls = status === 'error' ? 'err' : status === 'done' ? 'ok' : indet ? 'indet' : '';
      var bar = status === 'queued' ? '' : '<div class="prog ' + barCls + '"><i style="width:' + Math.max(4, safePct) + '%"></i></div>';
      var sub = [];
      sub.push((t.mode === 'fallback' ? 'fallback' : 'nexo direto') + ' • ' + (t.phase || badgeTxt));
      if (status === 'running' && !indet) sub.push(safePct + '%');
      if (t.doneBytes > 0) sub.push(NX.fmtSize(t.doneBytes) + (t.totalBytes > 0 ? ' / ' + NX.fmtSize(t.totalBytes) : ''));
      if (t.speedBps > 0 && status === 'running') sub.push(NX.fmtSpeed(t.speedBps));
      var actions = '';
      if (status === 'running' || status === 'queued') actions += '<button class="btn xs danger" onclick="App.ytCancel(\'' + esc(t.id) + '\')">Cancelar</button>';
      if (status === 'done' && t.outputPath) {
        actions += '<button class="btn xs" onclick="App.openFile(decodeURIComponent(\'' + arg(t.outputPath) + '\'))">Abrir</button>';
        actions += '<button class="btn xs" onclick="App.copy(decodeURIComponent(\'' + arg(t.outputPath) + '\'),\'Caminho copiado\')">Copiar caminho</button>';
      }
      html += '<div class="item">' +
        '<div class="item-h"><div class="item-title">' + esc(t.title || 'Download') + '</div><span class="badge ' + badgeCls + '">' + esc(badgeTxt) + '</span></div>' +
        '<div class="item-sub">' + esc(t.qualityLabel || '') + (t.qualityLabel ? ' • ' : '') + sub.map(esc).join(' • ') + '</div>' +
        (t.error ? '<div class="item-sub" style="color:var(--err)">' + esc(t.error) + '</div>' : '') +
        (t.outputPath && status === 'done' ? '<div class="item-sub">' + esc(t.outputPath) + '</div>' : '') +
        bar + '<div class="item-actions">' + actions + '</div></div>';
    });
    NX.paint('yt-tasks', html);
  };

  App.ytAnalyze = function () {
    var input = NX.$('yt-url');
    var url = input ? String(input.value || '').trim() : '';
    if (!url) { toast('Cole uma URL do YouTube'); return; }
    try {
      NX.act('yt_analyze', { url: url });
      S.youtube.analyzing = true;
      S.ytSig = '';
      App.updateYoutube();
      App.pollNow(150);
    } catch (e) { toast(e.message || String(e)); }
  };

  App.ytSetMode = function (mode) { S.ytMode = mode; S.ytSig = ''; App.updateYoutube(); };
  App.ytSetAudioOnly = function (v) { S.ytAudioOnly = !!v; S.ytSig = ''; App.updateYoutube(); };
  App.ytSetVideo = function (v) { S.ytVideoId = v; S.ytSig = ''; App.updateYoutube(); };
  App.ytSetAudio = function (v) { S.ytAudioId = v; S.ytSig = ''; App.updateYoutube(); };
  App.ytSetHeight = function (v) { S.ytHeight = Number(v) || 1080; S.ytSig = ''; App.updateYoutube(); };
  App.ytSetTrim = function (which, val) {
    if (which === 'start') S.ytTrimStart = val; else S.ytTrimEnd = val;
  };

  App.ytDownload = function () {
    var a = S.youtube && S.youtube.analysis;
    if (!a) { toast('Analise um link do YouTube primeiro'); return; }
    var mode = S.ytMode === 'fallback' ? 'fallback' : 'nexo';
    if (mode === 'nexo' && a.nexoEnabled === false) { toast('Método Nexo direto está desabilitado em Ajustes'); return; }
    if (mode === 'fallback' && a.fallbackEnabled === false) { toast('Nenhum fallback está habilitado em Ajustes'); return; }
    if (mode === 'nexo' && !S.ytAudioOnly && !findStream(a, S.ytVideoId)) { toast('Escolha um stream de vídeo'); return; }
    if (mode === 'nexo' && S.ytAudioOnly && !findStream(a, S.ytAudioId)) { toast('Nenhum stream de áudio separado disponível'); return; }
    var payload = {
      mode: mode,
      analysisId: a.id,
      title: a.title || '',
      url: a.url || '',
      trimStart: S.ytTrimStart || '',
      trimEnd: S.ytTrimEnd || ''
    };
    if (mode === 'fallback') {
      payload.height = Number(S.ytHeight) || Number(a.defaultHeight) || 1080;
    } else {
      payload.audioOnly = !!S.ytAudioOnly;
      payload.videoId = S.ytVideoId || '';
      payload.audioId = S.ytAudioId || '';
    }
    try {
      NX.act('yt_download', payload);
      toast('Download iniciado');
      App.pollNow(250);
    } catch (e) { toast(e.message || String(e)); }
  };

  App.ytCancel = function (id) {
    try { NX.act('yt_cancel', { id: id }); App.pollNow(200); }
    catch (e) { toast(e.message || String(e)); }
  };

  App.ytClear = function () {
    try { NX.act('yt_clear', {}); toast('Lista de downloads limpa'); App.pollNow(200); }
    catch (e) { toast(e.message || String(e)); }
  };
})();
