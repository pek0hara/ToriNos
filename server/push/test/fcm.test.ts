import { describe, expect, it } from "vitest";
import { FcmAuth, parseServiceAccount } from "../src/fcm";

async function serviceAccount() {
  const pair = (await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"],
  )) as CryptoKeyPair;
  const pkcs8 = new Uint8Array((await crypto.subtle.exportKey("pkcs8", pair.privateKey)) as ArrayBuffer);
  const b64 = btoa(String.fromCharCode(...pkcs8)).replace(/(.{64})/g, "$1\n");
  const json = JSON.stringify({
    project_id: "torinos-test",
    client_email: "push@torinos-test.iam.gserviceaccount.com",
    private_key: `-----BEGIN PRIVATE KEY-----\n${b64}\n-----END PRIVATE KEY-----\n`,
    token_uri: "https://oauth2.googleapis.com/token",
  });
  return { json, publicKey: pair.publicKey };
}

function b64urlDecode(s: string): Uint8Array {
  const b64 = s.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (s.length % 4)) % 4);
  return Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
}

describe("FcmAuth", () => {
  it("exchanges a signed RS256 assertion for an access token and caches it", async () => {
    const { json, publicKey } = await serviceAccount();
    const calls: { url: string; body: string }[] = [];
    let now = 1_800_000_000_000;
    const auth = new FcmAuth(parseServiceAccount(json), async (url, init) => {
      calls.push({ url: String(url), body: String(init?.body) });
      return Response.json({ access_token: "ya29.first", expires_in: 3600 });
    }, () => now);

    expect(await auth.accessToken()).toBe("ya29.first");
    expect(await auth.accessToken()).toBe("ya29.first");
    expect(calls).toHaveLength(1);
    expect(calls[0]!.url).toBe("https://oauth2.googleapis.com/token");

    const params = new URLSearchParams(calls[0]!.body);
    expect(params.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer");
    const [h, p, s] = params.get("assertion")!.split(".") as [string, string, string];
    expect(JSON.parse(new TextDecoder().decode(b64urlDecode(h)))).toEqual({ alg: "RS256", typ: "JWT" });
    const claims = JSON.parse(new TextDecoder().decode(b64urlDecode(p)));
    expect(claims).toMatchObject({
      iss: "push@torinos-test.iam.gserviceaccount.com",
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: "https://oauth2.googleapis.com/token",
      iat: 1_800_000_000,
      exp: 1_800_003_600,
    });
    const valid = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", publicKey, b64urlDecode(s), new TextEncoder().encode(`${h}.${p}`));
    expect(valid).toBe(true);

    // Refreshes five minutes before expiry.
    now += (3600 - 299) * 1000;
    expect(await auth.accessToken()).toBe("ya29.first");
    now += 1000;
    await auth.accessToken();
    expect(calls).toHaveLength(2);
  });

  it("fetches a new token after invalidate()", async () => {
    const { json } = await serviceAccount();
    let n = 0;
    const auth = new FcmAuth(parseServiceAccount(json), async () => Response.json({ access_token: `t${++n}`, expires_in: 3600 }), () => 0);
    expect(await auth.accessToken()).toBe("t1");
    auth.invalidate();
    expect(await auth.accessToken()).toBe("t2");
  });

  it("throws when the token endpoint refuses", async () => {
    const { json } = await serviceAccount();
    const auth = new FcmAuth(parseServiceAccount(json), async () => new Response("no", { status: 400 }), () => 0);
    await expect(auth.accessToken()).rejects.toThrow(/400/);
  });

  it("rejects a service account without the needed fields", () => {
    expect(() => parseServiceAccount("{}")).toThrow();
    expect(() => parseServiceAccount("not json")).toThrow();
  });
});
