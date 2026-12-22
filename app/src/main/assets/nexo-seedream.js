(function () {
  'use strict';
  var NX = window.NX, S = NX.S, App = window.App, esc = NX.esc, arg = NX.arg, toast = NX.toast;
  var srDoneSig = null;

  function hosts() { return (S.catalog && S.catalog.hosts) || {}; }
  function models() { return (S.catalog && S.catalog.models) || {}; }
  function curHost() { return hosts()[S.srHost] || {}; }
  function curModel() { return models()[S.srModel] || null; }

  // ------------------------------------------------------------------ init / selects

  App.initSeedream = function () {
    var hostSel = NX.$('sr-host'), modelSel = NX.$('sr-model');
    var confHost = S.cfg.seedream_host;
    if (hostSel) {
      var hs = hosts(), hh = '';
      Object.keys(hs).forEach(function (h) {
        hh += '<option value="' + esc(h) + '">' + esc(h) + '</option>';
      });
      hostSel.innerHTML = hh;
      if (!hs[confHost]) confHost = hs.kie ? 'kie' : (Object.keys(hs)[0] || '');
      hostSel.value = confHost;
      S.srHost = hostSel.value;
      hostSel.addEventListener('change', function () {
        S.srHost = hostSel.value;
        fillModels('');
        onModelChanged();
      });
    }
    if (modelSel) {
      modelSel.addEventListener('change', function () {
        S.srModel = modelSel.value;
        onModelChanged();
      });
    }
    fillModels(S.cfg.seedream_model);
    onModelChanged();
    NX.onFilesPicked = App.onFilesPicked;
  };

  App.syncSeedreamFromCfg = function () {
    var hs = hosts(), ms = models();
    var hostSel = NX.$('sr-host'), modelSel = NX.$('sr-model');
    var wantHost = S.cfg.seedream_host;
    if (!hs[wantHost]) wantHost = hs.kie ? 'kie' : (Object.keys(hs)[0] || '');
    var wantModel = S.cfg.seedream_model;
    var changed = false;
    if (hostSel && hostSel.value !== wantHost) {
      hostSel.value = wantHost;
      S.srHost = wantHost;
      fillModels(wantModel);
      onModelChanged();
      changed = true;
    }
    if (!changed && modelSel && wantModel && ms[wantModel] && ms[wantModel].host === S.srHost && modelSel.value !== wantModel) {
      modelSel.value = wantModel;
      S.srModel = wantModel;
      onModelChanged();
    }
  };

  function fillModels(preferred) {
    var hostSel = NX.$('sr-host'), modelSel = NX.$('sr-model');
    if (!modelSel) return;
    var hi = curHost();
    var list = hi.models || [];
    var ms = models();
    var html = '';
    list.forEach(function (mk) {
      var m = ms[mk];
      if (!m) return;
      var label = (m.category === 'video' ? '[vídeo] ' : '') + (m.label || mk);
      html += '<option value="' + esc(mk) + '">' + esc(label) + '</option>';
    });
    modelSel.innerHTML = html;
    var pick = '';
    if (preferred && list.indexOf(preferred) >= 0) pick = preferred;
    else if (S.srModel && list.indexOf(S.srModel) >= 0) pick = S.srModel;
    else if (list.length) pick = list[0];
    if (pick) modelSel.value = pick;
    S.srModel = modelSel.value || '';
  }

  function onModelChanged() {
    var m = curModel();
    if (!m) return;
    var info = NX.$('sr-model-info');
    if (info) {
      var h = '<b>' + esc(m.label || m.key) + '</b>';
      if (m.credits) h += '<br>' + esc(m.credits);
      if (m.imageHint) h += '<br>' + esc(m.imageHint);
      if (m.maxImages) h += '<br>Até ' + m.maxImages + ' imagem(ns) de referência.';
      info.innerHTML = h;
    }
    var max = Number(m.maxImages) || 0;
    if (max === 0) S.refs = [];
    else if (S.refs.length > max) { S.refs = S.refs.slice(0, max); toast('Limite de ' + max + ' referência(s) para este modelo'); }
    renderRefs();
    renderParams(m);
  }

  function renderParams(m) {
    var box = NX.$('sr-params');
    if (!box) return;
    var params = m.params || [];
    var html = '';
    params.forEach(function (p) {
      var key = p.key || '';
      var def = p.default === undefined || p.default === null ? '' : String(p.default);
      var label = p.label || key;
      html += '<div class="param" data-pkey="' + esc(key) + '"><label class="lbl">' + esc(label) + '</label>';
      if (p.type === 'select') {
        var opts = p.options || [];
        var allowCustom = !!p.allowCustom;
        var defIn = opts.indexOf(def) >= 0;
        var isCustom = allowCustom && !defIn && def !== '';
        html += '<select data-param="' + esc(key) + '" data-allow-custom="' + (allowCustom ? '1' : '0') + '" onchange="App.srParamChanged(this)">';
        opts.forEach(function (o) {
          var so = String(o);
          html += '<option value="' + esc(so) + '"' + (so === def ? ' selected' : '') + '>' + esc(so) + '</option>';
        });
        if (allowCustom) html += '<option value="__custom__"' + (isCustom ? ' selected' : '') + '>personalizado…</option>';
        html += '</select>';
        if (allowCustom) {
          html += '<input class="custom' + (isCustom ? '' : ' hidden') + '" data-custom="' + esc(key) + '" placeholder="digite o valor" value="' + esc(isCustom ? def : '') + '">';
        }
      } else {
        var typ = p.type === 'number' ? 'number' : 'text';
        html += '<input type="' + typ + '" data-param="' + esc(key) + '" value="' + esc(def) + '"' +
          (typ === 'number' ? ' step="any" inputmode="decimal"' : '') + ' autocomplete="off" spellcheck="false">';
      }
      html += '</div>';
    });
    box.innerHTML = html;
  }

  App.srParamChanged = function (el) {
    if (!el || el.tagName !== 'SELECT') return;
    var wrap = el.closest ? el.closest('.param') : null;
    if (!wrap) return;
    var custom = wrap.querySelector('.custom');
    if (!custom) return;
    if (el.value === '__custom__') { custom.classList.remove('hidden'); custom.focus(); }
    else custom.classList.add('hidden');
  };

  function collectParams() {
    var out = {};
    var box = NX.$('sr-params');
    if (!box) return out;
    var els = box.querySelectorAll('[data-param]');
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var key = el.getAttribute('data-param');
      if (!key) continue;
      var val = String(el.value === undefined || el.value === null ? '' : el.value).trim();
      if (val === '__custom__') {
        var wrap = el.closest ? el.closest('.param') : null;
        var custom = wrap ? wrap.querySelector('.custom') : null;
        val = custom ? String(custom.value || '').trim() : '';
      }
      if (val !== '') out[key] = val;
    }
    return out;
  }

  // ------------------------------------------------------------------ references

  function renderRefs() {
    var box = NX.$('sr-refs');
    if (!box) return;
    var m = curModel();
    var max = m ? (Number(m.maxImages) || 0) : 0;
    var lim = NX.$('sr-ref-limit');
    if (lim) lim.textContent = max > 0 ? (S.refs.length + '/' + max + ' imagens') : 'não usado por este modelo';
    if (!S.refs.length) {
      box.innerHTML = '<div class="refs-empty">' + (max > 0 ? 'Nenhuma referência ainda. Toque em “Adicionar imagens”.' : 'Este modelo não usa imagens de referência.') + '</div>';
      return;
    }
    var html = '';
    S.refs.forEach(function (r, i) {
      html += '<div class="ref"><div class="pic">' +
        (r.url ? '<img src="' + r.url + '" alt="">' : '<div style="display:grid;place-items:center;height:100%;color:#676a73">▣</div>') +
        '<button class="rm" onclick="App.srRemoveRef(' + i + ')" title="Remover">×</button></div>' +
        '<div class="nm">' + esc(r.name) + '</div></div>';
    });
    box.innerHTML = html;
  }

  App.srPick = function () {
    var m = curModel();
    if (!m) { toast('Escolha um modelo primeiro'); return; }
    var max = Number(m.maxImages) || 0;
    if (max <= 0) { toast('Este modelo não aceita imagens de referência'); return; }
    var rem = max - S.refs.length;
    if (rem <= 0) { toast('Limite de ' + max + ' imagem(ns) de referência atingido'); return; }
    try { Nexo.pickImages(rem); }
    catch (e) { toast('Não consegui abrir o seletor de imagens'); }
  };

  App.srClearRefs = function () {
    S.refs = [];
    renderRefs();
  };

  App.srRemoveRef = function (i) {
    if (i < 0 || i >= S.refs.length) return;
    S.refs.splice(i, 1);
    renderRefs();
  };

  App.onFilesPicked = function (paths) {
    var m = curModel();
    if (!m) return;
    var max = Number(m.maxImages) || 0;
    if (max <= 0) { toast('Este modelo não aceita imagens de referência'); return; }
    var added = 0, skipped = 0;
    for (var i = 0; i < (paths || []).length; i++) {
      var p = paths[i];
      if (!p) continue;
      if (S.refs.length >= max) { skipped++; continue; }
      var dup = false;
      for (var k = 0; k < S.refs.length; k++) if (S.refs[k].path === p) { dup = true; break; }
      if (dup) { skipped++; continue; }
      var name = String(p).split('/').pop() || 'imagem';
      var url = NX.getThumb(p, 180);
      S.refs.push({ path: p, name: name, url: url });
      added++;
    }
    renderRefs();
    if (added) {
      toast(added + ' imagem(ns) adicionada(s)' + (skipped ? ' • ' + skipped + ' ignorada(s)' : ''));
      suggestAspectFromRefs();
    } else if (skipped) toast('Limite de ' + max + ' referência(s) — imagem(ns) ignorada(s)');
  };

  function suggestAspectFromRefs() {
    var m = curModel();
    if (!m) return;
    var ps = m.params || [];
    var aspectP = null;
    for (var i = 0; i < ps.length; i++) if (ps[i].key === 'aspect_ratio' && ps[i].suggestFromImage) aspectP = ps[i];
    if (!aspectP) return;
    var sel = document.querySelector('#sr-params select[data-param="aspect_ratio"]');
    if (!sel || !sel.getAttribute('data-allow-custom')) return;
    var def = String(aspectP.default === undefined ? '' : aspectP.default);
    if (sel.value !== def) return;
    var refs = S.refs.slice();
    if (!refs.length) return;
    var ref = refs[refs.length - 1];
    if (!ref.url) return;
    var modelKeyAtStart = S.srModel;
    var img = new Image();
    img.onload = function () {
      if (S.srModel !== modelKeyAtStart) return;
      if (!img.naturalWidth || !img.naturalHeight) return;
      var ratio = img.naturalWidth / img.naturalHeight;
      var opts = aspectP.options || [];
      var best = '', bestDiff = 1e9;
      for (var j = 0; j < opts.length; j++) {
        var o = String(opts[j]);
        var mm = o.match(/^(\d+(?:\.\d+)?):(\d+(?:\.\d+)?)$/);
        if (!mm) continue;
        var r = parseFloat(mm[1]) / parseFloat(mm[2]);
        var diff = Math.abs(Math.log(ratio / r));
        if (diff < bestDiff) { bestDiff = diff; best = o; }
      }
      if (best && sel.value === def) sel.value = best;
    };
    img.src = ref.url;
  }

  // ------------------------------------------------------------------ prompts

  function renderPrompts() {
    var box = NX.$('sr-prompt-list');
    if (!box) return;
    box.classList.toggle('hidden', !S.promptsShown);
    if (!S.promptsShown) return;
    var items = S.prompts || [];
    if (!items.length) {
      box.innerHTML = '<div class="empty">Nenhum prompt salvo. Escreva um prompt e toque em “Salvar prompt”.</div>';
      return;
    }
    var html = '';
    items.forEach(function (p) {
      var name = p.name || '';
      var text = p.text || '';
      html += '<div class="item prompt-item" onclick="App.srUsePrompt(event,decodeURIComponent(\'' + arg(name) + '\'))">' +
        '<div class="item-h"><div class="item-title">' + esc(name) + '</div><div>' +
        '<button class="btn xs" onclick="App.srRenamePrompt(event,decodeURIComponent(\'' + arg(name) + '\'))">Renomear</button> ' +
        '<button class="btn xs danger" onclick="App.srDelPrompt(event,decodeURIComponent(\'' + arg(name) + '\'))">Excluir</button>' +
        '</div></div><div class="item-sub">' + esc(NX.safe(function () { return text.length > 150 ? text.slice(0, 150) + '…' : text; }, '')) + '</div></div>';
    });
    box.innerHTML = html;
  }

  App.loadPrompts = function () {
    try {
      var res = NX.act('prompt_list', {});
      S.prompts = res.items || [];
    } catch (e) { S.prompts = []; }
    renderPrompts();
  };

  App.srTogglePrompts = function () {
    S.promptsShown = !S.promptsShown;
    if (S.promptsShown) App.loadPrompts();
    else renderPrompts();
  };

  App.srUsePrompt = function (event, name) {
    if (event && event.stopPropagation) event.stopPropagation();
    var items = S.prompts || [];
    for (var i = 0; i < items.length; i++) {
      if (items[i].name === name) {
        var ta = NX.$('sr-prompt');
        if (ta) ta.value = items[i].text || '';
        toast('Prompt carregado');
        return;
      }
    }
  };

  App.srSavePrompt = function () {
    var ta = NX.$('sr-prompt');
    var text = ta ? String(ta.value || '').trim() : '';
    if (!text) { toast('Escreva um prompt antes de salvar'); return; }
    var first = text.split('\n')[0].slice(0, 36);
    var name = window.prompt('Nome do prompt:', first);
    if (name === null) return;
    name = String(name || '').trim();
    if (!name) { toast('Digite um nome'); return; }
    try {
      var res = NX.act('prompt_save', { name: name, text: text });
      S.prompts = res.items || [];
      S.promptsShown = true;
      renderPrompts();
      toast('Prompt salvo');
    } catch (e) { toast(e.message || String(e)); }
  };

  App.srDelPrompt = function (event, name) {
    if (event && event.stopPropagation) event.stopPropagation();
    if (!window.confirm('Excluir o prompt "' + name + '"?')) return;
    try {
      var res = NX.act('prompt_delete', { name: name });
      S.prompts = res.items || [];
      renderPrompts();
      toast('Prompt excluído');
    } catch (e) { toast(e.message || String(e)); }
  };

  App.srRenamePrompt = function (event, oldName) {
    if (event && event.stopPropagation) event.stopPropagation();
    var nn = window.prompt('Novo nome do prompt:', oldName);
    if (nn === null) return;
    nn = String(nn || '').trim();
    if (!nn || nn === oldName) return;
    try {
      var res = NX.act('prompt_rename', { oldName: oldName, newName: nn });
      S.prompts = res.items || [];
      renderPrompts();
      toast('Prompt renomeado');
    } catch (e) { toast(e.message || String(e)); }
  };

  App.srClearPrompt = function () {
    var ta = NX.$('sr-prompt');
    if (ta) { ta.value = ''; ta.focus(); }
  };

  // ------------------------------------------------------------------ generate / controls

  App.srGenerate = function () {
    var m = curModel();
    if (!m) { toast('Escolha um modelo'); return; }
    var ta = NX.$('sr-prompt');
    var prompt = ta ? String(ta.value || '').trim() : '';
    if (!prompt) { toast('Digite um prompt'); return; }
    var max = Number(m.maxImages) || 0;
    var images = max > 0 ? S.refs.map(function (r) { return r.path; }) : [];
    if (images.length > max) { toast('Este modelo aceita no máximo ' + max + ' imagem(ns) de referência'); return; }
    var fam = m.family || '';
    if ((fam === 'vercel_seedream_img' || fam === 'kling_vid' || fam === 'bytedance_vid') && images.length === 0) {
      toast('Este modelo exige pelo menos 1 imagem de referência'); return;
    }
    var params = collectParams();
    try {
      NX.act('seedream_generate', { host: S.srHost, modelKey: S.srModel, prompt: prompt, images: images, params: params });
      toast('Geração iniciada');
      App.pollNow(250);
    } catch (e) { toast(e.message || String(e)); }
  };

  App.srCredits = function () {
    try {
      NX.act('seedream_credits', { host: S.srHost });
      toast('Consultando saldo de ' + S.srHost + '…');
      App.pollNow(400);
    } catch (e) { toast(e.message || String(e)); }
  };

  App.srOpenPanel = function () {
    var hi = curHost();
    if (!hi.panel) { toast('Este host não tem painel cadastrado'); return; }
    App.openUrl(hi.panel);
  };

  App.srClearHistory = function () {
    if (!window.confirm('Limpar do histórico as gerações concluídas, com erro ou canceladas? (as em andamento ficam)')) return;
    try { NX.act('seedream_clear_history', {}); toast('Histórico limpo'); App.pollNow(200); }
    catch (e) { toast(e.message || String(e)); }
  };

  App.srCancel = function (id) {
    try { NX.act('seedream_cancel', { id: id }); App.pollNow(200); }
    catch (e) { toast(e.message || String(e)); }
  };

  function findTask(id) {
    var tasks = (S.seedream && S.seedream.tasks) || [];
    for (var i = 0; i < tasks.length; i++) if (tasks[i].id === id) return tasks[i];
    return null;
  }

  App.srOpenTask = function (id) {
    var t = findTask(id);
    if (!t) return;
    if (t.resultPath) App.openFile(t.resultPath);
    else toast('Esta tarefa ainda não tem arquivo');
  };

  App.srCopyLink = function (id) {
    var t = findTask(id);
    if (!t || !t.resultUrl) { toast('Sem link para copiar'); return; }
    App.copy(t.resultUrl, 'Link copiado');
  };

  // ------------------------------------------------------------------ render

  function creditsHtml() {
    var credits = (S.seedream && S.seedream.credits) || {};
    var cr = credits[S.srHost];
    if (!cr) return 'Consulte o saldo do host atual (' + esc(S.srHost) + ').';
    var d = new Date(cr.ts || Date.now());
    function p(n) { return n < 10 ? '0' + n : '' + n; }
    var when = p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
    return '<span style="color:' + (cr.ok ? 'var(--ok)' : 'var(--warn)') + '">' + esc(cr.text || '') + '</span>' +
      ' <span class="muted">• ' + esc(S.srHost) + ' • ' + when + '</span>';
  }

  function taskHtml(t) {
    var status = t.status || 'queued';
    var badgeCls = status === 'done' ? 'ok' : status === 'running' ? 'info' : status === 'error' ? 'err' : status === 'cancelled' ? '' : 'warn';
    var badgeTxt = status === 'done' ? 'concluída' : status === 'running' ? 'gerando' : status === 'error' ? 'erro' : status === 'cancelled' ? 'cancelada' : 'na fila';
    var pct = Math.max(0, Math.min(100, Number(t.progress) || 0));
    var barCls = status === 'error' ? 'err' : status === 'done' ? 'ok' : (status === 'running' && pct <= 3) ? 'indet' : '';
    var bar = '';
    if (status !== 'queued') {
      bar = '<div class="prog ' + barCls + '"><i style="width:' + (status === 'running' ? Math.max(5, pct) : pct) + '%"></i></div>';
    }
    var sub = [];
    sub.push((t.host || '') + ' • ' + (t.phase || badgeTxt) + (status === 'running' ? ' • ' + pct + '%' : ''));
    if (t.creditsUsed) sub.push('Custo: ' + t.creditsUsed + ' créditos');
    var actions = '';
    if (status === 'done' && t.resultPath) {
      actions += '<button class="btn xs" onclick="App.srOpenTask(\'' + esc(t.id) + '\')">Abrir</button>';
      if (t.resultUrl) actions += '<button class="btn xs" onclick="App.srCopyLink(\'' + esc(t.id) + '\')">Copiar link</button>';
    }
    if (status === 'running' || status === 'queued') {
      actions += '<button class="btn xs danger" onclick="App.srCancel(\'' + esc(t.id) + '\')">Cancelar</button>';
    }
    var thumb = '';
    if (status === 'done' && t.resultPath) {
      thumb = '<div class="thumbs"><button class="thumb" data-thumb="' + esc(t.resultPath) + '" data-tsize="300" data-icon="' +
        (t.category === 'video' ? '▶' : '▣') + '" onclick="App.srOpenTask(\'' + esc(t.id) + '\')"></button></div>';
    }
    return '<div class="item">' +
      '<div class="item-h"><div class="item-title">' + esc(t.modelLabel || t.modelKey || 'Seedream') + '</div>' +
      '<span class="badge ' + badgeCls + '">' + esc((t.category === 'video' ? 'vídeo • ' : '') + badgeTxt) + '</span></div>' +
      '<div class="item-sub">' + sub.map(esc).join(' • ') + '</div>' +
      '<div class="item-sub">' + esc(t.prompt || '') + '</div>' +
      (t.error ? '<div class="item-sub" style="color:var(--err)">' + esc(t.error) + '</div>' : '') +
      bar + thumb + '<div class="item-actions">' + actions + '</div></div>';
  }

  App.updateSeedream = function () {
    NX.paint('sr-credit', creditsHtml());
    var tasks = (S.seedream && S.seedream.tasks) || [];
    var html = '';
    if (!tasks.length) html = '<div class="empty">Nenhuma geração ainda. Escolha host e modelo, escreva o prompt e toque em Gerar.</div>';
    else tasks.forEach(function (t) { html += taskHtml(t); });
    var changed = NX.paint('sr-tasks', html);
    if (changed) NX.hydrateThumbs(NX.$('sr-tasks'), 10);
    var doneKey = tasks.filter(function (t) { return t.status === 'done'; }).map(function (t) { return t.id; }).join(',');
    if (srDoneSig !== null && doneKey !== srDoneSig && S.tab === 'seedream') {
      setTimeout(function () { App.refreshOutput('seedream', true); }, 600);
    }
    srDoneSig = doneKey;
  };
})();
