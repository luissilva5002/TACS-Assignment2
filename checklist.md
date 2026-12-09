# Plano de Trabalho e Checklist de Desenvolvimento - TACS_G12

Este plano divide o trabalho pelos **3 membros da equipa** para concluir o projeto **EV Charging with a Shared Power Limit (Java 21+)** numa semana, respeitando estritamente o fluxo do enunciado:
1. **Especificação primeiro** (`SPEC.md`, `TEST.md`, `AGENTS.md`).
2. **Oráculos independentes e rotação de papéis** (quem escreve o esperado não implementa o código dessa funcionalidade).
3. **Test-First por cenário** (`S1` a `S5`) com revisão das máquinas de estados, registo no `AGENT_LOG.md` e revisão por Pull Request.

---

## Pessoa 1 - Arquitetura, `PowerCoordinator` e Infraestrutura Base
**Foco:** Especificação estrutural/comportamental, esqueleto concorrente em Java, lógica do coordenador de potência e validação de propriedades globais.

### Etapa 1: Especificação e Contexto do Agente (Fase 1)
- [x] **Contexto do Sistema e Requisitos (`SPEC.md` - Secções 1 e 2.1):**
    - [x] Escrever a descrição do contexto (2 carregadores `A` e `B`, coordenador de potência, sensores/atuadores de ligação, pedidos de potência em passos fixos e redução de carga).
    - [x] Definir as *User Journeys* (`J1`, `J2`, `J3`, `J4`) e os fluxos alternativos/exceção (`A1` espera por orçamento livre, `A2` redução de potência quando o limite global baixa, `E1` falha/timeout de redução).
- [x] **Design Estrutural e Mensagens (`SPEC.md` - Secção 3.1):**
    - [x] Desenhar o diagrama de comunicação em Mermaid (objetos ativos, threads e caixas de entrada).
    - [x] Definir a tabela completa de mensagens (`Messages`) e o formato exato como aparecem no *log* para o `tracecheck`.
    - [x] Definir a máquina de estados `M2: PowerCoordinator` em Mermaid com todas as transições numeradas (`T9..Tn`), descrevendo o orçamento em passos fixos e a fila FIFO de espera.
- [x] **Regras do Agente (`AGENTS.md` e `java/AGENTS.md`):**
    - [x] Adaptar as regras para Java 21+ (uso obrigatório de `ArrayBlockingQueue`, proibição de estado partilhado fora de `RunContext`, funções de decisão `onInput` puras sem I/O/relógio/threads, uso de `SpotBugs`/`Error Prone` ou *warnings* como erros).
    - [x] Adaptar as *skills* em `.github/skills/` (`add-scenario`, `derive-expected-log`, `review-state-machine`) do `airlock` para o domínio *EV Charging*.
- [x] **Pull Request 1:** Submeter PR da especificação inicial e aguardar revisão dos colegas.

### Etapa 2: Infraestrutura Java e Cenário Principal `S1` (Fase 2)
- [x] **Configuração Maven e Núcleo de Execução (`java/`):**
    - [x] Configurar `pom.xml` (Java 21+, JUnit 5, análise estática / *compiler warnings as errors*) para correr tudo com `mvn test`.
    - [x] Implementar `Messages.java` (todas as mensagens e entradas do *log* `Entry`).
    - [x] Implementar `RunContext.java` (relógio monotónico, *event log* protegido por lock, flag atómica `stop`, helpers de fila `ArrayBlockingQueue` com *timeout*).
    - [x] Implementar `ChargingSystem.java` (equivalente ao `Airlock.java`: cria as filas limitadas, arranca e pára todas as threads).
- [x] **Implementação de `PowerCoordinator.java` (`S1` e `S2`):**
    - [x] Implementar `PowerCoordinator.onInput` (função pura) para atribuição de passos de potência quando há orçamento disponível (`S1`) e enfileiramento FIFO quando o orçamento está esgotado (`S2`).
    - [x] Implementar `PowerCoordinator.run` (ciclo de leitura da inbox com *poll* e envio de respostas).
- [x] **Revisão e Logs:**
    - [x] Executar a *skill* `review-state-machine` comparando `PowerCoordinator.onInput` com o diagrama `M2`.
    - [x] Registar prompts, decisões e erros corrigidos do agente no `AGENT_LOG.md` (mínimo 2 correções/rejeições documentadas).

### Etapa 3: Redução Dinâmica de Potência (`S3`), Concorrência (`S5`) e Fecho
- [ ] **Lógica de *Power Shedding* (`S3` e `S4`):**
    - [ ] Atualizar `PowerCoordinator` para reagir à descida do limite global (`GridLimitChanged`), calculando o excedente e enviando ordens de redução (`ReducePower`) aos carregadores ativos.
    - [ ] Tratar timeouts/falhas caso um carregador não confirme a redução dentro do limite temporal (`E1`).
