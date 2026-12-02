import { setTimeout as sleep } from "node:timers/promises";

const baseUrl = (process.env.NOTIFICATION_API_URL || "http://127.0.0.1:8080").replace(/\/+$/, "");

async function callApi(path, expectedStatus, options = {}) {
  const response = await fetch(`${baseUrl}${path}`, { ...options, signal: AbortSignal.timeout(5000) });
  if (response.status !== expectedStatus) {
    throw new Error(`API retornou HTTP ${response.status}. ${await response.text()}`);
  }
  return response.json();
}

async function main() {
  const [, , email, livro, prazo] = process.argv;
  if (!email || !livro || !prazo) {
    console.error('Uso: node examples/biblioteca.mjs email "título do livro" "prazo"');
    return 1;
  }

  const { id } = await callApi("/notifications", 202, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      source: "biblioteca-demo",
      channel: "EMAIL",
      recipient: email,
      subject: "Lembrete de devolução",
      message: `O prazo para devolver ${livro} é ${prazo}.`,
    }),
  });
  console.log(`Lembrete aceito com ID ${id}.`);

  const deadline = Date.now() + 20000;
  while (Date.now() < deadline) {
    const details = await callApi(`/notifications/${id}`, 200);
    if (details.status === "SENT" || details.status === "FAILED") {
      console.log(JSON.stringify(details));
      return details.status === "SENT" ? 0 : 1;
    }
    await sleep(500);
  }
  throw new Error(`Tempo limite aguardando o status final de ${id}.`);
}

try {
  process.exitCode = await main();
} catch (error) {
  console.error(`Falha no exemplo de biblioteca. ${error.message}`);
  process.exitCode = 1;
}
