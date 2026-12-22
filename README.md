# NEXO

App Android independente (sem Termux) que reúne:

- **TikTok Lives** — grava várias lives ao mesmo tempo, com reconexão automática, divisão em partes, envio para Gofile + MediaFire e download dos enviados.
- **Seedream** — geração/edição de imagens e vídeos nos hosts kie.ai, reapi.ai, piapi.ai, evolink.ai, wavespeed.ai e Vercel AI Gateway.
- **YouTube** — análise de qualidades via NewPipeExtractor, download direto com merge/recorte por FFmpeg e fallbacks (Cobalt, loader.to, y2down).
- **Ajustes** — todas as contas, chaves, pastas, parâmetros e limites editáveis, com log em tempo real.

O APK é compilado pelo GitHub Actions (workflow `Android`). O FFmpeg mínimo (arm64-v8a, somente cópia/reempacotamento) é compilado no mesmo workflow e empacotado dentro do APK.