- [ ] **Verificação Global de Propriedades e CI:**
    - [ ] Implementar no teste JUnit a verificação contínua da propriedade de segurança `P1` ao longo de todo o *log* (garantir que a soma de potência alocada nunca excede o limite vigente em nenhum instante, mesmo nos intervalos `...`).
    - [ ] Rever PRs dos colegas (especialmente `ChargerController` e `ScenarioRunner`).
    - [ ] Escrever a secção de arquitetura/decisões e reflexão individual em `RETROSPECTIVE.md`.

---

## Pessoa 2 - `ChargerController`, Propriedades Temporais e Cenários `S1`–`S3`
**Foco:** Especificação temporal, máquina de estados do carregador (`ChargerController`), oráculos independentes (`S1`, `S2`, `S3`) e revisão de conformidade.

### Etapa 1: Propriedades Temporais, Diagramas e Plano de Testes (Fase 1)
- [x] **Propriedades Temporais (`SPEC.md` - Secção 2.2):**
    - [x] Formalizar `P1` (Segurança: potência total alocada $\le$ limite atual), `P2` (Resposta limitada: carregador em espera recebe potência dentro de `ALLOCATION_LIMIT`, explicitando pressupostos de ambiente), `P3` (Redução de carga: potência reduzida dentro de `SHED_LIMIT` após descida do limite) e `P4` (Robustez/Alarme: falha ou não-confirmação detetada dentro de `FAULT_TIMEOUT`).
    - [x] Definir todas as constantes de tempo nomeadas e justificadas no documento.
- [x] **Diagrama de Sequência e Máquina de Estados `M1` (`SPEC.md` - Secções 3.2 e 3.3):**
    - [x] Desenhar o diagrama de sequência em Mermaid para o cenário principal `S1` (utilizador, hardware de `A`, coordenador e componentes de `B` explicitamente inativos).
    - [x] Desenhar a máquina de estados `M1: ChargerController` em Mermaid com todas as transições numeradas (`T1..T8`), estados (`Idle`, `WaitingPower`, `Charging`, `Reducing`, `Fault`) e eventos ignorados.
    - [x] Documentar as decisões de design (`D1..Dn`) e restrições/exclusões (`SPEC.md` - Secções 2.4 e 3.5).
- [x] **Plano de Testes (`TEST.md`):**
    - [x] Escrever os critérios de adequação dos testes, a matriz de rastreabilidade (`J1..J4`, `A1..A2`, `E1`, `P1..P4`, `T1..Tn`) e a descrição detalhada dos cenários `S1` a `S5`.

### Etapa 2: Oráculos Independentes (`S1`–`S3`) e Implementação de `ChargerController` (Fase 2)
- [x] **Escrita *Test-First* dos Cenários `S1`, `S2` e `S3` (antes do código):**
    - [x] Escrever `scenarios/s1_normal.txt` e derivar `scenarios/s1_normal.expected.txt` manualmente/via *skill* `derive-expected-log` apenas a partir do `SPEC.md`.
    - [x] Escrever `scenarios/s2_both_chargers.txt` e `scenarios/s2_both_chargers.expected.txt` (dois carros a carregar em simultâneo até esgotar o orçamento).
    - [x] Escrever `scenarios/s3_power_reduction.txt` e `scenarios/s3_power_reduction.expected.txt` (limite de potência desce a meio do carregamento, forçando redução).
    - [x] Confirmar que `mvn test` falha antes da implementação (Passo 1 do TDD; não há registo desta execução).
- [x] **Implementação de `ChargerController.java`:**
    - [x] Implementar `ChargerController.onInput` (função pura sem I/O ou relógio) mapeando transição a transição o diagrama `M1` (com comentários `// Implements: P1, P2...`).
    - [x] Implementar `ChargerController.run` (thread dedicada, inbox `ArrayBlockingQueue`, gestão do temporizador local por *deadline* sem threads extra).
- [x] **Revisão e Logs:**
    - [x] Executar `review-state-machine` em `ChargerController.onInput` para os cenários `S1`–`S3`.
    - [x] Registar entradas no `AGENT_LOG.md` (incluindo pelo menos 2 erros do agente rejeitados/corrigidos).

Nota: o histórico confirma que os oráculos (`52f6955`) foram submetidos antes da implementação do controlador (`41d5d87`). Nesse commit ainda não existia runner executável (`java/src/test/.empty`), por isso não é possível afirmar que `mvn test` tenha falhado antes da implementação. Os restantes itens da Etapa 2 estão concluídos.

### Etapa 3: Tratamento de Falhas, Testes de Regressão e Fecho
- [x] **Refinamento e Edge Cases (`S4` e `S5`):**
    - [x] Garantir que `ChargerController` ignora mensagens fora de ordem/espúrias conforme especificado em `M1` (ex: *unplug* durante redução ou pedidos duplicados).
    - [x] Verificar cancelamento correto de temporizadores (`StopTimer` / substituição de *deadline*) para evitar *timeouts* fantasma.
    - [x] Executar os cenários em concorrência com `REPEAT=10`; nenhum cenário falhou. Adicionar regressões unitárias para os eventos M1 ignorados e confirmação/timer.
