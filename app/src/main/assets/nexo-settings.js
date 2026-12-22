(function () {
  'use strict';
  var NX = window.NX, S = NX.S, App = window.App, esc = NX.esc, toast = NX.toast;

  function f(k, l, t, h, extra) {
    var o = { k: k, l: l, t: t || 'text', h: h || '' };
    if (extra) for (var x in extra) if (Object.prototype.hasOwnProperty.call(extra, x)) o[x] = extra[x];
    return o;
  }

  var SECTIONS = {
    geral: [
      { t: 'Pastas de saída', d: 'Onde os arquivos ficam salvos no celular. Se o Android bloquear a escrita, o NEXO usa automaticamente a pasta do app.', fields: [
        f('out_tiktok_dir', 'Pasta dos vídeos do TikTok', 'text', 'Segmentos e arquivos baixados das lives. Padrão: /storage/emulated/0/Download/Nexo/TikTok'),
        f('out_seedream_dir', 'Pasta das imagens/vídeos do Seedream', 'text', 'Resultados das gerações. Padrão: /storage/emulated/0/Download/Nexo/Seedream'),
        f('out_youtube_dir', 'Pasta dos downloads do YouTube', 'text', 'Vídeos e áudios baixados. Padrão: /storage/emulated/0/Download/Nexo/YouTube'),
        f('nexo_log_dir', 'Pasta dos logs exportados', 'text', 'Onde o “Exportar log” grava o arquivo .txt. Padrão: /storage/emulated/0/Download/Nexo/logs')
      ]},
      { t: 'Comportamento do app', fields: [
        f('keep_awake', 'Manter tela ligada', 'bool', 'Evita que a tela apague enquanto o app está aberto.'),
        f('dev_verbose', 'Log detalhado (debug)', 'bool', 'Inclui mensagens de depuração no log em tempo real.'),
        f('dev_poll_ms', 'Intervalo de atualização (ms)', 'number', 'De quanto em quanto tempo a interface busca o estado no app. Mínimo 400, padrão 1000.')
      ]}
    ],

    tiktok: [
      { t: 'Contas e upload', d: 'Contas do MediaFire para distribuir os arquivos e token do Gofile para cópia extra.', fields: [
        f('tiktok_emails', 'E-mails do MediaFire (um por linha)', 'textarea', 'Cada linha é uma conta. Os segmentos são enviados alternando entre as contas para aproveitar o espaço grátis.', { rows: 5 }),
        f('tiktok_password', 'Senha das contas MediaFire', 'password', 'Usada no login de todas as contas listadas acima.'),
        f('tiktok_gofile_token', 'Token do Gofile', 'password', 'Conta gratuita do Gofile. Deixe vazio para enviar só ao MediaFire (se houver contas).'),
        f('tiktok_gofile_base_id', 'ID da pasta base no Gofile', 'text', 'Opcional. Vazio = usa/cria a pasta raiz configurada abaixo.'),
        f('tiktok_root_folder', 'Nome da pasta raiz', 'text', 'Pasta criada no Gofile/MediaFire para organizar as lives.'),
        f('tiktok_copy_gofile', 'Espelhar também no Gofile', 'bool', 'Além do MediaFire, envia cada segmento para o Gofile quando o token está configurado.'),
        f('tiktok_upload_attempts', 'Tentativas de upload por parte', 'number', 'Quantas vezes tenta enviar cada segmento antes de guardar para tentar de novo depois.'),
        f('tiktok_mediafire_margin_mb', 'Margem livre no MediaFire (MB)', 'number', 'Espaço que não deve ser ocupado nas contas MediaFire; abaixo disso o envio vai para as próximas contas/Gofile.'),
        f('tiktok_keep_local', 'Manter arquivos locais após enviar', 'bool', 'Se ligado, não apaga os segmentos locais depois do upload.'),
        f('tiktok_expire_old_cache', 'Expirar cache antigo', 'bool', 'Remove registros/arquivos temporários antigos de upload quando possível.')
      ]},
      { t: 'Gravação e qualidade', fields: [
        f('tiktok_quality', 'Preferência de qualidade', 'text', 'Ordem separada por vírgula: h264_origin, h264_hd, h264_sd, h264_ld, best. Use h264_/h265_ (ou hevc_) com a qualidade. best escolhe o melhor H.264 disponível.'),
        f('tiktok_probesize', 'Probesize do FFmpeg (FLV)', 'text', 'Quanto o FFmpeg analisa do início do stream antes de abrir o primeiro segmento (ex.: 5M). Menor inicia mais rápido.'),
        f('tiktok_analyzeduration', 'Analyzeduration do FFmpeg (µs)', 'text', 'Tempo máximo de mídia analisado antes de iniciar a gravação, em microssegundos (5000000 = 5s).'),
        f('tiktok_segment_seconds', 'Duração de cada segmento (s)', 'number', 'Tamanho de cada pedaço de vídeo gravado antes de começar o upload.'),
        f('tiktok_max_part_mb', 'Tamanho máximo por parte (MB)', 'number', 'Segmentos maiores que isso são refatiados com FFmpeg em partes menores para caber no upload.'),
        f('tiktok_download_workers', 'Downloads simultâneos ao baixar enviados', 'number', 'Quantos arquivos baixar em paralelo no botão “Baixar enviados”.')
      ]},
      { t: 'Monitoramento e reconexão', fields: [
        f('tiktok_live_poll_minutes', 'Consultar live a cada (min)', 'number', 'Intervalo entre verificações quando a sessão está esperando a live começar.'),
        f('tiktok_loop_wait_unlimited', 'Plantão sem limite de tempo', 'bool', 'No modo loop, espera a próxima live para sempre. Se desligar, respeita o intervalo abaixo.'),
        f('tiktok_loop_after_seconds', 'Espera no plantão (s)', 'number', 'Pausa entre uma live e a próxima verificação quando o plantão não é ilimitado.'),
        f('tiktok_stable_seconds', 'Tempo para considerar estável (s)', 'number', 'Quanto tempo o stream precisa ficar recebendo dados antes de considerar a gravação estável.'),
        f('tiktok_stall_timeout_seconds', 'Timeout sem dados (s)', 'number', 'Se nenhum byte chegar por esse tempo, a sessão reconecta.'),
        f('tiktok_start_timeout_seconds', 'Timeout para iniciar (s)', 'number', 'Tempo máximo esperando o primeiro byte do stream.'),
        f('tiktok_heartbeat_seconds', 'Heartbeat (s)', 'number', 'Frequência de verificação de vida do FFmpeg/stream.'),
        f('tiktok_reconnect_wait_seconds', 'Espera inicial de reconexão (s)', 'number', 'Primeiro atraso ao reconectar após uma queda (cresce até o máximo).'),
        f('tiktok_reconnect_wait_max_seconds', 'Espera máxima de reconexão (s)', 'number', 'Teto do atraso entre tentativas de reconexão.'),
        f('tiktok_max_start_attempts', 'Máximo de tentativas de início', 'number', 'Quantas vezes tenta iniciar a captura antes de desistir daquela checagem.'),
        f('tiktok_max_forbidden_attempts', 'Máximo de tentativas em 403/forbidden', 'number', 'Quantas vezes tenta de novo quando o TikTok bloqueia temporariamente (403).'),
        f('tiktok_forbidden_wait_seconds', 'Espera inicial em 403 (s)', 'number', 'Primeiro atraso após bloqueio 403 (cresce até o máximo).'),
        f('tiktok_forbidden_wait_max_seconds', 'Espera máxima em 403 (s)', 'number', 'Teto do atraso em bloqueios 403.'),
        f('tiktok_end_checks', 'Checagens antes de encerrar', 'number', 'Quantas confirmações de “live acabou” antes de fechar a sessão.'),
        f('tiktok_end_check_delay_seconds', 'Intervalo entre checagens de fim (s)', 'number', 'Pausa entre as confirmações de fim da live.')
      ]},
      { t: 'Rede, cookies e endpoints', fields: [
        f('tiktok_user_agent', 'User-Agent do TikTok', 'text', 'Enviado nas requisições da API e no download do stream.'),
        f('tiktok_cookies_path', 'Caminho do cookies.txt', 'text', 'Arquivo no formato Netscape (cookies do TikTok). Opcional.'),
        f('tiktok_cookies_text', 'Cookies colados (sessionid=…)', 'textarea', 'Se preenchido, tem prioridade sobre o arquivo. Ex.: sessionid=abc123; tt_chain_token=…', { rows: 3 }),
        f('tiktok_gofile_api', 'API do Gofile', 'text', 'Base usada para pastas e conta do Gofile.'),
        f('tiktok_gofile_upload_url', 'Upload do Gofile', 'text', 'URL de upload de arquivos do Gofile.'),
        f('tiktok_mediafire_host', 'Host do MediaFire', 'text', 'Base do site/API do MediaFire.'),
        f('tiktok_mediafire_client_id', 'Client ID do MediaFire', 'text', 'Chave pública usada pela API web do MediaFire.')
      ]}
    ],

    seedream: [
      { t: 'Chaves de API', d: 'Cole as chaves de cada host. Só o host usado na geração precisa ter chave válida. As chaves ficam salvas apenas no aparelho.', fields: [
        f('seedream_key_kie', 'kie.ai — API_KEY', 'password', 'Chave do kie.ai (https://kie.ai).'),
        f('seedream_key_reapi', 'reapi.ai — REAPI_API_KEY', 'password', 'Chave do reapi.ai.'),
        f('seedream_key_piapi', 'piapi.ai — PIAPI_API_KEY', 'password', 'Chave do piapi.ai.'),
        f('seedream_key_evolink', 'evolink.ai — EVOLINK_API_KEY', 'password', 'Chave do evolink.ai.'),
        f('seedream_key_wavespeed', 'wavespeed.ai — WAVESPEED_API_KEY', 'password', 'Chave do wavespeed.ai.'),
        f('seedream_key_vercel', 'Vercel AI Gateway — API key', 'password', 'Chave do Vercel AI Gateway (https://vercel.com/ai-gateway).')
      ]},
      { t: 'Host, modelo e endpoints', fields: [
        f('seedream_host', 'Host padrão', 'host', 'Host selecionado ao abrir o app.'),
        f('seedream_model', 'Modelo padrão', 'model', 'Modelo selecionado ao abrir o app.'),
        f('seedream_base_kie', 'Base URL kie.ai', 'text', 'Padrão: https://api.kie.ai'),
        f('seedream_base_reapi', 'Base URL reapi.ai', 'text', 'Padrão: https://reapi.ai'),
        f('seedream_base_piapi', 'Base URL piapi.ai', 'text', 'Padrão: https://api.piapi.ai'),
        f('seedream_base_evolink', 'Base URL evolink.ai', 'text', 'Padrão: https://api.evolink.ai'),
        f('seedream_base_wavespeed', 'Base URL wavespeed.ai', 'text', 'Padrão: https://api.wavespeed.ai'),
        f('seedream_base_vercel', 'Base URL Vercel AI Gateway', 'text', 'Padrão: https://ai-gateway.vercel.sh'),
        f('seedream_vercel_model', 'Modelo no Vercel (ai-model-id)', 'text', 'Ex.: bytedance/seedream-5.0-pro'),
        f('seedream_vercel_spec', 'Versão da especificação de imagem (Vercel)', 'text', 'Header ai-image-model-specification-version. Padrão: 4'),
        f('seedream_vercel_path', 'Caminho do endpoint de imagem (Vercel)', 'text', 'Padrão: /v4/ai/image-model')
      ]},
      { t: 'Geração, upload e tempo', fields: [
        f('seedream_poll_seconds', 'Intervalo entre consultas (s)', 'number', 'De quanto em quanto tempo pergunta se a geração terminou.'),
        f('seedream_create_attempts', 'Tentativas ao criar tarefa', 'number', 'Quantas vezes tenta criar a tarefa em caso de erro temporário (5xx/429).'),
        f('seedream_poll_timeout_minutes', 'Timeout da geração (min)', 'number', 'Tempo máximo aguardando o resultado antes de desistir.'),
        f('seedream_max_pixels', 'Máximo de pixels da referência', 'number', 'Imagens de referência maiores que isso são redimensionadas antes do upload. Padrão: 36000000.'),
        f('seedream_confirm_links', 'Confirmar links das referências', 'bool', 'Faz uma checagem HTTP antes de enviar o link ao host (mais seguro, um pouco mais lento).'),
        f('seedream_upload_pomf', 'Usar upload pomf', 'bool', 'Primeiro provedor temporário para imagens de referência.'),
        f('seedream_upload_tmpfiles', 'Usar upload tmpfiles', 'bool', 'Segundo provedor temporário, usado se o pomf falhar.'),
        f('seedream_upload_pomf_url', 'URL de upload pomf', 'text', 'Padrão: https://pomf.lain.la/upload.php'),
        f('seedream_upload_tmpfiles_url', 'URL de upload tmpfiles', 'text', 'Padrão: https://tmpfiles.org/api/v1/upload'),
        f('seedream_upload_timeout_seconds', 'Timeout do upload (s)', 'number', 'Tempo máximo para enviar cada imagem temporária.'),
        f('seedream_evolink_upload_url', 'URL de upload direto EvoLink', 'text', 'Usado quando o host é evolink.'),
        f('seedream_user_agent', 'User-Agent do Seedream', 'text', 'Enviado nas requisições de upload, download e API.')
      ]}
    ],

    youtube: [
      { t: 'Preferências de download', fields: [
        f('youtube_default_height', 'Altura padrão (p)', 'number', 'Qualidade preferida ao analisar um vídeo: 2160, 1440, 1080, 720, 480…'),
        f('youtube_prefer_h264', 'Preferir H.264', 'bool', 'Dá prioridade a streams H.264, mais compatíveis com players e edição.'),
        f('youtube_default_audio_only', 'Marcar “só áudio” por padrão', 'bool', 'Ao analisar, já deixa a opção de baixar somente áudio marcada.'),
        f('youtube_audio_format', 'Formato de áudio preferido', 'text', 'Preferência de contêiner para downloads só de áudio (ex.: m4a). O stream é copiado sem recodificar.'),
        f('youtube_fallback_trim', 'Aplicar recorte no fallback', 'bool', 'Se desligado, downloads por fallback ignoram o recorte e salvam o arquivo completo.'),
        f('youtube_default_trim_start', 'Recorte inicial padrão', 'text', 'Pré-preenche o campo de início. Ex.: 0:10 ou 15. Vazio = começo.'),
        f('youtube_default_trim_end', 'Recorte final padrão', 'text', 'Pré-preenche o campo de fim. Ex.: 1:30. Vazio = até o fim.'),
        f('youtube_keep_temp', 'Manter arquivos temporários', 'bool', 'Não apaga os arquivos parciais do cache após o download (útil para depurar, gasta espaço).')
      ]},
      { t: 'Métodos de download', d: 'O método Nexo direto usa o NewPipeExtractor para achar os streams e baixa direto do Google. O fallback tenta servidores externos na ordem Cobalt → loader.to → y2down.', fields: [
        f('youtube_enable_nexo', 'Habilitar Nexo direto', 'bool', 'Baixa os streams direto pelo NewPipeExtractor + FFmpeg.'),
        f('youtube_enable_cobalt', 'Habilitar Cobalt (fallback)', 'bool', 'Tenta as instâncias do Cobalt primeiro entre os fallbacks.'),
        f('youtube_enable_loader', 'Habilitar loader.to (fallback)', 'bool', 'Tenta o loader.to se o Cobalt não resolver.'),
        f('youtube_enable_y2down', 'Habilitar y2down (fallback)', 'bool', 'Tenta y2down.to / y2down.cc / en.y2down.app por último.'),
        f('youtube_cobalt_instances', 'Instâncias do Cobalt (uma por linha)', 'textarea', 'URLs base das instâncias da API do Cobalt.', { rows: 4 }),
        f('youtube_loader_host', 'Host do loader.to', 'text', 'Padrão: https://loader.to'),
        f('youtube_y2down_hosts', 'Hosts do y2down (um por linha)', 'textarea', 'URLs base testadas em ordem.', { rows: 4 }),
        f('youtube_loader_timeout_seconds', 'Timeout do loader.to (s)', 'number', 'Tempo máximo aguardando o loader.to gerar o link.')
      ]},
      { t: 'Rede, limites e cookies', fields: [
        f('youtube_user_agent', 'User-Agent do YouTube', 'text', 'Enviado nas requisições ao YouTube e aos fallbacks.'),
        f('youtube_connect_timeout_seconds', 'Timeout de conexão (s)', 'number', 'Tempo máximo para abrir a conexão.'),
        f('youtube_read_timeout_seconds', 'Timeout de leitura (s)', 'number', 'Tempo máximo sem dados durante a leitura.'),
        f('youtube_max_retries', 'Tentativas extras em falha de download', 'number', 'Quantas vezes repete um stream que falhou.'),
        f('youtube_buffer_kb', 'Buffer de leitura (KB)', 'number', 'Tamanho do buffer de download. Maior = menos idas e voltas, mais memória.'),
        f('youtube_rate_limit_kbps', 'Limite de velocidade (KB/s)', 'number', '0 = sem limite. Útil para não saturar a rede ou o armazenamento.'),
        f('youtube_cookies_path', 'Caminho do cookies.txt', 'text', 'Cookies do YouTube em formato Netscape, para vídeos com restrição de idade/conta.'),
        f('youtube_cookies_text', 'Cookies colados', 'textarea', 'Tem prioridade sobre o arquivo. Aceita formato Netscape ou pares nome=valor separados por “;”.', { rows: 3 })
      ]}
    ]
  };

  function fieldHtml(fd, cfg) {
    var k = fd.k, label = fd.l, hint = fd.h || '';
    var val = cfg[k];
    if (fd.t === 'bool') {
      var on = NX.boolCfg(k, false);
      return '<label class="field-inline"><div class="fi-txt"><b>' + esc(label) + '</b>' +
        (hint ? '<span>' + esc(hint) + '</span>' : '') + '</div>' +
        '<input type="checkbox" data-cfg="' + esc(k) + '" data-type="bool"' + (on ? ' checked' : '') + '></label>';
    }
    var id = 'cfg-' + k;
    var h = '<div class="field"><label class="lbl" for="' + esc(id) + '">' + esc(label) + '</label>';
    if (fd.t === 'textarea') {
      h += '<textarea id="' + esc(id) + '" rows="' + (fd.rows || 3) + '" data-cfg="' + esc(k) + '" data-type="text" spellcheck="false" autocapitalize="off" autocomplete="off">' + esc(val === undefined || val === null ? '' : val) + '</textarea>';
    } else if (fd.t === 'host' || fd.t === 'model') {
      var obj = fd.t === 'host' ? (S.catalog.hosts || {}) : (S.catalog.models || {});
      var keys = Object.keys(obj);
      h += '<select id="' + esc(id) + '" data-cfg="' + esc(k) + '" data-type="text">';
      keys.forEach(function (key) {
        var item = obj[key] || {};
        var text = fd.t === 'host' ? (key + ' — ' + (item.label || '')) : ((item.category === 'video' ? '[vídeo] ' : '') + (item.label || key) + ' (' + key + ')');
        h += '<option value="' + esc(key) + '"' + (String(val) === String(key) ? ' selected' : '') + '>' + esc(text) + '</option>';
      });
      h += '</select>';
    } else if (fd.t === 'password') {
      h += '<div class="row" style="margin-bottom:0"><input class="grow mono" id="' + esc(id) + '" type="password" data-cfg="' + esc(k) + '" data-type="text" value="' + esc(val === undefined || val === null ? '' : val) + '" autocomplete="off" autocapitalize="off" spellcheck="false">' +
        '<button type="button" class="btn xs" onclick="App.toggleSecret(\'' + esc(id) + '\')">ver</button></div>';
    } else if (fd.t === 'number') {
      h += '<input id="' + esc(id) + '" type="number" step="any" inputmode="decimal" data-cfg="' + esc(k) + '" data-type="number" value="' + esc(val === undefined || val === null ? '' : val) + '">';
    } else {
      var mono = /_url$|_path$|_id$|^seedream_base_|_host$|_spec$|_quality$/.test(k) ? ' class="mono"' : '';
      h += '<input id="' + esc(id) + '" type="text" data-cfg="' + esc(k) + '" data-type="text" value="' + esc(val === undefined || val === null ? '' : val) + '"' + mono + ' autocomplete="off" autocapitalize="off" spellcheck="false">';
    }
    if (hint) h += '<div class="hint">' + esc(hint) + '</div>';
    h += '</div>';
    return h;
  }

  function panelHtml(section) {
    var cards = SECTIONS[section] || [];
    var labels = { geral: 'Geral', tiktok: 'TikTok', seedream: 'Seedream', youtube: 'YouTube' };
    var html = '';
    cards.forEach(function (card) {
      html += '<div class="card"><div class="card-h"><span>' + esc(card.t) + '</span></div>' +
        (card.d ? '<div class="set-card-desc">' + esc(card.d) + '</div>' : '');
      card.fields.forEach(function (fd) { html += fieldHtml(fd, S.cfg); });
      html += '<div class="row-act"><button class="btn primary" onclick="App.saveSection(\'' + section + '\')">Salvar ' + esc(labels[section] || '') + '</button></div></div>';
    });
    return html;
  }

  App.toggleSecret = function (id) {
    var el = NX.$(id);
    if (el) el.type = el.type === 'password' ? 'text' : 'password';
  };

  App.renderSettings = function () {
    ['geral', 'tiktok', 'seedream', 'youtube'].forEach(function (section) {
      var el = NX.$('set-' + section);
      if (el) el.innerHTML = panelHtml(section);
    });
  };

  App.saveSection = function (section) {
    var panel = NX.$('set-' + section);
    if (!panel) return;
    var els = panel.querySelectorAll('[data-cfg]');
    var patch = {};
    var bad = '';
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var key = el.getAttribute('data-cfg');
      var typ = el.getAttribute('data-type');
      if (!key) continue;
      if (typ === 'bool') patch[key] = !!el.checked;
      else if (typ === 'number') {
        var raw = String(el.value || '').trim();
        if (raw === '') continue;
        var num = Number(raw.replace(',', '.'));
        if (!isFinite(num)) { bad = key; break; }
        patch[key] = num;
      } else {
        patch[key] = String(el.value === undefined || el.value === null ? '' : el.value);
      }
    }
    if (bad) { toast('Valor numérico inválido em: ' + bad); return; }
    try {
      var res = JSON.parse(Nexo.updateConfig(JSON.stringify(patch)));
      if (res && typeof res === 'object') {
        S.cfg = res;
        S.pollMs = NX.clamp(res.dev_poll_ms || 1000, 400, 10000);
      }
      if (section === 'seedream' && App.syncSeedreamFromCfg) App.syncSeedreamFromCfg();
      if (section === 'tiktok') { NX.safe(function () { NX.act('tiktok_account_check', { log: true }); }); App.pollNow && App.pollNow(600); }
      toast('Ajustes de ' + section + ' salvos');
    } catch (e) { toast('Não consegui salvar: ' + (e.message || e)); }
  };

  // ------------------------------------------------------------------ JSON avançado

  App.loadJsonEditor = function () {
    var ta = NX.$('json-editor');
    var st = NX.$('json-status');
    try {
      var cfg = JSON.parse(Nexo.getConfig());
      S.cfg = cfg;
      if (ta) ta.value = JSON.stringify(cfg, null, 2);
      if (st) { st.className = 'hint'; st.textContent = 'Configuração atual carregada (' + Object.keys(cfg).length + ' campos).'; }
    } catch (e) {
      if (st) { st.className = 'hint err'; st.textContent = 'Erro ao carregar: ' + (e.message || e); }
    }
  };

  App.applyJson = function () {
    var ta = NX.$('json-editor');
    var st = NX.$('json-status');
    if (!ta) return;
    var obj;
    try { obj = JSON.parse(ta.value); }
    catch (e) { if (st) { st.className = 'hint err'; st.textContent = 'JSON inválido: ' + (e.message || e); } toast('JSON inválido'); return; }
    if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
      if (st) { st.className = 'hint err'; st.textContent = 'O JSON precisa ser um objeto { ... }.'; }
      toast('JSON precisa ser um objeto'); return;
    }
    try {
      var raw = Nexo.replaceConfig(JSON.stringify(obj));
      var cfg = JSON.parse(raw);
      S.cfg = cfg;
      S.pollMs = NX.clamp(cfg.dev_poll_ms || 1000, 400, 10000);
      App.renderSettings();
      if (App.syncSeedreamFromCfg) App.syncSeedreamFromCfg();
      if (ta) ta.value = JSON.stringify(cfg, null, 2);
      if (st) { st.className = 'hint ok'; st.textContent = 'Aplicado. Campos ausentes voltaram ao padrão.'; }
      toast('Configuração aplicada');
    } catch (e) {
      if (st) { st.className = 'hint err'; st.textContent = 'Erro ao aplicar: ' + (e.message || e); }
      toast(e.message || String(e));
    }
  };

  App.resetCfg = function () {
    if (!window.confirm('Restaurar TODAS as configurações para o padrão? Chaves, contas e pastas personalizadas serão perdidas.')) return;
    try {
      var raw = Nexo.resetConfig();
      var cfg = JSON.parse(raw);
      S.cfg = cfg;
      S.pollMs = NX.clamp(cfg.dev_poll_ms || 1000, 400, 10000);
      App.renderSettings();
      if (App.syncSeedreamFromCfg) App.syncSeedreamFromCfg();
      App.loadJsonEditor();
      var st = NX.$('json-status');
      if (st) { st.className = 'hint ok'; st.textContent = 'Padrões restaurados.'; }
      toast('Configurações restauradas');
    } catch (e) { toast(e.message || String(e)); }
  };

  // ------------------------------------------------------------------ desenvolvedor

  App.updateDevStats = function () {
    NX.paint('dev-stats', NX.statsFullHtml(S.stats || {}));
  };

  App.dev = function (action) {
    var el = NX.$('dev-last-action');
    try {
      var res = NX.act(action, {});
      var msg = '';
      if (action === 'ffmpeg_check') msg = res.ok ? ('FFmpeg OK — ' + (res.version || '') + ' • ' + (res.path || '')) : 'FFmpeg ausente neste APK/dispositivo.';
      else if (action === 'storage_fix') msg = 'Pastas testadas. Permissão total: ' + (res.allFiles ? 'SIM' : 'NÃO (usando pasta do app)') + '. Detalhes no log.';
      else if (action === 'perm_refresh') { S.permission = !!res.allFiles; msg = 'Permissão total: ' + (res.allFiles ? 'SIM' : 'NÃO'); }
      else if (action === 'log_export') { msg = 'Log exportado: ' + (res.path || ''); toast('Log exportado'); }
      else if (action === 'log_clear') { NX.resetLogsView(); msg = 'Log limpo.'; toast('Log limpo'); }
      else msg = 'Ação executada.';
      if (el) { el.className = 'hint ok'; el.textContent = msg; }
      if (action === 'ffmpeg_check' || action === 'storage_fix') App.pollNow(150);
    } catch (e) {
      if (el) { el.className = 'hint err'; el.textContent = 'Erro: ' + (e.message || e); }
      toast(e.message || String(e));
    }
  };

  App.copyDiag = function () {
    var st = S.stats || {};
    var lines = [
      'NEXO v' + (st.version || '1.0.0') + ' — diagnóstico',
      'FFmpeg: ' + (st.ffmpeg ? 'OK ' + (st.ffmpegVersion || '') : 'ausente') + (st.ffmpegPath ? ' (' + st.ffmpegPath + ')' : ''),
      'Permissão total: ' + (st.allFiles ? 'sim' : 'não'),
      'Pasta pública: ' + (st.publicDir || ''),
      'Pasta alternativa: ' + (st.fallbackDir || ''),
      'Memória: ' + (st.memUsedMb || 0) + ' / ' + (st.memMaxMb || 0) + ' MB',
      'Armazenamento: ' + (st.storageFreeText || '') + ' livres (' + (st.storageFreeMb || 0) + ' MB de ' + (st.storageTotalMb || 0) + ' MB)',
      'Threads ativas: ' + (st.activeTasks || 0),
      'Tempo aberto: ' + NX.fmtElapsed(st.uptimeMs || 0),
      'Sessões TikTok: ' + (S.tiktok || []).length + ' • tarefas Seedream: ' + ((S.seedream && S.seedream.tasks) || []).length + ' • downloads YouTube: ' + ((S.youtube && S.youtube.tasks) || []).length,
      'Log: ' + S.logs.length + ' linhas em memória na tela'
    ];
    App.copy(lines.join('\n'), 'Diagnóstico copiado');
  };
})();
