/** The relays the watcher is configured with in tests (vitest.config.ts). */
export const RELAY_A = "wss://relay-a.test";
export const RELAY_B = "wss://relay-b.test";

export interface FakeConnection {
  url: string;
  ws: WebSocket;
  /** Messages the watcher sent on this connection. */
  inbox: unknown[][];
}

/** Stands in for the relays, Google's token endpoint and FCM inside the watcher. */
export class FakeNetwork {
  /**
   * The relay sockets live in the watcher's I/O context, so the test must send through it.
   * `inside` runs a callback in that context (runInDurableObject).
   */
  constructor(private readonly inside: (fn: () => void) => Promise<void>) {}

  readonly connections: FakeConnection[] = [];
  readonly fcmCalls: { token: string; body: any }[] = [];
  fcmResponse: () => Response = () => Response.json({ name: "projects/torinos-test/messages/1" });
  tokenRequests = 0;
  /** Relay URLs that refuse the WebSocket upgrade. */
  readonly refused = new Set<string>();

  readonly fetcher = async (input: string, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    const relay = [RELAY_A, RELAY_B].find((r) => url.replace(/\/$/, "") === r.replace(/^ws/, "http"));
    if (relay) {
      if (this.refused.has(relay)) return new Response("no", { status: 503 });
      const pair = new WebSocketPair();
      const server = pair[1];
      server.accept();
      const conn: FakeConnection = { url: relay, ws: server, inbox: [] };
      this.connections.push(conn);
      server.addEventListener("message", (e) => {
        conn.inbox.push(JSON.parse(String(e.data)));
      });
      return new Response(null, { status: 101, webSocket: pair[0] });
    }
    if (url === "https://oauth2.googleapis.com/token") {
      this.tokenRequests++;
      return Response.json({ access_token: `token-${this.tokenRequests}`, expires_in: 3600 });
    }
    if (url === "https://fcm.googleapis.com/v1/projects/torinos-test/messages:send") {
      const auth = new Headers(init?.headers).get("authorization") ?? "";
      this.fcmCalls.push({ token: auth.replace(/^Bearer /, ""), body: JSON.parse(String(init?.body)) });
      return this.fcmResponse();
    }
    throw new Error(`unexpected fetch ${url}`);
  };

  /** Connections the watcher opened to `url`, oldest first. */
  to(url: string): FakeConnection[] {
    return this.connections.filter((c) => c.url === url);
  }

  latest(url: string): FakeConnection {
    const list = this.to(url);
    const conn = list[list.length - 1];
    if (!conn) throw new Error(`no connection to ${url}`);
    return conn;
  }

  /** REQ messages a connection received, as [subId, filter]. */
  reqs(conn: FakeConnection): [string, any][] {
    return conn.inbox.filter((m) => m[0] === "REQ").map((m) => [m[1] as string, m[2]]);
  }

  closed(conn: FakeConnection): boolean {
    return conn.inbox.some((m) => m[0] === "CLOSE");
  }

  async send(conn: FakeConnection, messages: unknown[][]): Promise<void> {
    await this.inside(() => {
      for (const m of messages) conn.ws.send(JSON.stringify(m));
    });
  }

  /** Sends EVENTs on a connection's first subscription. */
  async events(conn: FakeConnection, ...events: unknown[]): Promise<void> {
    const subId = this.reqs(conn)[0]![0];
    await this.send(conn, events.map((e) => ["EVENT", subId, e]));
  }

  /** Answers every REQ seen so far on a connection with EOSE. */
  async eose(conn: FakeConnection): Promise<void> {
    await this.send(conn, this.reqs(conn).map(([subId]) => ["EOSE", subId]));
  }
}

export async function waitFor(check: () => boolean | Promise<boolean>, timeoutMs = 2000): Promise<void> {
  const start = Date.now();
  while (!(await check())) {
    if (Date.now() - start > timeoutMs) throw new Error("waitFor timed out");
    await new Promise((r) => setTimeout(r, 10));
  }
}

export const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