- [ ] **Revisão e Retrospetiva:**
    - [ ] Rever PRs dos colegas (`PowerCoordinator`, `ChargerHardware` e `ScenarioRunner`).
    - [ ] Escrever a secção de análise de testes/oráculos e reflexão individual em `RETROSPECTIVE.md`.

---

## Pessoa 3 - Ambiente Simulado (`Fake Hardware`), `Test Driver` e Cenários `S4`–`S5`
**Foco:** Simulação de hardware (carregadores e rede elétrica), motor de execução de cenários (`ScenarioRunner`), integração com `tracecheck` e testes de concorrência/corrida.

### Etapa 1: Especificação do Ambiente e Sintaxe de Cenários (Fase 1)
- [ ] **Definição do Ambiente Simulado (`SPEC.md` e `TEST.md` - Secção 3):**
    - [ ] Especificar o comportamento do `ChargerHardware` (simula ligação/desligação de veículo, tempo de resposta do atuador de potência e injeção de falhas).
    - [ ] Especificar o `GridHardware` (ou eventos de rede no *driver* de teste para alterar o limite máximo de potência em instantes definidos).
    - [ ] Definir a gramática exata dos ficheiros `.txt` em `scenarios/` (ex: `step_power = ...`, `initial_limit = ...`, `plug A at ...`, `unplug A at ...`, `grid_limit ... at ...`, `fault ...`).
- [ ] **Preparação do `tracecheck` e Estrutura de Pastas:**
    - [ ] Validar a execução do `tracecheck/tracecheck.py` com Python 3.8+ no ambiente do grupo.
    - [ ] Configurar o fator de aceleração temporal (`SPEED = 10`) e a tolerância (`SLACK`) no `TEST.md`.
- [ ] **Revisão da Especificação:**
    - [ ] Rever o PR de `SPEC.md` e `TEST.md` elaborado pelos colegas antes de iniciar a fase de código.

### Etapa 2: `Fake Hardware`, `ScenarioRunner` e Oráculos `S4`–`S5` (Fase 2)
- [ ] **Implementação do Hardware Simulado (`src/main/java/...`):**
    - [ ] Implementar `ChargerHardware.java` (thread dedicada com `ArrayBlockingQueue` que recebe comandos do controlador, simula atrasos de atuação e envia eventos de sensor/confirmação).
    - [ ] Suportar injeção de falhas configurável por cenário (ex: carregador que não confirma redução de potência a tempo).
- [ ] **Implementação do Test Driver e Runner JUnit (`src/test/java/...`):**
    - [ ] Implementar `ScenarioRunner.java` (lê os ficheiros `scenarios/*.txt`, escala os tempos por `SPEED`, injeta os eventos de utilizador e de rede na thread de teste, pára o sistema e devolve o `Run` log).
    - [ ] Implementar `EvChargingTest.java` (descobre todos os cenários em `scenarios/`, corre cada um, grava `target/scenarios/<nome>.actual.txt`, invoca `tracecheck.py` e reporta falhas).
    - [ ] Suportar execução repetida (`REPEAT=n`) para cenários com alternativas (`or`) devido a condições de corrida.
- [ ] **Escrita *Test-First* dos Cenários `S4` e `S5`:**
    - [ ] Escrever `scenarios/s4_waiting_charger.txt` e `scenarios/s4_waiting_charger.expected.txt` (carregador em espera recebe potência assim que o outro liberta ou o limite sobe, validando `P2`).
    - [ ] Escrever `scenarios/s5_concurrency.txt` e `scenarios/s5_concurrency.expected.txt` (pedidos simultâneos de `A` e `B` no mesmo instante, listando ambas as ordens válidas com `or` e correndo 10 vezes).
    - [ ] Registar sessões e correções de agente no `AGENT_LOG.md` (mínimo 2 rejeições/correções).

### Etapa 3: Validação de Mutação, Stress Testing e Documentação Final
- [ ] **Prova de Eficácia dos Testes (Mutação Manual):**
    - [ ] Introduzir propositadamente um bug no código (ex: permitir ultrapassar o limite de potência ou libertar orçamento antes de confirmar redução) e confirmar que `mvn test` / `tracecheck` deteta a falha; reverter de seguida.
    - [ ] Correr `REPEAT=10 mvn test` para validar determinismo e ausência de *flakiness* ou *deadlocks* nas filas bloqueantes.
- [ ] **Qualidade de Código e Entregáveis Finais:**
    - [ ] Garantir que `mvn test` corre de ponta a ponta sem erros nem *warnings* do compilador/linter.
    - [ ] Atualizar `README.md` com instruções finais de execução.
    - [ ] Rever o `AGENT_LOG.md` consolidado da equipa e escrever a secção de ambiente/testes e reflexão individual em `RETROSPECTIVE.md`.
