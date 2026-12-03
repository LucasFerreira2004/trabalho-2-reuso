<div align="center">

# Notificator Service

Microserviço de notificações reutilizável, assíncrono e resiliente, desenvolvido como trabalho da disciplina de Reuso.

</div>

---

## Sobre o projeto

Muitos sistemas precisam avisar pessoas sobre alguma coisa: uma biblioteca lembra que o empréstimo vence hoje, uma clínica confirma uma consulta, um site avisa que a senha foi alterada. Se cada sistema criar o seu próprio jeito de enviar e-mails e mensagens, o mesmo trabalho acaba sendo refeito várias vezes.

O Notificator Service concentra essa tarefa em um só lugar. O sistema que quer avisar alguém envia um pedido simples, dizendo quem deve receber, por qual canal e com qual texto. A partir daí, o serviço:

- confere se o pedido está correto;
- envia a mensagem por **e-mail** ou **Telegram**;
- tenta novamente, mais tarde, se o envio falhar por algum motivo temporário;
- guarda o histórico de tudo em um banco de dados.

Como o serviço é independente, vários sistemas diferentes podem usá-lo ao mesmo tempo sem saber como o e-mail ou o Telegram funcionam por dentro. Esse é o ponto central do trabalho: escrever uma vez e reaproveitar em muitos lugares.

## Funcionalidades

- Recebimento de pedidos por meio de uma fila de mensagens (RabbitMQ), de forma assíncrona e durável
- Envio por **e-mail** (qualquer servidor SMTP, como Gmail ou Mailpit) e por **Telegram** (Bot API)
- **Proteção contra duplicidade:** cada pedido tem um identificador único (`requestId`), então o mesmo pedido não gera duas notificações
- **Validação** dos dados antes de qualquer envio (formato do e-mail, ID do chat, tamanho dos campos e limite de 64 KiB por mensagem)
- **Novas tentativas automáticas:** tentativas imediatas e filas de espera de 15 minutos, 1 hora e 4 horas
- **Fila de falhas (DLQ)** para pedidos inválidos e para envios que esgotaram todas as tentativas
- **Histórico no PostgreSQL** de pedidos e notificações, com o banco versionado pelo Flyway
- Ambiente completo com um comando, usando Docker Compose

## Como funciona

Pense no serviço como uma central de avisos. Os sistemas deixam seus pedidos em uma **fila**, que funciona como uma lista de espera, e o serviço vai atendendo um por vez.

```mermaid
flowchart LR
    A["Sistema que quer<br/>avisar alguém"] -->|"deixa o pedido"| B[("Fila de entrada")]
    B --> C["Validação<br/>e registro"]
    C <--> DB[("PostgreSQL")]
    C --> D[("Fila de envio")]
    D --> E["Envio"]
    E --> F{"Canal"}
    F -->|"EMAIL"| G["Servidor de e-mail"]
    F -->|"TELEGRAM"| H["Telegram"]
    E -->|"falha temporária"| R[("Filas de espera<br/>15 min, 1 h, 4 h")]
    R -->|"o prazo termina"| D
    E -->|"falha definitiva"| X[("Fila de falhas")]
```

1. Um sistema deixa o pedido na **fila de entrada**.
2. O serviço confere os dados e **grava o pedido no banco**. Só depois disso a mensagem é dada como recebida, então nada se perde se o serviço cair no meio do caminho.
3. O pedido segue para a **fila de envio**.
4. O serviço escolhe o canal (e-mail ou Telegram) e faz o envio.
5. Se o envio falhar por um problema passageiro, como um servidor fora do ar, o pedido espera em uma **fila de espera** e é tentado de novo depois. Se o problema for definitivo, como um endereço que não existe, o pedido vai para a **fila de falhas**.

### Glossário rápido

| Termo | O que significa |
| --- | --- |
| **Fila** | Uma lista de espera de mensagens. Quem envia coloca no fim e quem processa retira do começo. |
| **Retry** | Nova tentativa automática depois de uma falha temporária. |
| **DLQ** (fila de falhas) | Lugar onde ficam as mensagens que não puderam ser processadas, para análise posterior. |
| **`requestId`** | Código único de cada pedido. Serve para o serviço reconhecer um pedido repetido e não enviar duas vezes. |

