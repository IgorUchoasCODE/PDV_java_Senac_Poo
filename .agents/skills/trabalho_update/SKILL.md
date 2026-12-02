---
name: trabalho_update
description: >-
  Guia otimizado para agentes de IA trabalharem no sistema PDV Java Senac (Sazonalisei)
  usando a documentacao de docs/, as 85 rotas do RoteadorController, o padrao de staging
  na BandejaOperacoesContexto, as integracoes Gemini (x-goog-api-key), Japiim Open WebUI
  e Sympla v3 (s_token), e a interface Web HTML/CSS/JS acessivel com paridade total ao ChatBot.
---

# Guia Operacional Otimizado — `trabalho_update` (Sazonalisei PDV)

Use esta skill sempre que for evoluir funcionalidades, corrigir bugs ou ajustar a interface e a IA do projeto `PDV_java_Senac_Poo`, reduzindo leitura desnecessaria e mantendo paridade total entre UI e ChatBot.

---

## 1. Mapa Rapido da Documentacao (`docs/`) e Buscas com Repomix + Serena

- **Fluxo otimizado de busca e mapeamento**:
  1. **Repomix** (`pack_codebase` com `compress: true` + `grep_repomix_output` / `read_repomix_output`): mapeie pacotes inteiros e assinaturas com ~70% menos tokens antes de abrir arquivos individuais.
  2. **Serena** (`serena_repl` com `s.fs.search_for_pattern`, `s.fs.find_file` ou `s.lsp`): localize simbolos e referencias exatas antes de editar.
- Consulte `docs/` sob demanda (com `StartLine`/`EndLine`):
- `docs/DOCUMENTACAO_COMPLETA_SISTEMA_E_IA.md` — Visao geral da arquitetura em camadas, `DecompositorPromptLongo`, `ValidadorLoteBandeja`, fatores externos e estatistica.
- `docs/INSTRUCOES_IA_NOVA_INTERFACE_GRAFICA.md` — Principios de UX simples/acolhedora para iniciantes no comercio, escala tipografica, cores climaticas e regras de linguagem sem jargao.
- `docs/criarEncurtadorChatBot.md` — Especificacao da DSL `$$` (`C=`, `R=`, `U=`, `D=`, `#Entidade`, siglas `>oba` / `i.s.u`, sub-instrucoes `[...]`).
- `docs/documentacao_arquitetura_rotas.html` — Contrato detalhado das rotas de negocio (ler apenas se precisar de um parametro especifico; prefira consultar `RotaSistema.java` + `RoteadorController.java`).

---

## 2. Arquitetura em Camadas & Regra de Ouro

1. **Fonte unica de negocio**: Toda operacao (UI Web, JavaFX, ChatBot, CLI ou MCP) deve passar por **`RoteadorController`** (`RotaSistema`, 85 rotas) e servicos/DAOs (`ManageNotas`, `EstoqueManage`, `AnaliseImpactoExternoService`, `JPAUtil`). Nunca importe drivers especificos do MySQL no codigo-fonte.
2. **Seguranca transacional na IA (Human-in-the-Loop)**:
   - Leituras (`READ_ONLY`) executam imediatamente.
   - Escritas (`CREATE`/`UPDATE`/`DELETE`) ficam retidas em **`BandejaOperacoesContexto`** com pre-validacao (`ValidadorLoteBandeja`) ate confirmacao explicita do usuario (`SIM` / botao verde na UI).
3. **Paridade total Interface Web <-> ChatBot**:
   - Tudo que a interface Web (`src/main/resources/web/` + `SazonaliseiWebServer.java`) executa via botoes deve ser executavel tambem pelo ChatBot (texto, voz ou foto/OCR), atualizando os dados da tela automaticamente apos confirmacao da bandeja.

---

## 3. Contratos das Integracoes Externas (Nunca hardcodar chaves)

Credenciais ficam **somente** em arquivos locais protegidos pelo `.gitignore` (`config/gemini.properties`, `config/ia.properties`, `config/sympla-secret.properties`) ou variaveis de ambiente:

