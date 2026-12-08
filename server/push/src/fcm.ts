export interface ServiceAccount {
  projectId: string;
  clientEmail: string;
  privateKeyPem: string;
  tokenUri: string;
}

export type Fetcher = (input: string, init?: RequestInit) => Promise<Response>;

export function parseServiceAccount(json: string): ServiceAccount {
  const raw = JSON.parse(json) as Record<string, unknown>;
  const { project_id, client_email, private_key, token_uri } = raw;
  if (typeof project_id !== "string" || typeof client_email !== "string" || typeof private_key !== "string") {
    throw new Error("FCM service account is missing project_id, client_email or private_key");
  }
  return {
    projectId: project_id,
    clientEmail: client_email,
    privateKeyPem: private_key,
    tokenUri: typeof token_uri === "string" ? token_uri : "https://oauth2.googleapis.com/token",
  };
}

const SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const REFRESH_MARGIN_MS = 5 * 60 * 1000;

function b64url(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function pemToDer(pem: string): Uint8Array {
  const body = pem.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  return Uint8Array.from(atob(body), (c) => c.charCodeAt(0));
}

/** OAuth2 access token for FCM HTTP v1, from a service account (JWT bearer grant), cached in memory. */
export class FcmAuth {
  private key: CryptoKey | null = null;
  private token: { value: string; expiresAt: number } | null = null;
  private pending: Promise<string> | null = null;

  constructor(
    readonly account: ServiceAccount,
    private readonly fetcher: Fetcher,
    private readonly clock: () => number = Date.now,
  ) {}

  get sendUrl(): string {
    return `https://fcm.googleapis.com/v1/projects/${this.account.projectId}/messages:send`;
  }

  invalidate(): void {
    this.token = null;
  }

  async accessToken(): Promise<string> {
    if (this.token && this.clock() < this.token.expiresAt - REFRESH_MARGIN_MS) return this.token.value;
    // Concurrent callers share one token request.
    this.pending ??= this.fetchToken().finally(() => {
      this.pending = null;
    });
    return this.pending;
  }

  private async fetchToken(): Promise<string> {
    const nowMs = this.clock();
    const iat = Math.floor(nowMs / 1000);
    const enc = new TextEncoder();
    const header = b64url(enc.encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
    const claims = b64url(
      enc.encode(JSON.stringify({ iss: this.account.clientEmail, scope: SCOPE, aud: this.account.tokenUri, iat, exp: iat + 3600 })),
    );
    this.key ??= await crypto.subtle.importKey(
      "pkcs8",
      pemToDer(this.account.privateKeyPem),
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["sign"],
    );
    const signature = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", this.key, enc.encode(`${header}.${claims}`)));
    const response = await this.fetcher(this.account.tokenUri, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
        assertion: `${header}.${claims}.${b64url(signature)}`,
      }).toString(),
    });
    if (!response.ok) throw new Error(`FCM token request failed: ${response.status}`);
    const json = (await response.json()) as { access_token?: string; expires_in?: number };
    if (!json.access_token) throw new Error("FCM token response has no access_token");
    this.token = { value: json.access_token, expiresAt: nowMs + (json.expires_in ?? 3600) * 1000 };
    return json.access_token;
  }
}