## Tecnologias

Cada ferramenta tem um papel específico no projeto. Quando o selo mostra "Boot 4.2.0", a versão exata da biblioteca é definida pelo Spring Boot 4.2.0.

<table>
  <tr>
    <td align="center" valign="top" width="33%">
      <img src="https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21"><br><br>
      <sub>Linguagem em que o serviço é escrito.</sub>
    </td>
    <td align="center" valign="top" width="33%">
      <img src="https://img.shields.io/badge/Spring_Boot-4.2.0-6DB33F?style=for-the-badge&logo=springboot&logoColor=white" alt="Spring Boot 4.2.0"><br><br>
      <sub>Estrutura da aplicação: configuração, injeção de dependências e ciclo de vida.</sub>
    </td>
    <td align="center" valign="top" width="33%">
      <img src="https://img.shields.io/badge/Maven-3.10.1-C71A36?style=for-the-badge&logo=apachemaven&logoColor=white" alt="Maven 3.10.1"><br><br>
      <sub>Compila e testa o projeto. O Maven Wrapper dispensa instalação.</sub>
    </td>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/RabbitMQ-4-FF6600?style=for-the-badge&logo=rabbitmq&logoColor=white" alt="RabbitMQ 4"><br><br>
      <sub>Gerencia as filas. Recebe os pedidos e controla as esperas do retry.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Spring_AMQP-Boot_4.2.0-6DB33F?style=for-the-badge&logo=spring&logoColor=white" alt="Spring AMQP"><br><br>
      <sub>Liga a aplicação ao RabbitMQ: lê e publica mensagens com confirmação.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/PostgreSQL-17-4169E1?style=for-the-badge&logo=postgresql&logoColor=white" alt="PostgreSQL 17"><br><br>
      <sub>Banco de dados. Guarda cada pedido, o status, as tentativas e os erros.</sub>
    </td>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Spring_Data_JPA-Boot_4.2.0-59666C?style=for-the-badge&logo=hibernate&logoColor=white" alt="Spring Data JPA"><br><br>
      <sub>Permite trabalhar com o banco usando objetos Java em vez de SQL manual.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Flyway-Boot_4.2.0-CC0200?style=for-the-badge&logo=flyway&logoColor=white" alt="Flyway"><br><br>
      <sub>Versiona o banco. Cria e atualiza as tabelas sozinho ao iniciar.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Resilience4j-2.4.0-4F46E5?style=for-the-badge" alt="Resilience4j 2.4.0"><br><br>
      <sub>Faz as novas tentativas imediatas quando o provedor falha.</sub>
    </td>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Jakarta_Validation-Boot_4.2.0-0A66C2?style=for-the-badge" alt="Jakarta Validation"><br><br>
      <sub>Confere se os campos do pedido estão preenchidos e dentro do tamanho.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Spring_Mail-Boot_4.2.0-D14836?style=for-the-badge&logo=minutemailer&logoColor=white" alt="Spring Mail"><br><br>
      <sub>Envia os e-mails por SMTP.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Telegram-Bot_API-26A5E4?style=for-the-badge&logo=telegram&logoColor=white" alt="Telegram Bot API"><br><br>
      <sub>Envia mensagens para conversas e grupos do Telegram.</sub>
    </td>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Docker-multi--stage-2496ED?style=for-the-badge&logo=docker&logoColor=white" alt="Docker"><br><br>
      <sub>Empacota o serviço em uma imagem, compilada em duas etapas, que roda sem privilégios de administrador.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Docker_Compose-local-2496ED?style=for-the-badge&logo=docker&logoColor=white" alt="Docker Compose"><br><br>
      <sub>Sobe tudo junto com um comando: banco, RabbitMQ, Mailpit e o serviço.</sub>
    </td>
    <td align="center" valign="top">
      <img src="https://img.shields.io/badge/Mailpit-latest-0F766E?style=for-the-badge" alt="Mailpit"><br><br>
      <sub>Caixa de e-mail de teste com tela própria. Mostra os e-mails sem enviá-los de verdade.</sub>
    </td>
  </tr>