1. **Google Gemini API** (`GeminiConfig` + `GeminiClientService`):
   - Endpoint: `https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent`
   - Autenticacao: **header `x-goog-api-key: <chave>`** (obrigatorio para Authorization Keys `AQ.`, nunca usar `?key=` na URL).
   - Modelos padrao: `gemini-2.5-flash`, `gemini-2.5-flash-lite`, `gemini-2.0-flash`.
   - Suporta texto, tools, audio e imagem (`inline_data` base64).
2. **IA Japiim Bemol — Open WebUI** (`JapiimOpenWebUiProvedor` + `ConfigIA`):
   - Base URL: `https://japiim.com.br` (ou configurada em `ia.japiim.url`), header `Authorization: Bearer sk-...`.
   - Descoberta de modelos: `GET {baseUrl}/api/models`.
   - Chat + Visao (imagem `image_url` base64): `POST {baseUrl}/api/chat/completions`.
   - Transcricao de audio (STT): `POST {baseUrl}/api/v1/audio/transcriptions` (`multipart/form-data`, campo `file`, `language=pt`).
   - Fallback automatico para modo JSON compacto (`InterpretadorRespostaIA`) se o gateway rejeitar muitas `tools`.
3. **Sympla API v3 + Calendario Regional Manaus/AM** (`SymplaService`):
   - Organizador: `GET https://api.sympla.com.br/public/v3/events` com header `s_token: <token>`.
   - Complementado pelo catalogo publico e pelo **Calendario Sazonal de Manaus/AM** (Parintins, Boi Manaus, Quaresma, Cirio, Janela da Cheia abr-jun, Taxa Seca jul-set). Nunca devolver rotulos `[MOCK DEFAULT]`.
4. **Clima e Hidrologia** (`ClimaService` / `NivelRioService` / `ConsultaIntegracaoFacade`):
   - Open-Meteo + GloFAS Flood API com cache e traducao direta para impacto no caixa/estoque.

---

## 4. Padrao de UX Acessivel & Respostas da IA

- **Publico-alvo**: Pequenos e medios comerciantes de Manaus/AM, incluindo pessoas idosas com pouco contato digital, hardware modesto e internet instavel.
- **Regras da Interface Web (`src/main/resources/web/`)**:
  - Navegacao limpa em **6 modulos** (`Inicio`, `Vender`, `Estoque`, `Pessoas`, `Financeiro`, `Ajustes`) + **Assistente IA** com voz e camera/foto.
  - Tipografia legivel (`>= 16px`, modo **Letra Grande `A+`** até `20px`), alvos de toque grandes (`>= 48px`), alto contraste, tema automatico pelo clima ou modo escuro.
  - Fluxo de venda em **<= 3 cliques**, cadastro simples sem obrigatoriedade de jargoes contabeis (detalhes tecnicos em `<details>`).
  - Suporte nativo a **audio (STT + TTS pt-BR)** e **extracao de imagem/OCR** (foto de nota de compra, produto ou anotacao de venda).
- **Regras das Respostas da IA (`config/ia-contexto.properties` + `FormatadorSaidaIA.limparParaChatWeb`)**:
  - Responder no padrao de **3 passos curtos**: `(1) O que aconteceu` (R$ 0,00 / dd/MM/yyyy) -> `(2) Por que importa` -> `(3) O que fazer agora`.
  - **Proibido** expor ao usuario final: nomes de rotas/enums (`PRODUTO_FISICO_CADASTRAR`), `OP-1`, `Virtual Threads`, `$$`, `READ_ONLY`, `[BOTAO_CONFIRMAR:SIM]`, JSON bruto ou stacktraces.

---

## 5. Validacao (Somente com Permissao do Usuario)

> **REGRA OBRIGATÓRIA**: NUNCA execute `executar_testes.ps1`, `TesteBandejaContexto`, `TesteGeminiIntegracao`, `TesteFluxoPromptLongoEValidacao` ou qualquer teste de contexto da IA sem solicitar e receber permissão explícita do usuário antes.

Quando autorizado pelo usuário:
```powershell
powershell -ExecutionPolicy Bypass -File .\executar_testes.ps1
```
Para iniciar a interface Web HTML/CSS/JS (ou executar `Main.java`):
```powershell
powershell -ExecutionPolicy Bypass -File .\iniciar_interface_web.ps1
```
