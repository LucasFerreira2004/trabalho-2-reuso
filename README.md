# Serviço de Notificações

Serviço reutilizável para enviar notificações por e-mail e Telegram. Os sistemas clientes solicitam um envio pela API REST e recebem um identificador para acompanhar o status e as tentativas. O RabbitMQ recebe as solicitações para processamento assíncrono e o PostgreSQL guarda o histórico.

## Estrutura do projeto

O código da aplicação fica em `notificator.service/`. Os pacotes abaixo fazem parte do módulo `notification`.

| Pacote | Responsabilidade |
| --- | --- |
| `api` | Endpoints HTTP de solicitação e consulta |
| `application` | Validação e aceitação da solicitação, processamento e seleção do canal |
| `model` | Tipos compartilhados para canal, status e conteúdo |
| `infrastructure` | Persistência, mensageria, provedores de envio e política de Retry |

O enunciado e as decisões do projeto ficam em `docs/`. [Escopo e plano de desenvolvimento](docs/Notify-Service-Escopo-Reduzido.md)

## Como executar localmente

Você precisa de Java 21 e Docker com Docker Compose. O Maven Wrapper já vem no repositório.

Na raiz, crie o arquivo `.env` a partir do modelo, confira as credenciais locais de PostgreSQL e RabbitMQ e inicie os dois serviços.

```bash
test -f .env || cp .env.example .env
docker compose up -d --wait
```

Inicie o Mailpit para receber os e-mails da demonstração.

```bash
docker run -d --rm --name notification-mailpit \
  -p 127.0.0.1:1025:1025 -p 127.0.0.1:8025:8025 \
  axllent/mailpit
```

Carregue as variáveis e execute a aplicação. Os ajustes de SMTP no comando abaixo direcionam os e-mails da demonstração ao Mailpit.

```bash
set -a
. ./.env
set +a
cd notificator.service
SMTP_HOST=127.0.0.1 SMTP_PORT=1025 SMTP_USERNAME= SMTP_PASSWORD= \
  SMTP_AUTH=false SMTP_STARTTLS=false NOTIFICATION_FROM=notifications@example.com \
  ./mvnw spring-boot:run
```

## Enviar e consultar uma notificação

Em outro terminal, solicite o envio de um e-mail.

```bash
curl -i http://127.0.0.1:8080/notifications \
  -H 'Content-Type: application/json' \
  -d '{"source":"biblioteca-demo","channel":"EMAIL","recipient":"leitor@example.com","subject":"Lembrete de devolução","message":"Seu empréstimo vence hoje."}'
```

A API retorna HTTP 202 e um `id` após a confirmação do RabbitMQ. Use o ID para consultar o status até chegar a `SENT` ou `FAILED`.

```bash
ID='cole-o-id-aqui'
curl -i "http://127.0.0.1:8080/notifications/$ID"
```

Confira o e-mail recebido ou explore os endpoints interativamente. [Caixa de entrada do Mailpit](http://127.0.0.1:8025) · [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html) · [OpenAPI JSON](http://127.0.0.1:8080/v3/api-docs)

### Demonstrar reuso

Na raiz do projeto, execute os dois consumidores com o servidor em execução. O primeiro usa Python 3 e o segundo usa Node.js 18 ou posterior. Cada um envia seu próprio conteúdo, mostra o ID retornado e consulta o status na mesma API.

```bash
python3 examples/agendamento.py paciente@example.com 'quinta-feira às 14h'
node examples/biblioteca.mjs leitor@example.com 'Dom Casmurro' 'amanhã às 18h'
```

Os exemplos usam `http://127.0.0.1:8080` por padrão. Para outra instância, defina `NOTIFICATION_API_URL`.

O guia técnico detalha o envio pelo Telegram, as variáveis de configuração, a inspeção da DLQ e a suíte de integração. [Guia técnico do módulo](notificator.service/README.md)