</table>

## Pré-requisitos

- [Docker](https://docs.docker.com/get-docker/) com Docker Compose
- Um cliente HTTP, como **Postman**, **Insomnia** ou `curl`
- **Java 21**, apenas se quiser rodar os testes pelo terminal

## Como executar

### 1. Crie o arquivo de configuração

O projeto já traz um modelo de configuração, o `.env-example`. A partir da raiz do repositório, crie o seu `.env` copiando esse modelo:

```bash
cd notificator.service
test -f .env || cp .env-example .env
```

O comando preserva um `.env` que você já tenha.

> [!IMPORTANT]
> **Dependendo da opção de envio que você escolher abaixo, será preciso editar o `.env`.**
> O `.env-example` já serve para subir o banco e o RabbitMQ, mas as variáveis de e-mail (`SMTP_*`) e do Telegram precisam ser ajustadas conforme a opção. Abra o `.env` e altere somente o que a opção escolhida pedir.

Agora escolha como as mensagens serão enviadas.

<details>
<summary><b>Opção A: Mailpit (recomendado para testar, não envia e-mail real)</b></summary>

No `.env`:

```dotenv
SMTP_HOST=mailpit
SMTP_PORT=1025
SMTP_USERNAME=
SMTP_PASSWORD=
SMTP_AUTH=false
SMTP_STARTTLS=false
NOTIFICATION_FROM=notifications@example.com
```

Os e-mails aparecem em http://localhost:8025.

</details>

<details>
<summary><b>Opção B: Gmail (envio real)</b></summary>

Use o e-mail completo da conta remetente e uma [senha de app](https://support.google.com/mail/answer/185833). Para gerar a senha de app, a verificação em duas etapas precisa estar ativada na conta.

```dotenv
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USERNAME=remetente@gmail.com
SMTP_PASSWORD=SUA_SENHA_DE_APP
SMTP_AUTH=true
SMTP_STARTTLS=true
NOTIFICATION_FROM=remetente@gmail.com
```

</details>

<details>
<summary><b>Opção C: Telegram (opcional)</b></summary>

1. Crie um bot com o [@BotFather](https://t.me/BotFather) e copie o token.
2. Defina `TELEGRAM_BOT_TOKEN=<seu token>` no `.env`.
3. Inicie uma conversa com o bot (ou adicione-o a um grupo) e descubra o ID numérico do chat, que será usado como `recipient`.

Com o token vazio, os pedidos do canal `TELEGRAM` são registrados como rejeitados.

</details>

### 2. Suba o serviço

Ainda na pasta `notificator.service`:

```bash
# Se escolheu o Mailpit, suba-o primeiro:
docker compose up -d mailpit

docker compose up -d --wait postgres rabbitmq
docker compose up -d --build --no-deps notificator
docker compose ps
```

O `--wait` faz o Compose esperar o PostgreSQL e o RabbitMQ ficarem prontos antes de continuar. Depois ele compila e inicia o `notificator`. Na primeira vez, o Flyway cria as tabelas do banco automaticamente.

Para conferir se deu certo:

- o `notificator` deve aparecer como `Up` no `docker compose ps`;
- no [painel do RabbitMQ](http://localhost:15672) (use o usuário e a senha do seu `.env`), em **Queues and Streams**, a fila `notifications.intake.queue` deve existir.

### 3. Envie uma notificação

Para testar à mão, usamos o próprio painel de gerenciamento do RabbitMQ, que aceita pedidos por HTTP e os coloca na fila de entrada. Na prática, os sistemas que usam o serviço publicariam direto na fila, sem passar por HTTP.

**Postman ou Insomnia**

- **Método e URL:** `POST http://localhost:15672/api/exchanges/%2F/amq.default/publish`
- **Autenticação:** *Basic Auth*, com `RABBITMQ_USER` e `RABBITMQ_PASSWORD` do `.env`
- **Corpo (Body):** JSON (no Postman, *raw → JSON*)

```json
{
  "properties": {
    "content_type": "application/json",
    "delivery_mode": 2
  },
  "routing_key": "notifications.intake.queue",
  "payload_encoding": "string",
  "payload": "{\"requestId\":\"0d490a98-be0e-4604-821c-0717d2c3915e\",\"notification\":{\"source\":\"biblioteca-demo\",\"channel\":\"EMAIL\",\"recipient\":\"leitor@example.com\",\"subject\":\"Teste de notificação\",\"message\":\"Seu empréstimo vence hoje.\"}}"
}
```

**Ou com `curl`** (Linux/macOS)

```bash
REQUEST_ID=$(cat /proc/sys/kernel/random/uuid)   # no macOS: uuidgen

curl -u notifications:change-me-local \
  -X POST "http://localhost:15672/api/exchanges/%2F/amq.default/publish" \
  -H "Content-Type: application/json" \
  -d @- <<EOF
{
  "properties": { "content_type": "application/json", "delivery_mode": 2 },
  "routing_key": "notifications.intake.queue",
  "payload_encoding": "string",
  "payload": "{\"requestId\":\"$REQUEST_ID\",\"notification\":{\"source\":\"biblioteca-demo\",\"channel\":\"EMAIL\",\"recipient\":\"leitor@example.com\",\"subject\":\"Teste de notificação\",\"message\":\"Seu empréstimo vence hoje.\"}}"
}
EOF
```

> Troque `notifications:change-me-local` pelo usuário e a senha do seu `.env`.

Se aparecer `{"routed":true}`, o pedido foi colocado na fila com sucesso. O serviço o pega em seguida e envia o e-mail. Para conferir, procure o assunto **Teste de notificação** na caixa de entrada do destinatário (Gmail) ou no [Mailpit](http://localhost:8025).

Algumas dicas:

- Use um `requestId` (UUID) novo a cada pedido. No Postman, `{{$guid}}` gera um automaticamente.
- Reenviar o mesmo conteúdo com o **mesmo** `requestId` não gera uma segunda notificação.
- Para simular outro sistema usando o mesmo serviço, envie um pedido com um `source` diferente. Todos compartilham a mesma fila e o mesmo serviço.

### 4. Veja o retry funcionando

Para provocar uma falha temporária, vamos iniciar uma cópia do serviço apontando para um servidor de e-mail que não existe:

```bash
docker compose stop notificator
docker compose run --rm -d --no-deps --name notificator-retry-demo \
  -e SMTP_HOST=127.0.0.1 -e SMTP_PORT=1025 notificator
```

Envie um novo pedido de e-mail, com um `requestId` novo. Depois de alguns segundos, abra a fila [`notifications.retry.15m.queue`](http://localhost:15672/#/queues/%2F/notifications.retry.15m.queue) no painel do RabbitMQ: o valor **Ready** passa a ser 1. Isso significa que o pedido está esperando 15 minutos para ser tentado de novo, e no banco o status dele é `RETRY_WAIT`.

Para voltar ao normal:

```bash
docker stop notificator-retry-demo
docker compose start notificator
```

O pedido de teste continua esperando na fila e será enviado quando o prazo terminar, agora usando o e-mail configurado no `.env`.

### 5. Pare o ambiente

```bash
docker compose stop      # para os containers e mantém os dados
docker compose ps -a     # os containers aparecem como Exited
```

Para apagar também os dados guardados (volumes do PostgreSQL e do RabbitMQ), use `docker compose down -v`.

## Formato da mensagem

O pedido é publicado na exchange padrão (`""`), usando `notifications.intake.queue` como *routing key*, com `content_type: application/json` e entrega persistente (`delivery_mode: 2`).

```json
{
  "requestId": "0d490a98-be0e-4604-821c-0717d2c3915e",
  "notification": {
    "source": "biblioteca-demo",
    "channel": "EMAIL",
    "recipient": "leitor@example.com",
    "subject": "Lembrete",
    "message": "Seu empréstimo vence hoje."
  }
}
```

| Campo | Obrigatório | Descrição |
| --- | :---: | --- |
| `requestId` | Sim | UUID do pedido. Reutilize-o ao reenviar exatamente o mesmo conteúdo. |
| `notification.source` | Sim | Nome do sistema que está pedindo o aviso (até 120 caracteres). |
| `notification.channel` | Sim | `EMAIL` ou `TELEGRAM`. |
| `notification.recipient` | Sim | `EMAIL`: um único endereço válido. `TELEGRAM`: ID numérico do chat, diferente de zero. |
| `notification.subject` | Só no e-mail | Assunto de uma linha (até 255 caracteres). |
| `notification.message` | Sim | Texto pronto para enviar (até 4096 caracteres). |

A mensagem inteira pode ter no máximo **64 KiB**. Pedidos inválidos, grandes demais ou que reutilizam um `requestId` com conteúdo diferente vão para a fila de falhas `notifications.intake.dlq`.

## Retry e tolerância a falhas

Quando um envio falha, o serviço age em três etapas, da mais rápida à mais lenta:

| Etapa | O que acontece |
| --- | --- |
| **1. Tentativas imediatas** | O serviço tenta até 3 vezes seguidas, com pausas curtas (cerca de 250 ms). |
| **2. Filas de espera** | Se o problema continuar, o pedido espera 15 minutos (`notifications.retry.15m.queue`), depois 1 hora (`notifications.retry.1h.queue`) e por fim 4 horas (`notifications.retry.4h.queue`). Ao fim de cada espera, ele volta para a fila de envio. |
| **3. Fila de falhas** | Se todas as tentativas se esgotarem, ou se o erro for definitivo (como um endereço recusado ou um token ausente), o registro fica `FAILED` e a mensagem vai para `notifications.dlq`. |

O que isso garante:

- O pedido é **gravado no banco antes** de ser dado como recebido, e a passagem para a fila de envio só vale depois da confirmação do RabbitMQ.
- Se algo falhar no meio do caminho, o RabbitMQ entrega a mensagem de novo e o serviço reaproveita a mesma notificação, sem criar outra.
- Em situações raras, a mesma mensagem pode ser entregue mais de uma vez. O serviço reduz muito esse risco ao "reservar" o registro no banco antes de enviar, mas não o elimina por completo.

### Status

| Notificação | Significado |
| --- | --- |
| `PENDING` | Gravada, aguardando processamento |
| `PROCESSING` | Sendo enviada |
| `RETRY_WAIT` | Falhou temporariamente e espera em uma fila de retry |
| `SENT` | Aceita pelo provedor (e-mail ou Telegram) |
| `FAILED` | Falha definitiva ou tentativas esgotadas |

| Pedido | Significado |
| --- | --- |
| `RECEIVED` | Pedido registrado |
| `QUEUED` | Sendo preparado para a fila de envio |
| `ACCEPTED` | Notificação gravada e colocada na fila de envio |
| `REJECTED` | Pedido inválido ou canal indisponível |
| `FAILED` | Não foi possível confirmar o processamento |

> `SENT` quer dizer que o provedor **aceitou** a mensagem, não que a pessoa já a leu.

## Organização do código

O código fica no módulo `notificator.service`, dividido em camadas:

```text
.
├── compose.yaml                     # Só PostgreSQL e RabbitMQ (infraestrutura mínima)
└── notificator.service/
    ├── compose.yaml                 # Ambiente completo: Postgres, RabbitMQ, Mailpit e o serviço
    ├── Dockerfile                   # Compilação em duas etapas (Maven e depois JRE 21)
    ├── .env-example                 # Modelo de configuração
    └── src/
        ├── main/java/com/reusable/notificator/service/
        │   ├── Application.java
        │   └── notification/
        │       ├── model/           # Channel, Status, NotificationContent
        │       ├── application/     # Regras: validação, processamento e decisão de retry
        │       │   ├── channel/     #   NotificationSender (contrato) e registro de canais
        │       │   ├── processing/  #   Reserva, envio e resultado
        │       │   └── submission/  #   Recebimento e publicação do pedido
        │       └── infrastructure/  # Detalhes técnicos
        │           ├── delivery/    #   E-mail (SMTP) e Telegram
        │           ├── messaging/   #   Leitura e publicação nas filas
        │           ├── persistence/ #   Entidades e repositórios do banco
        │           └── resilience/  #   Configuração das novas tentativas
        ├── main/resources/
        │   ├── application.yaml
        │   └── db/migration/        # Migrações do banco (Flyway)
        └── test/java/               # Testes unitários e de integração
```

A parte de regras (`application`) conhece apenas **contratos** (interfaces) como o `NotificationSender`. Quem faz o trabalho de fato, como falar com o SMTP ou com o Telegram, fica em `infrastructure`. Essa separação é o que facilita reaproveitar e estender o serviço.

### Como adicionar um novo canal (por exemplo, SMS)

1. Adicione o novo valor ao enum `Channel`.
2. Crie uma classe `@Service` que implemente `NotificationSender`, informando o canal em `channel()` e fazendo o envio em `send(...)`. Se algo falhar, lance a `NotificationDeliveryException` indicando se o erro é temporário ou definitivo.
3. Inclua a validação do destinatário no `switch` de `NotificationService`.

O `NotificationSenderRegistry` encontra o novo canal sozinho. As novas tentativas, o histórico no banco e a fila de falhas passam a funcionar para ele sem nenhuma outra alteração.

## Configuração

Tudo é configurado por variáveis de ambiente, no arquivo `.env`. As principais:

| Variável | Padrão | Uso |
| --- | --- | --- |
| `POSTGRES_*` | `notifications` / `127.0.0.1:5432` | Conexão com o banco |
| `RABBITMQ_*` | `notifications` / `127.0.0.1:5672` | Conexão com o RabbitMQ |
| `RABBITMQ_MANAGEMENT_PORT` | `15672` | Porta do painel do RabbitMQ |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD` | `localhost`, `1025` | Servidor de e-mail |
| `SMTP_AUTH`, `SMTP_STARTTLS` | `false` | Autenticação e criptografia do SMTP |
| `NOTIFICATION_FROM` | `notifications@example.com` | Remetente dos e-mails |
| `TELEGRAM_BOT_TOKEN` | vazio | Token do bot (vazio desativa o canal) |
| `NOTIFICATION_RETRY_*_DURATION` | `PT15M`, `PT1H`, `PT4H` | Tempo de espera de cada fila de retry |
| `MAILPIT_WEB_PORT` | `8025` | Tela web do Mailpit |

Os nomes das filas, os tempos limite e outras opções também podem ser alterados. A lista completa está no [`.env-example`](notificator.service/.env-example) e no [`application.yaml`](notificator.service/src/main/resources/application.yaml).

> O `.env` está no `.gitignore` e **não deve ser enviado ao Git**. Os valores do `.env-example` servem apenas para desenvolvimento local. Em qualquer outro ambiente, use credenciais próprias.

## Testes

Testes unitários, que não precisam de nenhuma infraestrutura externa:

```bash
cd notificator.service
./mvnw test
```

Suíte completa, com testes de integração usando PostgreSQL, RabbitMQ e SMTP de verdade:

```bash
SMTP_PORT=1025 docker compose up -d --wait postgres rabbitmq mailpit

(
  set -a
  source ./.env
  set +a
  RUN_POSTGRES_TESTS=true RUN_RABBITMQ_TESTS=true \
    SMTP_HOST=127.0.0.1 SMTP_PORT=1025 SMTP_USERNAME= SMTP_PASSWORD= \
    SMTP_AUTH=false SMTP_STARTTLS=false NOTIFICATION_FROM=notifications@example.com \
    ./mvnw clean verify
)
```

Os testes de integração publicam pedidos direto na fila e verificam se tudo foi gravado, se a reentrega reaproveita o mesmo ID, se uma publicação sem destino é detectada e se as mensagens chegam às duas filas de falhas. O Telegram é testado contra um simulador, então a confirmação em um chat real é feita manualmente.

## Limitações conhecidas

- Não existe um endpoint HTTP para consultar o estado de uma notificação. Os dados ficam no PostgreSQL e as mensagens rejeitadas ficam nas filas de falhas.
- A gravação no banco e a publicação na fila são passos independentes. Se o serviço for interrompido durante o status `PROCESSING`, pode ser necessário recuperar o pedido manualmente.
- Em situações raras, uma mensagem pode ser entregue mais de uma vez pelo RabbitMQ.

## Autores

- Francisco Kauan Pereira Cavalcante
- Lucas Ferreira Nobre
